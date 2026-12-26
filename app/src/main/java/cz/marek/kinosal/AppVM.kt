package cz.marek.kinosal

import android.app.Application
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Obrazovky (vlastní zásobník – Zpět vrací o jednu zpět). */
sealed class Screen {
    data class Movie(val mediaId: Long) : Screen()
    data class Series(val showKey: String) : Screen()
    data class Person(val id: Int?, val name: String, val profile: String?) : Screen()
}

@OptIn(UnstableApi::class)
class AppVM(app: Application) : AndroidViewModel(app) {
    val store = Store(app)
    val lib = Library(store)

    /** Zvyšuje se při každé změně knihovny – UI podle něj přepočítá seznamy. */
    var version by mutableIntStateOf(0)
        private set
    var themeMode by mutableStateOf(store.theme)
    var scanning by mutableStateOf(false)
        private set
    var scanStatus by mutableStateOf("")
    var message by mutableStateOf<String?>(null)
    var contextItem by mutableStateOf<PosterItem?>(null)     // menu po dlouhém stisku

    // navigace
    val stack = mutableStateListOf<Screen>()
    var tab by mutableIntStateOf(0)
    var query by mutableStateOf("")
    var viewMode by mutableStateOf(store.viewMode)
        private set
    fun setView(m: String) { viewMode = m; store.viewMode = m }
    var sortMovies by mutableIntStateOf(store.getInt("sort_movies", 0))
    var sortShows by mutableIntStateOf(store.getInt("sort_shows", 0))
    var filterState by mutableIntStateOf(store.getInt("filter_state", 0))
    var filterGenre by mutableStateOf<String?>(null)
    var filterCollection by mutableStateOf<Pair<Int, String>?>(null)

    // ---------- nastavitelná karta Domů
    var homeLayout by mutableStateOf(HomeLayout.load(store))
        private set
    fun saveHomeLayout(lay: List<HomeLayout.Sec>?) {
        HomeLayout.save(store, lay)
        homeLayout = lay ?: HomeLayout.defaults()
    }
    fun hideHomeSection(id: String) = saveHomeLayout(homeLayout.map { if (it.id == id) it.copy(on = false) else it })
    fun moveHomeSection(id: String, dir: Int) {
        val on = homeLayout.filter { it.on }
        val i = on.indexOfFirst { it.id == id }
        val j = i + dir
        if (i < 0 || j !in on.indices) return
        val a = homeLayout.indexOf(on[i]); val b = homeLayout.indexOf(on[j])
        val l = homeLayout.toMutableList()
        l[a] = on[j]; l[b] = on[i]
        saveHomeLayout(l)
    }
    fun showCollection(id: Int, name: String) {
        stack.clear()
        tab = 1
        filterGenre = null
        filterCollection = id to name
    }

    // pád z minulého spuštění → nouzový režim (bez auto-hledání, skenu a přehrávání)
    var crashText by mutableStateOf(KinosalApp.readCrash(app))
        private set
    val safeMode = crashText != null

    /**
     * Pojistka pro všechny úlohy na pozadí: chyba (i Error jako OutOfMemoryError / NoClassDefFoundError)
     * neshodí aplikaci, jen se ukáže hláška a zapíše se jako nefatální.
     */
    private val guard = CoroutineExceptionHandler { _, e ->
        android.util.Log.e("Kinosal", "Chyba na pozadí", e)
        viewModelScope.launch(Dispatchers.Main) { message = "⚠ Chyba: ${e.javaClass.simpleName}: ${e.message ?: ""}".take(300) }
    }
    private val bg: CoroutineScope get() = CoroutineScope(viewModelScope.coroutineContext + guard)

    /** Přehrávání mimo domov přes pCloud / OneDrive. */
    val away = AwayVM(this) { bg }
    fun describeCloud(e: Throwable): String = when (e) {
        is CloudError -> e.message.orEmpty()
        is java.net.UnknownHostException, is java.net.ConnectException -> "Telefon teď není připojený k internetu."
        else -> e.message ?: e.javaClass.simpleName
    }

    // přehrávač
    /** Přehrávač (jádro VLC); vytvoří se při prvním přehrání. */
    var player by mutableStateOf<VlcEngine?>(null)
        private set
    /** top = video nahoře, pod ním informace (jako TV Watch) · full = celá obrazovka · hidden */
    var playerMode by mutableStateOf("hidden")
    var current by mutableStateOf<MediaFile?>(null)
        private set
    var playing by mutableStateOf(false)
        private set
    var buffering by mutableStateOf(false)
        private set
    var playError by mutableStateOf<String?>(null)
    var tracksVersion by mutableIntStateOf(0)
        private set
    var inPip by mutableStateOf(false)
    /** Poměr stran videa (pro okno PiP). */
    var videoAspect by mutableStateOf(16f / 9f)
        private set

    // záložka „Složky“ – procházení sdílených složek
    var browseSourceId by mutableStateOf<String?>(null)
    var browsePath by mutableStateOf("")

    /** O složku výš; na nejvyšší úrovni zpět na seznam zdrojů. Vrací false, když už není kam. */
    fun browseUp(): Boolean {
        if (browseSourceId == null) return false
        if (browsePath.isEmpty()) browseSourceId = null
        else browsePath = browsePath.substringBeforeLast('/', "")
        return true
    }

