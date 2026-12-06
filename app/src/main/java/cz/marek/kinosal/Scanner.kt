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
    private fun search(kind: String, title: String, year: Int?): Tmdb.SearchHit? {
        val k = "$kind|${NameParser.normalize(title)}|$year"
        if (searchCache.containsKey(k)) return searchCache[k]
        val res = if (kind == "movie") tmdb.searchMovie(title, year) else tmdb.searchTv(title, year)
        val hit = tmdb.pick(res, title, year)
        searchCache[k] = hit
        return hit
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
            val p = parseRow(r, sib)
            if (i % 5 == 0 || i == rows.size - 1) progress("Rozpoznávám (${i + 1}/${rows.size}): ${p.title}")
            var tmdbId: Int? = null
            var state = "new"
            if (tmdbOk) {
                try {
                    var hit = search(if (p.kind == "movie") "movie" else "tv", p.title, p.year)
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
                    state = if (hit != null) "matched" else "failed"
                    if (hit != null) {
                        tmdbId = hit.id
                        ensureMeta(if (p.kind == "movie") "movie" else "tv", hit.id)
                    } else failed++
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
                if (force || !store.hasMeta(key)) {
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
        scanSources()
        reclassify()
        matchNew()
        fetchMeta(forceMeta)
        store.save()
        notifyChanged(true)
    }
}
