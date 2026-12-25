package cz.marek.kinosal

/** Procházení Samba zdrojů, rozpoznání titulů a stažení metadat z TMDB. Běží na pozadí. */
class Scanner(
    private val store: Store,
    private val progress: (String) -> Unit = {},
    private val changed: () -> Unit = {},
    private val cancelled: () -> Boolean = { false },
) {
    companion object {
        val VIDEO = setOf("mkv", "mp4", "m4v", "avi", "mov", "wmv", "ts", "m2ts", "mts", "webm", "mpg", "mpeg", "flv", "vob", "divx", "ogm")
        val SUBS = setOf("srt", "ass", "ssa", "vtt", "sub")
        private val SKIP_DIRS = setOf("\$recycle.bin", "@eadir", "#recycle", "system volume information", ".trash")
    }

    val tmdb = Tmdb(store.tmdbKey, store.language)
    val errors = mutableListOf<String>()
    var added = 0
    var removed = 0
    var failed = 0
    private var lastNotify = 0L
    private val searchCache = HashMap<String, Tmdb.SearchHit?>()
    private var tmdbOk = tmdb.ok

    private fun notifyChanged(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (force || now - lastNotify > 2500) {
            lastNotify = now
            changed()
        }
    }

    // ============================================================ 1) procházení
    fun scanSources() {
        val minSize = store.minSizeMb * 1024L * 1024L
        for (src in store.sources()) {
            if (cancelled()) return
            progress("Procházím ${src.name}…")
            val videos = ArrayList<Triple<String, Long, Long>>()
            val subsByDir = HashMap<String, MutableList<String>>()
            try {
                val stack = ArrayDeque<String>()
                stack.addLast("")
                while (stack.isNotEmpty()) {
                    if (cancelled()) return
                    val rel = stack.removeLast()
                    progress("${src.name}: ${rel.ifEmpty { "/" }}")
                    val entries = try {
                        SmbPool.list(src, rel)
                    } catch (e: Exception) {
                        if (rel.isEmpty()) throw e else continue
                    }
                    for (e in entries) {
                        if (e.name.startsWith(".")) continue
                        val child = if (rel.isEmpty()) e.name else "$rel/${e.name}"
                        if (e.isDir) {
                            if (e.name.lowercase() !in SKIP_DIRS) stack.addLast(child)
                            continue
                        }
                        val ext = e.name.substringAfterLast('.', "").lowercase()
                        if (ext in VIDEO) {
                            if (e.size < minSize) continue
                            if ("sample" in e.name.lowercase() && e.size < 400L * 1024 * 1024) continue
                            videos += Triple(child, e.size, e.mtime)
                        } else if (ext in SUBS) {
                            subsByDir.getOrPut(rel) { mutableListOf() } += child
                        }
                    }
                }
            } catch (e: Exception) {
                errors += "${src.name}: ${e.message ?: e.javaClass.simpleName}"
                continue                       // při chybě nic nemažeme
            }
            val perDir = videos.groupingBy { it.first.substringBeforeLast('/', "") }.eachCount()
            val keep = HashSet<String>()
            for ((rel, size, mtime) in videos) {
                val dir = rel.substringBeforeLast('/', "")
                val stem = rel.substringAfterLast('/').substringBeforeLast('.').lowercase()
                var cand = subsByDir[dir].orEmpty().toMutableList()
                for (sd in listOf("subs", "sub", "titulky", "subtitles")) {
                    subsByDir.forEach { (k, v) -> if (k.equals(if (dir.isEmpty()) sd else "$dir/$sd", true)) cand += v }
                }
                if ((perDir[dir] ?: 0) > 1) cand = cand.filter { it.substringAfterLast('/').lowercase().startsWith(stem) }.toMutableList()
                if (store.upsertFile(src.id, rel, size, mtime, cand.sorted())) added++
                keep += rel
            }
            removed += store.removeMissing(src.id, keep)
            store.save()
            notifyChanged(true)
        }
    }

    // ============================================================ 2) rozpoznání
    private var remote: Map<String, Nas.Match>? = null

    private fun remoteMatch(m: MediaFile): Nas.Match? {
        if (remote == null) remote = try {
            if (Nas.enabled) Nas.readAllMatches(NasSync.deviceId(store)) else emptyMap()
        } catch (e: Exception) { emptyMap() }
        val r = remote ?: return null
        if (r.isEmpty()) return null
        val s = store.source(m.sourceId) ?: return null
        return r[Nas.sharePath(s, m.relPath)]
    }

    private fun search(kind: String, title: String, year: Int?): Tmdb.SearchHit? {
        val k = "$kind|${NameParser.normalize(title)}|$year"
        if (!searchCache.containsKey(k)) {
            val prev = lastCands
            lastCands = emptyList()
            searchCache[k] = if (kind == "movie") matchMovie(title, year) else bestOf("tv", Recognize.asSeries(Recognize.analyze(title)), year)
            candCache[k] = lastCands
            lastCands = prev
        }
        lastCands = candCache[k].orEmpty() + lastCands
        return searchCache[k]
    }

    // ------------------------------------------------------------ chytré rozpoznání
    private val qCache = HashMap<String, List<Tmdb.SearchHit>>()
    private val altCache = HashMap<String, List<String>>()
    private val partsCache = HashMap<Int, List<Tmdb.SearchHit>>()
    private val candCache = HashMap<String, List<Pair<Tmdb.SearchHit, Double>>>()
    private var lastCands: List<Pair<Tmdb.SearchHit, Double>> = emptyList()
    private var series: MutableList<Pair<Recognize.Info, Int>>? = null

    private fun q(kind: String, q: String, y: Int?) = qCache.getOrPut("$kind|$q|$y") {
        if (kind == "movie") tmdb.searchMovie(q, y) else tmdb.searchTv(q, y)
    }

    private fun bestOf(kind: String, info: Recognize.Info, year: Int?): Tmdb.SearchHit? {
        if (info.full.isEmpty()) return null
        val r = Recognize.best(info, year, { a, b -> q(kind, a, b) },
            { h -> altCache.getOrPut("$kind|${h.id}") { tmdb.otherTitles(kind, h.id) } })
        lastCands = lastCands + r.candidates
        return r.hit
    }

    /** Id kolekce filmu (uložené v metadatech, jinak z TMDB). */
    fun collectionOf(movieId: Int, online: Boolean = true): Int? {
        store.metaRaw("col:movie:$movieId")?.let { return it.optInt("c").takeIf { c -> c > 0 } }
        if (!online || !tmdbOk) return null
        val c = tmdb.collectionId(movieId)
        store.putMeta("col:movie:$movieId", org.json.JSONObject().put("c", c ?: 0))
        return c
    }

    private fun parts(cid: Int) = partsCache.getOrPut(cid) { tmdb.collectionParts(cid) }

    private fun knownSeries(): MutableList<Pair<Recognize.Info, Int>> {
        series?.let { return it }
        val out = ArrayList<Pair<Recognize.Info, Int>>()
        store.allMedia().filter { it.kind == "movie" && it.tmdbId != null && it.matchState in setOf("manual", "matched") && it.titleGuess.isNotBlank() }
            .distinctBy { it.titleGuess to it.tmdbId }.forEach { m ->
                val a = Recognize.analyze(m.titleGuess)
                val c = collectionOf(m.tmdbId!!, online = false)
                if (a.base.isNotEmpty() && c != null) out += a to c
            }
        series = out
        return out
    }

    /** „Bigman 3“ / „ace vtura1“ → správný díl kolekce, s tolerancí překlepů a překladů. */
    fun matchMovie(title: String, year: Int?): Tmdb.SearchHit? {
        val info = Recognize.analyze(title)
        if (info.full.isEmpty()) return null
        val n = info.num
        if (n != null) {
            for ((a, cid) in knownSeries()) if (Recognize.sameSeries(a, info)) {
                val ps = parts(cid)
                if (n <= ps.size) return ps[n - 1]
            }
        }
        var hit = bestOf("movie", info, year) ?: return null
        if (n != null) {
            val cid = try { collectionOf(hit.id) } catch (e: TmdbException) { throw e } catch (e: Exception) { null }
            if (cid != null) {
                knownSeries() += info to cid
                if (Recognize.numIn(hit.title) != n && Recognize.numIn(hit.original) != n) {
                    val ps = parts(cid)
                    if (n <= ps.size) hit = ps[n - 1]
                }
            }
        }
        return hit
    }

    private fun saveSuggestions(mediaId: Long, title: String) {
        val info = Recognize.analyze(title)
        val arr = org.json.JSONArray()
        lastCands.distinctBy { it.first.kind to it.first.id }
            .map { (h, _) -> h to maxOf(Recognize.similarity(info, h.title), Recognize.similarity(info, h.original)) }
            .sortedByDescending { it.second }.take(5).forEach { (h, sim) ->
                arr.put(org.json.JSONObject().put("kind", h.kind).put("id", h.id).put("title", h.title)
                    .put("original", h.original).put("year", h.year).put("poster", h.posterPath ?: "")
                    .put("sim", Math.round(sim * 100) / 100.0))
            }
        store.putMeta("sugg:$mediaId", org.json.JSONObject().put("list", arr))
    }

    // ------------------------------------------------------------ po ruční opravě: další díly téže řady
    private fun fileInfo(m: MediaFile): Recognize.Info =
        if (m.kind == "movie" && m.titleGuess.isNotBlank()) Recognize.analyze(m.titleGuess)
        else Recognize.analyze(m.fileName.substringBeforeLast('.'))

    private val SXE_ANY = Regex("(?i)s\\d{1,2}[ ._-]*e\\d{1,3}|\\d{1,2}x\\d{2,3}")

    /** Opravím „Bigman 1“ → přiřadí se i Bigman 2–6. Vrací (počet, úlohy pro metadata). */
    fun propagate(ids: List<Long>, kind: String, tmdbId: Int, title: String): Pair<Int, List<Pair<String, Int>>> {
        val first = store.media(ids.first()) ?: return 0 to emptyList()
        val info = fileInfo(first)
        if (info.base.isEmpty()) return 0 to emptyList()
        val cands = store.allMedia().filter { it.id !in ids && it.matchState != "manual" && !SXE_ANY.containsMatchIn(it.fileName) }
            .map { it to fileInfo(it) }.filter { (_, a) -> a.num != null && Recognize.sameSeries(a, info) }
        if (cands.isEmpty()) return 0 to emptyList()
        if (kind == "movie") {
            val cid = collectionOf(tmdbId) ?: return 0 to emptyList()
            val ps = parts(cid)
            val pIds = ps.map { it.id }
            var k = info.num
            val off: Int
            if (tmdbId in pIds) {
                val j = pIds.indexOf(tmdbId)
                if (k == null) k = j + 1
                off = j - (k - 1)
            } else if (k != null) off = 0 else return 0 to emptyList()
            val jobs = LinkedHashSet<Pair<String, Int>>()
            var n = 0
            for ((m, a) in cands) {
                val idx = a.num!! - 1 + off
                if (idx in ps.indices) {
                    store.assignMovie(listOf(m.id), ps[idx].id)
                    jobs += "movie" to ps[idx].id
                    n++
                }
            }
            return n to jobs.toList()
        }
        store.assignShow(cands.map { it.first.id }, tmdbId, title)
        for ((m, a) in cands) store.update(m.id) { it.copy(season = it.season ?: 1, episode = a.num) }
        return cands.size to listOf("tv" to tmdbId)
    }

    /** Po vylepšení rozpoznávání zkusit znovu, co se dřív nepodařilo. */
    fun retryFailed() {
        if (store.getInt("recognize_version", 1) >= Recognize.VERSION) return
        store.allMedia().filter { it.matchState == "failed" }.forEach { m ->
            store.updateIfState(m.id, "failed") { it.copy(matchState = "new") }
        }
        store.putInt("recognize_version", Recognize.VERSION)
    }

    private fun ensureMeta(kind: String, id: Int) {
        val key = "$kind:$id"
        if (store.hasMeta(key)) return
        val m = if (kind == "movie") tmdb.movie(id) else tmdb.tv(id)
        if (m != null) store.putMeta(key, m.toJson())
    }

    fun fetchSeasons(tvId: Int, force: Boolean) {
        val seasons = store.shows().filter { it.tmdbId == tvId }
            .flatMap { s -> store.episodes(s.key).mapNotNull { it.season } }.toSet()
        for (s in seasons) {
            val key = "season:$tvId:$s"
            if (force || !store.hasMeta(key)) tmdb.season(tvId, s)?.let { store.putMeta(key, it.toJson()) }
        }
    }

    /** Počet videí v každé složce – nápověda pro rozpoznání seriálů. */
    private fun siblingsByDir(): Map<String, Int> =
        store.allMedia().groupingBy { "${it.sourceId}|${it.relPath.substringBeforeLast('/', "")}" }.eachCount()

    private fun parseRow(r: MediaFile, sib: Map<String, Int>): NameParser.Parsed = try {
        NameParser.parse(r.relPath, sib["${r.sourceId}|${r.relPath.substringBeforeLast('/', "")}"] ?: 0)
    } catch (e: Exception) {          // nečekaný název nesmí shodit celý sken
        NameParser.Parsed("movie", r.fileName.substringBeforeLast('.'), null, null, null)
    }

    /**
     * Po zlepšení pravidel (NameParser.VERSION) přeřadit soubory, kterým nové rozpoznání dá jiný typ
     * (film ↔ díl). Ručně opravené („manual“) se nemění.
     */
    fun reclassify() {
        if (store.getInt("parser_version", 1) >= NameParser.VERSION) return
        val sib = siblingsByDir()
        var n = 0
        for (m in store.allMedia()) {
            if (m.matchState == "manual" || m.matchState == "new") continue
            val p = parseRow(m, sib)
            if (p.kind != m.kind) {
                store.updateIfState(m.id, m.matchState) { it.copy(matchState = "new") }
                n++
            } else if (m.kind == "episode" && m.epTitle == null && p.epTitle != null) {
                store.updateIfState(m.id, m.matchState) { it.copy(epTitle = p.epTitle) }   // jen doplnit název dílu
            }
        }
        store.putInt("parser_version", NameParser.VERSION)
        if (n > 0) progress("Přeřazuji $n souborů (film/seriál)…")
    }

    fun matchNew() {
        val sib = siblingsByDir()
        val rows = store.allMedia().filter { it.matchState == "new" }
        rows.forEachIndexed { i, r ->
            if (cancelled()) return
            val cur = store.media(r.id) ?: return@forEachIndexed
            if (cur.matchState != "new") return@forEachIndexed   // mezitím ručně opraveno
            var p = parseRow(r, sib)
            lastCands = emptyList()
            if (i % 5 == 0 || i == rows.size - 1) progress("Rozpoznávám (${i + 1}/${rows.size}): ${p.title}")
            var tmdbId: Int? = null
            var state = "new"
            val rm = remoteMatch(r)
            if (rm != null) {
                // už rozpoznané na jiném zařízení (společná databáze na NASu) – bez hledání
                val k = rm.k.split(':')
                tmdbId = k[1].toIntOrNull()
                state = if (rm.manual) "manual" else "matched"
                p = if (k[0] == "tv" && k.size == 4) p.copy(kind = "episode", season = k[2].toIntOrNull(), episode = k[3].toIntOrNull())
                else p.copy(kind = "movie", season = null, episode = null)
                try { tmdbId?.let { ensureMeta(if (p.kind == "movie") "movie" else "tv", it) } } catch (_: Exception) {}
            } else if (tmdbOk) {
                try {
                    var hit = search(if (p.kind == "movie") "movie" else "tv", p.title, p.year)
                    if (hit == null && p.kind == "movie") {
                        // „Bigman 3“ může být na TMDB seriál (TV filmy) → díl 3 1. řady
                        val fi = Recognize.analyze(p.title)
                        if (fi.num != null && fi.base.isNotEmpty()) {
                            val tv = bestOf("tv", Recognize.Info(fi.base, fi.base, null, ""), null)
                            if (tv != null && Recognize.similarity(fi, tv.title) >= Recognize.GOOD) {
                                hit = tv
                                p = NameParser.Parsed("episode", tv.title, null, 1, fi.num, fi.sub.ifEmpty { null })
                            }
                        }
                    }
                    if (hit == null && p.kind == "episode") {
                        val dirs = r.relPath.split('/').dropLast(1).reversed()
                        for (d in dirs) {
                            val fp = NameParser.parse("$d/x.mkv")
                            if (fp.title.isNotBlank() && !Regex("(?i)(season|serie|řada|rada)\\s*\\d").containsMatchIn(d)) {
                                hit = search("tv", fp.title, null)
                                if (hit != null) break
                            }
                        }
                    }
                    if (hit == null && p.kind == "episode" && p.title.isNotBlank()) {
                        // „Bigman/Bigman 3.avi“ nemusí být seriál – zkusit jako díl filmové řady
                        val st = r.fileName.substringBeforeLast('.')
                        val fi = Recognize.analyze(st)
                        if (fi.num != null && !SXE_ANY.containsMatchIn(st)) {
                            matchMovie(st, null)?.let { mh ->
                                hit = mh
                                p = NameParser.Parsed("movie", st, null, null, null)
                            }
                        }
                    }
                    state = if (hit != null) "matched" else "failed"
                    val h = hit
                    if (h != null) {
                        tmdbId = h.id
                        ensureMeta(if (p.kind == "movie") "movie" else "tv", h.id)
                    } else {
                        failed++
                        try { saveSuggestions(r.id, p.title) } catch (_: Exception) {}
                    }
                } catch (e: TmdbException) {
                    errors += e.message ?: "TMDB"
                    tmdbOk = false                // dál už TMDB nezkoušet, položky zůstanou „new“
                } catch (e: Exception) {
                    state = "new"
                }
            }
            if (p.kind == "episode") {
                val key = if (tmdbId != null) "tmdb:$tmdbId" else "name:${NameParser.normalize(p.title)}"
                store.ensureShow(key, tmdbId, p.title)
                store.updateIfState(r.id, "new") {
                    it.copy(kind = "episode", titleGuess = p.title, yearGuess = p.year, season = p.season,
                        episode = p.episode, tmdbId = null, showKey = key, matchState = state, epTitle = p.epTitle)
                }
            } else {
                store.updateIfState(r.id, "new") {
                    it.copy(kind = "movie", titleGuess = p.title, yearGuess = p.year, season = null, episode = null,
                        tmdbId = tmdbId, showKey = null, matchState = state)
                }
            }
            if (i % 300 == 299) {             // úklid prázdných seriálů jen občas (je to O(n))
                store.cleanupShows()
                store.save()
            }
            notifyChanged()
        }
        store.cleanupShows()
        store.save()
    }

    // ============================================================ 3) metadata
    fun fetchMeta(force: Boolean) {
        if (!tmdbOk) return
        val movies = store.allMedia().filter { it.kind == "movie" }.mapNotNull { it.tmdbId }.toSet()
        val tvs = store.shows().mapNotNull { it.tmdbId }.toSet()
        val jobs = movies.map { "movie" to it } + tvs.map { "tv" to it }
        jobs.forEachIndexed { i, (kind, id) ->
            if (cancelled()) return
            try {
                val key = "$kind:$id"
                // starší metadata filmů bez údaje o kolekci jednou doplnit (řada Kolekce na Domů)
                if (force || !store.hasMeta(key) || (kind == "movie" && store.metaRaw(key)?.has("col") == false)) {
                    progress("Stahuji metadata (${i + 1}/${jobs.size})…")
                    val m = if (kind == "movie") tmdb.movie(id) else tmdb.tv(id)
                    if (m != null) store.putMeta(key, m.toJson())
                }
                if (kind == "tv") fetchSeasons(id, force)
                notifyChanged()
            } catch (e: TmdbException) {
                errors += e.message ?: "TMDB"
                return
            } catch (_: Exception) {
            }
        }
    }

    /** Metadata jednoho titulu (po opravě shody / úpravě) – nezávisle na skenu. */
    fun fetchTitle(kind: String, id: Int) {
        val m = if (kind == "movie") tmdb.movie(id) else tmdb.tv(id)
        if (m != null) store.putMeta("$kind:$id", m.toJson())
        if (kind == "tv") fetchSeasons(id, true)
    }

    fun run(forceMeta: Boolean = false) {
        Nas.configure(store)
        tmdb.refresh = forceMeta
        scanSources()
        reclassify()
        retryFailed()
        matchNew()
        fetchMeta(forceMeta)
        store.save()
        notifyChanged(true)
    }
}