    /** Cache výpisů složek (paměť + disk) – Složky se otevřou hned, server se dotáže na pozadí. */
    private val folderCache = object : LinkedHashMap<String, List<SmbPool.Entry>>(64, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, List<SmbPool.Entry>>?) = size > 400
    }
    private val folderCacheFile get() = java.io.File(getApplication<Application>().cacheDir, "folders.json")
    private var folderCacheLoaded = false

    private fun loadFolderCache() {
        if (folderCacheLoaded) return
        folderCacheLoaded = true
        try {
            val o = org.json.JSONObject(folderCacheFile.readText())
            o.keys().forEach { k ->
                val a = o.getJSONArray(k)
                folderCache[k] = (0 until a.length()).map { i ->
                    val e = a.getJSONArray(i)
                    SmbPool.Entry(e.getString(0), e.getInt(1) == 1, e.getLong(2), e.getLong(3))
                }
            }
        } catch (_: Exception) {}
    }

    private fun saveFolderCache() {
        try {
            val o = org.json.JSONObject()
            synchronized(folderCache) {
                folderCache.forEach { (k, v) ->
                    o.put(k, org.json.JSONArray(v.map { org.json.JSONArray().put(it.name).put(if (it.isDir) 1 else 0).put(it.size).put(it.mtime) }))
                }
            }
            folderCacheFile.writeText(o.toString())
        } catch (_: Exception) {}
    }

    suspend fun cachedFolder(src: SmbSource, rel: String): List<SmbPool.Entry>? = withContext(Dispatchers.IO) {
        synchronized(folderCache) { loadFolderCache(); folderCache["${src.id}|$rel"] }
    }

    suspend fun listFolder(src: SmbSource, rel: String): List<SmbPool.Entry> =
        withContext(Dispatchers.IO) {
            val t0 = System.currentTimeMillis()
            val r = try { safeCall { SmbPool.list(src, rel) } } catch (e: Exception) {
                android.util.Log.i("Kinosal", "výpis '$rel' selhal po ${System.currentTimeMillis() - t0} ms: ${e.message}")
                throw e
            }
            android.util.Log.i("Kinosal", "výpis '$rel': ${r.size} položek za ${System.currentTimeMillis() - t0} ms")
            synchronized(folderCache) { folderCache["${src.id}|$rel"] = r }
            saveFolderCache()
            r
        }

    /** Přehrát video ze složky – když ještě není v knihovně (malé, nové…), přidá se a rozpozná při příštím skenu. */
    fun playPath(src: SmbSource, rel: String, size: Long, mtime: Long, subs: List<String>) {
        if (store.mediaByPath(src.id, rel) == null) store.upsertFile(src.id, rel, size, mtime, subs)
        val m = store.mediaByPath(src.id, rel) ?: return
        bump()
        play(m.id)
    }

    // hledání serverů v síti
    val discovery = NetDiscovery(app)

    private var scanJob: Job? = null
    private var cancelFlag = false
    private var retriedWithoutSubs = false
    private var watchdog: Job? = null
    private var recoveries = 0

    /** Celá příčina chyby (i s „Caused by“). */
    fun describeError(e: Throwable): String {
        val parts = mutableListOf<String>()
        var c: Throwable? = e
        var depth = 0
        while (c != null && depth < 6) {
            val msg = c.message?.takeIf { it.isNotBlank() }
            parts += "${c.javaClass.simpleName}${if (msg != null) ": $msg" else ""}"
            c = c.cause.takeIf { it !== c }
            depth++
        }
        return parts.distinct().joinToString("\n← ")
    }

    init {
        Downloads.init(app)
        Nas.configure(store)
        // metadata z disku do paměti na pozadí → první zobrazení knihovny se neseká
        bg.launch(Dispatchers.IO) {
            try { store.warmMeta() } catch (_: Exception) {}
            withContext(Dispatchers.Main) { bump() }
        }
        // průběžné ukládání knihovny a pozice přehrávání
        bg.launch {
            while (isActive) {
                delay(5000)
                if (current != null && player?.isPlaying == true) saveProgress()
                withContext(Dispatchers.IO) { try { store.save() } catch (_: Throwable) {} }
            }
        }
        // automatický start až PO vytvoření ViewModelu (na hlavním vlákně, mimo jakýkoli snímek stavu)
        if (!safeMode) {
            viewModelScope.launch(guard) {
                if (store.sources().isNotEmpty()) {
                    wakeServers()
                    scan()
                    checkServerIps()
                } else if (store.autoDiscover) {
                    discover()
                }
            }
        }
    }

    // ============================================================ probuzení NAS a společný průběh s PC
    var syncStatus by mutableStateOf<String?>(null)
        private set
    @Volatile private var syncing = false

    /** Wake-on-LAN pro zdroje s vyplněnou MAC adresou. */
    fun wakeServers() {
        val srcs = store.sources().filter { it.mac.isNotBlank() }
        if (srcs.isEmpty()) return
        bg.launch(Dispatchers.IO) { srcs.forEach { WakeOnLan.send(it.mac, it.host) } }
    }

    /** Databáze sledování na NASu (.kinosal/sync) – sladí pokračování a zhlédnuté s PC a dalšími zařízeními. */
    /** První spuštění / první zdroj: zeptat se na složku pro databázi sledování. */
    val askSyncLocation: Boolean
        get() = NasSync.target(store) == null && store.getString("sync_asked") == null && store.sources().isNotEmpty()
    fun syncAsked() = store.putString("sync_asked", "1")
    fun chooseSyncLocation(s: SmbSource) {
        NasSync.setTarget(store, s)
        if (DbIo.isCloud(s)) Clouds.get(s.host.removePrefix("cloud:"))?.let { away.useAsDefault(it) }      // totéž pro videa na cestu
        store.syncProgress = true
        store.putString("common_hash", null)      // nová složka → sloučit nastavení (u čisté instalace = obnovit)
        store.putString("matches_hash", null)
        Nas.configure(store)
        syncAsked()
        message = "Data Kinosálu: ${NasSync.label(s)}"
        bump()
        syncNow(manual = true)
    }

    fun syncNow(manual: Boolean = false) {
        if ((!store.syncProgress && !manual) || syncing) return
        if (NasSync.target(store) == null) { syncStatus = "Není vybraná složka pro databázi."; return }
        Nas.configure(store)
        syncing = true
        bg.launch(Dispatchers.IO) {
            val r = try { NasSync.sync(store) } catch (e: Exception) { NasSync.Result(0, emptyList(), e.message ?: "chyba") }
            // společná knihovna: nastavení, zdroje, rozpoznané soubory, metadata (Nas.kt)
            val lib = if (r.error == null) try { LibSync.syncAll(store) } catch (e: Exception) { null } else null
            syncing = false
            if (lib != null) ui {
                if (lib.settings) {
                    themeMode = store.theme
                    message = "Nastavení převzato ze společné databáze"
                }
                when {
                    lib.sources -> scan()
                    lib.jobs.isNotEmpty() -> { bump(); lib.jobs.forEach { (k, id) -> fetchNow(k, id) } }
                    lib.settings -> bump()
                }
            }
            ui {
                val fmt = java.text.SimpleDateFormat("HH:mm", java.util.Locale("cs", "CZ"))
                val day = java.text.SimpleDateFormat("d.M. HH:mm", java.util.Locale("cs", "CZ"))
                val t = fmt.format(java.util.Date())
                val devs = r.devices.joinToString { "${it.first} (${day.format(java.util.Date((it.second * 1000).toLong()))})" }
                    .ifEmpty { "zatím žádná další zařízení" }
                syncStatus = when {
                    r.error != null -> "$t – ⚠ ${r.error}"
                    else -> "$t – sladěno (převzato ${r.taken}). Další zařízení: $devs"
                }
                if (r.taken > 0) bump()
                if (manual) message = if (r.error != null) syncStatus else "Sladěno, převzato z jiných zařízení: ${r.taken}"
            }
        }
    }

    /** Zavřít hlášení o pádu a pokračovat normálně. */
    fun dismissCrash() {
        try { KinosalApp.crashFile(getApplication()).delete() } catch (_: Throwable) {}
        crashText = null
    }

    fun clearLibrary() {
        bg.launch(Dispatchers.IO) {
            store.clearLibrary()
            withContext(Dispatchers.Main) { message = "Knihovna vymazána – spusťte Aktualizovat."; bump() }
        }
    }

    // ============================================================ hledání v síti
    fun discover() {
        discovery.start(bg)
    }

    /**
     * Při startu: pokud mDNS/NetBIOS najde uložený server pod stejným jménem s jinou IP
     * (router přidělil novou adresu), IP se tiše opraví a knihovna se znovu načte.
     */
    private fun checkServerIps() {
        val named = store.sources().filter { it.serverName.isNotBlank() && NetUtil.isIpv4(it.host) }
        if (named.isEmpty()) return
        discover()
        bg.launch {
            discovery.awaitDone()
            var changed = false
            for (s in store.sources()) {
                if (s.serverName.isBlank() || !NetUtil.isIpv4(s.host)) continue
                val hit = discovery.servers.value.firstOrNull {
                    it.name.equals(s.serverName, ignoreCase = true) && ("mDNS" in it.sources || "NetBIOS" in it.sources)
                } ?: continue
                if (hit.ip != s.host) {
                    store.saveSource(s.copy(host = hit.ip))
                    changed = true
                }
            }
            if (changed) {
                SmbPool.reset()
                if (!scanning) scan()
            }
        }
    }

    suspend fun listShares(host: String, user: String, password: String, domain: String): List<String> =
        withContext(Dispatchers.IO) { safeCall { Shares.list(host, user, password, domain) } }

    suspend fun listFolders(host: String, share: String, path: String, user: String, password: String, domain: String): List<String> =
        withContext(Dispatchers.IO) { safeCall { Shares.folders(host, share, path, user, password, domain) } }

    /** SMB knihovny umí vyhodit i Error (NoClassDefFoundError…) – převést na Exception, ať ho UI zachytí. */
    private inline fun <T> safeCall(block: () -> T): T = try {
        block()
    } catch (e: Exception) {
        throw e
    } catch (t: Throwable) {
        throw RuntimeException("${t.javaClass.simpleName}: ${t.message}", t)
    }

    /** Zdroj vybraný z hledání v síti – rovnou uložit a načíst knihovnu. */
    fun addFoundSource(s: SmbSource) {
        saveSource(s)
        discovery.stop()
    }

    /** Více složek najednou → jeden zdroj na složku, pak jedna aktualizace knihovny. */
    fun addFoundSources(list: List<SmbSource>) {
        if (list.isEmpty()) return
        list.forEach { store.saveSource(it) }
        SmbPool.reset()
        discovery.stop()
        message = if (list.size == 1) "Přidán zdroj ${list[0].name}" else "Přidáno ${list.size} zdrojů"
        scan()
    }

    fun bump() {
        version++
    }

    private fun ui(block: () -> Unit) {
        viewModelScope.launch(Dispatchers.Main.immediate) { block() }
    }

    // ============================================================ sken knihovny
    fun scan(force: Boolean = false) {
        if (scanning) return
        if (store.sources().isEmpty()) {
            message = "Nejdřív přidejte Samba zdroj (Nastavení)."
            return
        }
        scanning = true
        cancelFlag = false
        scanStatus = "Začínám…"
        scanJob = bg.launch(Dispatchers.IO) {
            var lastProgress = 0L
            val sc = Scanner(store,
                // hlášení průběhu nejvýš ~3× za sekundu – jinak tisíce složek zahltí hlavní vlákno
                progress = { s ->
                    val now = System.currentTimeMillis()
                    if (now - lastProgress > 300) { lastProgress = now; ui { scanStatus = s } }
                },
                changed = { ui { bump() } },
                cancelled = { cancelFlag })
            try {
                if (force) store.deleteAllMeta()
                sc.run(force)
            } catch (e: Throwable) {        // i Error – sken nesmí shodit aplikaci
                sc.errors += "${e.javaClass.simpleName}: ${e.message ?: ""}"
            }
            withContext(Dispatchers.Main) {
                scanning = false
                val parts = listOfNotNull(
                    if (sc.added > 0) "nové: ${sc.added}" else null,
                    if (sc.removed > 0) "odebráno: ${sc.removed}" else null,
                    if (sc.failed > 0) "nerozpoznáno: ${sc.failed}" else null,
                )
                scanStatus = if (parts.isEmpty()) "Knihovna je aktuální" else "Hotovo – " + parts.joinToString(", ")
                if (sc.errors.isNotEmpty()) message = "⚠ " + sc.errors.distinct().take(3).joinToString("\n")
                bump()
                syncNow()
            }
        }
    }

    fun cancelScan() {
        cancelFlag = true
    }

    /** Metadata jednoho titulu hned (nečeká na sken). */
    fun fetchNow(kind: String, id: Int, after: (() -> Unit)? = null) {
        if (store.tmdbKey.isBlank()) return
        bg.launch(Dispatchers.IO) {
            try {
                Scanner(store).fetchTitle(kind, id)
            } catch (e: Exception) {
                ui { message = "TMDB: ${e.message}" }
            }
            withContext(Dispatchers.Main) {
                bump()
                after?.invoke()
            }
        }
    }

    // ============================================================ TMDB pro dialogy
    private fun tmdb() = Tmdb(store.tmdbKey, store.language)

    suspend fun search(query: String, year: Int?, kind: String): List<Tmdb.SearchHit> = withContext(Dispatchers.IO) {
        if (kind == "movie") tmdb().searchMovie(query, year) else tmdb().searchTv(query, year)
    }

    /** Přímé + chytré hledání (překlepy, slepená slova, SK/EN názvy); druhá hodnota = nejpravděpodobnější. */
    suspend fun smartSearch(query: String, year: Int?, kind: String): Pair<List<Tmdb.SearchHit>, Set<Int>> =
        withContext(Dispatchers.IO) {
            val t = tmdb()
            val fn: (String, Int?) -> List<Tmdb.SearchHit> = { q, y -> if (kind == "movie") t.searchMovie(q, y) else t.searchTv(q, y) }
            val direct = fn(query, year)
            var info = Recognize.analyze(query)
            if (kind == "tv") info = Recognize.asSeries(info)
            val cands = try {
                Recognize.best(info, year, fn, { h -> t.otherTitles(kind, h.id) }, maxQ = 8).candidates.map { it.first }
            } catch (e: Exception) { emptyList() }
            val top = cands.take(3)
            val all = (top + direct + cands.drop(3)).distinctBy { it.id }
            all to top.map { it.id }.toSet()
        }

    suspend fun fetchMeta(kind: String, id: Int): Meta? = withContext(Dispatchers.IO) {
        val m = if (kind == "movie") tmdb().movie(id) else tmdb().tv(id)
        if (m != null) store.putMeta("$kind:$id", m.toJson())
        m
    }

    suspend fun verifyKey(key: String): Boolean = withContext(Dispatchers.IO) { Tmdb(key).verify() }

    suspend fun loadPerson(id: Int?, name: String): PersonMeta? = withContext(Dispatchers.IO) {
        val pid = id ?: tmdb().searchPerson(name) ?: return@withContext null
        val cached = store.personMeta(pid)
        if (cached != null && cached.fetched > System.currentTimeMillis() - 14L * 86_400_000) return@withContext cached
        val p = tmdb().person(pid)
        if (p != null) store.putMeta("person:$pid", p.toJson())
        p
    }

    suspend fun testSource(s: SmbSource): String = withContext(Dispatchers.IO) {
        try {
            val names = SmbPool.test(s)
            "✓ Připojeno. Obsah: " + (names.take(12).joinToString(", ").ifEmpty { "(prázdné)" }) + if (names.size > 12) " …" else ""
        } catch (e: Throwable) {
            "✗ Chyba: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    // ============================================================ navigace
    fun open(s: Screen) {
        stack.add(s)
    }

    fun back(): Boolean {
        if (playerMode == "full") {
            minimize()
            return true
        }
        if (stack.isNotEmpty()) {
            stack.removeAt(stack.size - 1)
            return true
        }
        if (tab == 3 && browseUp()) return true
        return false
    }

    private fun replaceTop(s: Screen) {
        if (stack.isNotEmpty()) stack[stack.size - 1] = s else stack.add(s)
    }

    fun showGenre(genre: String, kind: String) {
        stack.clear()
        tab = if (kind == "tv") 2 else 1
        filterGenre = genre
    }

    // ============================================================ sledování a opravy
    /** Všechny soubory patřící k položce (film = všechny verze, seriál = všechny díly). */
    fun idsForMovie(mediaId: Long): List<Long> {
        val m = store.media(mediaId) ?: return emptyList()
        return if (m.tmdbId != null) store.allMedia().filter { it.kind == "movie" && it.tmdbId == m.tmdbId }.map { it.id }
        else listOf(m.id)
    }

    fun idsForShow(showKey: String): List<Long> = store.episodes(showKey).map { it.id }

    fun setWatched(ids: Collection<Long>, w: Boolean) {
        store.setWatched(ids, w)
        bump()
    }

    /** Opravit shodu / Najít v databázi – přepojí soubory na vybraný titul a hned stáhne data. */
    fun applyMatch(ids: List<Long>, kind: String, tmdbId: Int, title: String, fromScreen: Boolean) {
        if (ids.isEmpty()) return
        val wasMovie = store.media(ids.first())?.kind == "movie"
        val target: Screen = if (kind == "movie") {
            store.assignMovie(ids, tmdbId)
            Screen.Movie(ids.first())
        } else {
            Screen.Series(store.assignShow(ids, tmdbId, title))
        }
        if (fromScreen) replaceTop(target)
        bump()
        fetchNow(if (kind == "movie") "movie" else "tv", tmdbId)
        if (kind == "movie" || wasMovie) propagateMatch(ids, kind, tmdbId, title)
    }

    /** Opravená shoda „Bigman 1“ → stejně i Bigman 2–6 (další díly kolekce). */
    private fun propagateMatch(ids: List<Long>, kind: String, tmdbId: Int, title: String) {
        if (store.tmdbKey.isBlank()) return
        bg.launch(Dispatchers.IO) {
            val (n, jobs) = try { Scanner(store).propagate(ids, kind, tmdbId, title) } catch (e: Exception) { 0 to emptyList() }
            if (n == 0) return@launch
            store.save()
            ui { message = "Opraveno i pro dalších $n souborů téže řady" }
            withContext(Dispatchers.Main) { bump() }
            jobs.forEach { (k, id) -> fetchNow(k, id) }
        }
    }

    // ============================================================ návrhy shod
    data class Suggestion(val kind: String, val id: Int, val title: String, val original: String, val year: String, val sim: Double) {
        val label: String get() = buildString {
            append(title); if (year.isNotBlank()) append(" ($year)")
            if (original.isNotBlank() && original != title) append(" – $original")
            if (kind == "tv") append(" · seriál")
        }
    }

    class Pending(val media: MediaFile, val name: String, val options: List<Suggestion>)

    fun suggestionsFor(mediaId: Long): List<Suggestion> {
        val a = store.metaRaw("sugg:$mediaId")?.optJSONArray("list") ?: return emptyList()
        return (0 until a.length()).map { a.getJSONObject(it) }.map {
            Suggestion(it.optString("kind", "movie"), it.optInt("id"), it.optString("title"), it.optString("original"),
                it.optString("year"), it.optDouble("sim", 0.0))
        }
    }

    fun pendingSuggestions(): List<Pending> {
        val out = ArrayList<Pending>()
        val shows = HashSet<String>()
        for (m in store.allMedia().sortedBy { it.relPath }) {
            val unmatched = (m.kind == "movie" && m.tmdbId == null && m.matchState != "new") ||
                (m.kind == "episode" && m.showKey != null && store.show(m.showKey)?.tmdbId == null)
            if (!unmatched) continue
            if (m.kind == "episode" && !shows.add(m.showKey!!)) continue
            val sg = suggestionsFor(m.id)
            if (sg.isNotEmpty()) out += Pending(m, if (m.kind == "episode") "${m.titleGuess} (seriál)" else m.fileName, sg)
        }
        return out
    }

    fun applySuggestions(picks: List<Pair<MediaFile, Suggestion>>) {
        for ((m, s) in picks) {
            if (s.kind == "movie") store.assignMovie(listOf(m.id), s.id)
            else store.assignShow(if (m.kind == "episode" && m.showKey != null) idsForShow(m.showKey) else listOf(m.id), s.id, s.title)
        }
        bump()
        message = "Přiřazeno: ${picks.size}"
        picks.map { (if (it.second.kind == "movie") "movie" else "tv") to it.second.id }.distinct().forEach { (k, id) -> fetchNow(k, id) }
    }

    fun saveOverride(key: String, o: Override?) {
        store.setOverride(key, o)
        bump()
    }

    fun editEpisode(mediaId: Long, season: Int, episode: Int, o: Override?) {
        val m = store.media(mediaId) ?: return
        val changed = m.season != season || m.episode != episode
        store.update(mediaId) {
            it.copy(season = season, episode = episode, matchState = if (it.matchState == "new") "manual" else it.matchState)
        }
        store.setOverride("ep:$mediaId", o)
        bump()
        val tv = store.show(m.showKey)?.tmdbId
        if (changed && tv != null) fetchNow("tv", tv)
    }

    fun refreshMeta(s: Screen) {
        when (s) {
            is Screen.Movie -> store.media(s.mediaId)?.tmdbId?.let { store.deleteMeta("movie:$it"); fetchNow("movie", it) }
            is Screen.Series -> store.show(s.showKey)?.tmdbId?.let {
                store.deleteMeta("tv:$it")
                store.deleteMeta("season:$it:")
                fetchNow("tv", it)
            }
            else -> {}
        }
    }

    // ============================================================ zdroje a nastavení
    fun saveSource(s: SmbSource) {
        store.saveSource(s)
        SmbPool.reset()
        scan()
    }

    fun removeSource(id: String) {
        store.removeSource(id)
        bump()
    }

    fun setTheme(mode: String) {
        store.theme = mode
        themeMode = mode
    }

    fun setTmdbKey(key: String) {
        val changed = key.trim() != store.tmdbKey
        store.tmdbKey = key
        if (changed) {
            // dříve nerozpoznané zkusit znovu
            store.allMedia().filter { it.matchState == "failed" }.forEach { m -> store.update(m.id) { it.copy(matchState = "new") } }
            scan()
        }
    }

    fun setLanguage(lang: String) {
        if (lang == store.language) return
        store.language = lang
        scan(force = true)
    }

    fun saveSort(tabIdx: Int, idx: Int) {
        if (tabIdx == 2) {
            sortShows = idx
            store.putInt("sort_shows", idx)
        } else {
            sortMovies = idx
            store.putInt("sort_movies", idx)
        }
    }

    fun saveFilter(idx: Int) {
        filterState = idx
        store.putInt("filter_state", idx)
    }

    // ============================================================ přehrávač (VLC)
    private fun ensurePlayer(): VlcEngine {
        player?.let { return it }
        val p = VlcEngine(getApplication(), store, object : VlcEngine.Callbacks {
            override fun onPlaying(playing: Boolean) { this@AppVM.playing = playing }
            override fun onBuffering(buffering: Boolean) { this@AppVM.buffering = buffering }
            override fun onEnded() { this@AppVM.onEnded() }
            override fun onDirectFailed(posMs: Long) {
                // přímé smb:// nešlo (přihlášení, starý server, výpadek) → stejný soubor přes místní server Kinosálu
                val m = current ?: return
                SmbStats.lastError = "Přímé smb:// selhalo – čtu přes Kinosál"
                playNow(m.id, posMs + if (posMs > 0) 3000 else 0, viaProxy = true, recovering = true)
            }
            override fun onPrematureEnd(posMs: Long) {
                if (cloud != null) { cloudWait(posMs); return }
                val m = current ?: return
                if (recoveries++ < 3) {
                    SmbStats.lastError = "Spojení přerušeno – navazuji (${recoveries}×)"
                    playNow(m.id, posMs + 3000, viaProxy = true, recovering = true)
                } else {
                    playError = "Přehrávání se přerušilo (spojení se serverem). Zkuste to znovu." +
                        (SmbStats.lastError?.let { "\n← Samba: $it" } ?: "")
                }
            }
            override fun onError(msg: String) {
                if (cloud != null && recoveries < 40) { cloudWait(player?.time ?: 0L); return }
                val m = current
                if (m != null && m.subs.isNotEmpty() && !retriedWithoutSubs) {
                    retriedWithoutSubs = true
                    message = "Titulky se nepodařilo načíst – přehrávám bez nich."
                    playNow(m.id, player?.time ?: 0L, withSubs = false, viaProxy = true)
                    return
                }
                playError = msg + (SmbStats.lastError?.let { "\n← Samba: $it" } ?: "")
                android.util.Log.e("Kinosal", "Chyba přehrávání: $playError")
            }
            override fun onAspect(aspect: Float) { videoAspect = aspect }
            override fun onTracks() { tracksVersion++ }
        })
        p.fill = store.videoFill
        player = p
        return p
    }

    fun bumpTracks() { tracksVersion++ }

    /** Čas a délka (ms) pro ovládání. */
    fun posMs(): Long = player?.time ?: 0L
    fun durMs(): Long = player?.length ?: 0L
    fun seekTo(ms: Long) { player?.seekTo(ms) }

    /** Hraje se z cloudu (účet, stav hotového požadavku), jinak null. */
    var cloud by mutableStateOf<Pair<CloudAcc, AwayStatus>?>(null)
        private set
    private var startJob: Job? = null
    private var cloudJob: Job? = null

    /** Stažené v telefonu → odtud; doma přímo ze serveru; mimo domov z cloudu. */
    fun play(mediaId: Long, startMs: Long? = null) {
        val m = store.media(mediaId) ?: return
        val src = store.source(m.sourceId)
        startJob?.cancel()
        if (src == null || Downloads.file(store, m.sourceId, m.relPath) != null) { playNow(mediaId, startMs); return }
        startJob = viewModelScope.launch(guard) {
            if (withContext(Dispatchers.IO) { Away.reachable(src) }) playNow(mediaId, startMs)
            else {
                player?.let { if (it.isPlaying) pauseAndSave() }
                away.show(m, startMs, prepare = false)
            }
        }
    }

    fun playCloud(m: MediaFile, startMs: Long?, a: CloudAcc, st: AwayStatus) {
        playNow(m.id, startMs, cloud = a to st)
        away.prefetch(m, a)
    }

    /** Vypadl signál: počkat a navázat od stejného místa. */
    private fun cloudWait(posMs: Long) {
        val m = current ?: return
        val c = cloud ?: return
        recoveries++
        buffering = true
        SmbStats.lastError = "Čekám na připojení…"
        cloudJob?.cancel()
        cloudJob = viewModelScope.launch(guard) {
            delay(4000)
            if (current?.id == m.id && cloud == c) playNow(m.id, posMs + if (posMs > 3000) 3000 else 0, recovering = true, cloud = c)
        }
    }

    fun playNow(mediaId: Long, startMs: Long? = null, withSubs: Boolean = true, viaProxy: Boolean = false, recovering: Boolean = false,
                cloud: Pair<CloudAcc, AwayStatus>? = null) {
        val m = store.media(mediaId) ?: return
        val src = store.source(m.sourceId)
        if (src == null) {
            message = "Zdroj tohoto souboru už neexistuje."
            return
        }
        val p = ensurePlayer()
        if (current != null && current?.id != m.id) saveProgress()
        if (withSubs) retriedWithoutSubs = false
        if (!recovering) recoveries = 0
        current = m
        cloudJob?.cancel()
        this.cloud = cloud
        playError = null
        val start = startMs ?: store.progress(m.id)?.let { if (it.inProgress) it.position else 0L } ?: 0L
        val subs = if (!withSubs) emptyList() else (cloud?.second?.subs ?: m.subs).filter {
            it.substringAfterLast('.').lowercase() in setOf("srt", "ass", "ssa", "vtt", "sub")
        }
        if (!recovering) SmbStats.reset()
        p.play(src, m.relPath, maxOf(0L, start - 3000), subs, viaProxy, cloud)
        // přímé smb:// se může „zaseknout“ (server neodpovídá na přihlášení) → po 20 s zkusit místní server
        if (!viaProxy && cloud == null) {
            watchdog?.cancel()
            val id = m.id
            val st = maxOf(0L, start - 3000)
            watchdog = viewModelScope.launch(guard) {
                delay(20_000)
                val e = player
                if (current?.id == id && e != null && e.direct && !e.started && playError == null) {
                    SmbStats.lastError = "Přímé smb:// neodpovídá – čtu přes Kinosál"
                    playNow(id, st, withSubs, viaProxy = true)
                }
            }
        }
        if (playerMode == "hidden") playerMode = "top"      // video nahoře, informace pod ním (jako TV Watch)
        showDetailOf(m)
    }

    /** Pod videem ukázat detail toho, co hraje (když tam zrovna není). */
    private fun showDetailOf(m: MediaFile) {
        val want: Screen = if (m.kind == "episode" && m.showKey != null) Screen.Series(m.showKey) else Screen.Movie(m.id)
        val top = stack.lastOrNull()
        val already = when {
            top == want -> true
            top is Screen.Movie && want is Screen.Movie ->
                store.media(top.mediaId)?.tmdbId?.let { it == m.tmdbId } ?: false
            else -> false
        }
        if (!already) stack.add(want)
    }

    fun saveProgress() {
        val p = player ?: return
        val m = current ?: return
        val dur = p.length
        if (dur <= 0) return
        val pos = p.time
        val watched = pos >= dur * 0.92 || (dur > 600_000 && dur - pos < 120_000)
        if (watched) store.setProgress(m.id, 0, dur, true) else store.setProgress(m.id, pos, dur, null)
    }

    private fun onEnded() {
        val m = current ?: return
        store.setProgress(m.id, 0, player?.length?.takeIf { it > 0 } ?: 0, true)
        bump()
        if (sleepAfterEpisode) {           // časovač vypnutí „po tomto dílu“
            sleepAfterEpisode = false
            sleepUntil = 0L
            closePlayer()
            return
        }
        val next = if (store.autoplayNext) store.nextEpisode(m.id) else null
        when {
            next == null -> closePlayer()
            store.nextCountdown <= 0 -> play(next.id, 0)
            else -> {
                nextUp = next
                countdown = store.nextCountdown
                countdownJob?.cancel()
                countdownJob = viewModelScope.launch(guard) {
                    while (countdown > 0) { delay(1000); countdown-- }
                    val n = nextUp
                    nextUp = null
                    if (n != null) play(n.id, 0)
                }
            }
        }
    }

    // ---------------------------------------------------------------- odpočet dalšího dílu
    var nextUp by mutableStateOf<MediaFile?>(null)
        private set
    var countdown by mutableIntStateOf(0)
        private set
    private var countdownJob: Job? = null

    fun playNextNow() {
        countdownJob?.cancel()
        val n = nextUp ?: return
        nextUp = null
        play(n.id, 0)
    }

    fun cancelNext() {
        countdownJob?.cancel()
        nextUp = null
        closePlayer()
    }

    // ---------------------------------------------------------------- časovač vypnutí
    var sleepUntil by mutableLongStateOf(0L)
        private set
    var sleepAfterEpisode by mutableStateOf(false)
        private set
    private var sleepJob: Job? = null

    /** [minutes] = 0 vypnout, -1 = po tomto dílu. */
    fun setSleep(minutes: Int) {
        sleepJob?.cancel()
        sleepAfterEpisode = minutes == -1
        sleepUntil = if (minutes > 0) System.currentTimeMillis() + minutes * 60_000L else 0L
        if (minutes > 0) sleepJob = viewModelScope.launch(guard) {
            delay(minutes * 60_000L)
            sleepUntil = 0L
            pauseAndSave()
            message = "Časovač vypnutí: přehrávání pozastaveno"
        }
        message = when {
            minutes > 0 -> "Přehrávání se zastaví za $minutes min"
            minutes == -1 -> "Přehrávání se zastaví po tomto dílu"
            else -> "Časovač vypnutí zrušen"
        }
    }

    // ---------------------------------------------------------------- Chromecast
    var renderersVersion by mutableIntStateOf(0)
        private set

    fun startCastDiscovery() {
        val p = player ?: return
        p.onRenderersChanged = { renderersVersion++ }
        p.startRendererDiscovery()
    }

    // ---------------------------------------------------------------- stahování do telefonu
    /** id média → podíl staženo (0..1); přítomnost = právě se stahuje. */
    val downloading = androidx.compose.runtime.mutableStateMapOf<Long, Float>()
    private val cancelDownload = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()

    fun isDownloaded(m: MediaFile) = Downloads.file(store, m.sourceId, m.relPath) != null

    fun download(m: MediaFile) {
        if (m.id in downloading) return
        if (m.size > 0 && Downloads.freeSpace() < m.size + 200L * 1024 * 1024) {
            message = "V telefonu není dost místa (potřeba ${m.size / 1_048_576} MB)"
            return
        }
        downloading[m.id] = 0f
        cancelDownload.remove(m.id)
        bg.launch(Dispatchers.IO) {
            var ok = false
            var err: String? = null
            for (attempt in 1..5) {          // výpadek spojení → navázat (soubor .part se nemaže)
                try {
                    ok = Downloads.download(store, m.sourceId, m.relPath, m.size,
                        progress = { d, t -> ui { if (m.id in downloading) downloading[m.id] = if (t > 0) d.toFloat() / t else 0f } },
                        cancelled = { m.id in cancelDownload })
                    if (ok || m.id in cancelDownload) break
                } catch (e: Exception) { err = describeError(e) }
                delay(3000)
            }
            ui {
                downloading.remove(m.id)
                message = when {
                    ok -> "Staženo do telefonu: ${lib.mediaTitle(m).first}"
                    m.id in cancelDownload -> "Stahování zrušeno"
                    else -> "Stahování se nepodařilo" + (err?.let { ": $it" } ?: "")
                }
                bump()
            }
        }
    }

    fun cancelDownload(m: MediaFile) {
        cancelDownload += m.id
        Downloads.delete(m.sourceId, m.relPath)
    }

    fun deleteDownload(m: MediaFile) {
        Downloads.delete(m.sourceId, m.relPath)
        message = "Stažený soubor smazán"
        bump()
    }

    fun nextEpisode(): MediaFile? = current?.let { store.nextEpisode(it.id) }

    fun retry() {
        val m = current ?: return
        val pos = player?.time ?: 0L
        if (cloud != null) playNow(m.id, pos, cloud = cloud) else playNow(m.id, pos, viaProxy = player?.direct == false)
    }

    fun playNext() {
        val n = nextEpisode() ?: return
        saveProgress()
        play(n.id, 0)
    }

    fun togglePlay() {
        val p = player ?: return
        if (p.isPlaying) p.pause() else p.resume()
    }

    fun seekBy(ms: Long) {
        val p = player ?: return
        val dur = p.length
        val target = maxOf(0L, p.time + ms)
        p.seekTo(if (dur > 0) minOf(target, dur - 1000) else target)
    }

    /** Z celé obrazovky zpět: video nahoře, informace pod ním. */
    fun minimize() {
        if (current == null) {
            closePlayer()
            return
        }
        saveProgress()
        playerMode = "top"
        bump()
    }

    /** Celá obrazovka. */
    fun expand() {
        if (current != null) playerMode = "full"
    }

    fun closePlayer() {
        startJob?.cancel()
        cloudJob?.cancel()
        countdownJob?.cancel()
        nextUp = null
        saveProgress()
        player?.stop()
        current = null
        playing = false
        buffering = false
        playerMode = "hidden"
        bump()
        syncNow()
    }

    fun pauseAndSave() {
        player?.pause()
        saveProgress()
        bg.launch(Dispatchers.IO) { try { store.save() } catch (_: Exception) {} }
        syncNow()
    }

    override fun onCleared() {
        cancelFlag = true
        saveProgress()
        player?.release()
        player = null
        try { store.save() } catch (_: Exception) {}
        discovery.stop()
        super.onCleared()
    }
}
