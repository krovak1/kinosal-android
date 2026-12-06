package cz.marek.kinosal

import android.app.Application
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
    var sortMovies by mutableIntStateOf(store.getInt("sort_movies", 0))
    var sortShows by mutableIntStateOf(store.getInt("sort_shows", 0))
    var filterState by mutableIntStateOf(store.getInt("filter_state", 0))
    var filterGenre by mutableStateOf<String?>(null)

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

    suspend fun listFolder(src: SmbSource, rel: String): List<SmbPool.Entry> =
        withContext(Dispatchers.IO) { safeCall { SmbPool.list(src, rel) } }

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
                    scan()
                    checkServerIps()
                } else if (store.autoDiscover) {
                    discover()
                }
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
        val target: Screen = if (kind == "movie") {
            store.assignMovie(ids, tmdbId)
            Screen.Movie(ids.first())
        } else {
            Screen.Series(store.assignShow(ids, tmdbId, title))
        }
        if (fromScreen) replaceTop(target)
        bump()
        fetchNow(if (kind == "movie") "movie" else "tv", tmdbId)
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
                play(m.id, posMs + if (posMs > 0) 3000 else 0, viaProxy = true, recovering = true)
            }
            override fun onPrematureEnd(posMs: Long) {
                val m = current ?: return
                if (recoveries++ < 3) {
                    SmbStats.lastError = "Spojení přerušeno – navazuji (${recoveries}×)"
                    play(m.id, posMs + 3000, viaProxy = true, recovering = true)
                } else {
                    playError = "Přehrávání se přerušilo (spojení se serverem). Zkuste to znovu." +
                        (SmbStats.lastError?.let { "\n← Samba: $it" } ?: "")
                }
            }
            override fun onError(msg: String) {
                val m = current
                if (m != null && m.subs.isNotEmpty() && !retriedWithoutSubs) {
                    retriedWithoutSubs = true
                    message = "Titulky se nepodařilo načíst – přehrávám bez nich."
                    play(m.id, player?.time ?: 0L, withSubs = false, viaProxy = true)
                    return
                }
                playError = msg + (SmbStats.lastError?.let { "\n← Samba: $it" } ?: "")
                android.util.Log.e("Kinosal", "Chyba přehrávání: $playError")
            }
            override fun onAspect(aspect: Float) { videoAspect = aspect }
            override fun onTracks() { tracksVersion++ }
        })
        player = p
        return p
    }

    fun bumpTracks() { tracksVersion++ }

    /** Čas a délka (ms) pro ovládání. */
    fun posMs(): Long = player?.time ?: 0L
    fun durMs(): Long = player?.length ?: 0L
    fun seekTo(ms: Long) { player?.seekTo(ms) }

    fun play(mediaId: Long, startMs: Long? = null, withSubs: Boolean = true, viaProxy: Boolean = false, recovering: Boolean = false) {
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
        playError = null
        val start = startMs ?: store.progress(m.id)?.let { if (it.inProgress) it.position else 0L } ?: 0L
        val subs = if (!withSubs) emptyList() else m.subs.filter {
            it.substringAfterLast('.').lowercase() in setOf("srt", "ass", "ssa", "vtt", "sub")
        }
        if (!recovering) SmbStats.reset()
        p.play(src, m.relPath, maxOf(0L, start - 3000), subs, viaProxy)
        // přímé smb:// se může „zaseknout“ (server neodpovídá na přihlášení) → po 20 s zkusit místní server
        if (!viaProxy) {
            watchdog?.cancel()
            val id = m.id
            val st = maxOf(0L, start - 3000)
            watchdog = viewModelScope.launch(guard) {
                delay(20_000)
                val e = player
                if (current?.id == id && e != null && e.direct && !e.started && playError == null) {
                    SmbStats.lastError = "Přímé smb:// neodpovídá – čtu přes Kinosál"
                    play(id, st, withSubs, viaProxy = true)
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
        val next = if (store.autoplayNext) store.nextEpisode(m.id) else null
        if (next != null) play(next.id, 0) else closePlayer()
        bump()
    }

    fun nextEpisode(): MediaFile? = current?.let { store.nextEpisode(it.id) }

    fun retry() {
        val m = current ?: return
        val pos = player?.time ?: 0L
        play(m.id, pos, viaProxy = player?.direct == false)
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
        saveProgress()
        player?.stop()
        current = null
        playing = false
        buffering = false
        playerMode = "hidden"
        bump()
    }

    fun pauseAndSave() {
        player?.pause()
        saveProgress()
        bg.launch(Dispatchers.IO) { try { store.save() } catch (_: Exception) {} }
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
