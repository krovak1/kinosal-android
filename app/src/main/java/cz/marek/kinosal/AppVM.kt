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
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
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
    var player by mutableStateOf<ExoPlayer?>(null)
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
    private var autoSubsChecked = false
    private var retriedWithoutSubs = false

    /** Celá příčina chyby (Media3 hlásí jen „Source error“, skutečný důvod je v cause). */
    fun describeError(e: Throwable): String {
        val parts = mutableListOf<String>()
        if (e is PlaybackException) parts += e.errorCodeName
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

    // ============================================================ přehrávač
    private fun ensurePlayer(): ExoPlayer {
        val existing = player
        if (existing != null) return existing
        val ctx = getApplication<Application>()
        val renderers = DefaultRenderersFactory(ctx)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)
        val p = ExoPlayer.Builder(ctx, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(SmbDataSource.Factory(store)))
            // start po 1,5 s v zásobě (4K přes Wi-Fi), pak držet až 2 min dopředu; čas má přednost před velikostí
            .setLoadControl(DefaultLoadControl.Builder()
                .setBufferDurationsMs(20_000, 120_000, 1_500, 3_000)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build())
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(30_000)
            .build()
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguages("cs", "cze", "ces", "sk", "en")
            .setPreferredTextLanguages("cs", "cze", "ces", "sk")
            .build()
        p.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
            }

            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_ENDED) onEnded()
            }

            override fun onPlayerError(error: PlaybackException) {
                // externí titulky se nepodařilo načíst → pustit video znovu bez nich
                val m = current
                if (m != null && m.subs.isNotEmpty() && !retriedWithoutSubs) {
                    retriedWithoutSubs = true
                    val pos = player?.currentPosition ?: 0L
                    message = "Titulky se nepodařilo načíst – přehrávám bez nich."
                    play(m.id, pos, withSubs = false)
                    return
                }
                playError = describeError(error)
                android.util.Log.e("Kinosal", "Chyba přehrávání: $playError", error)
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    videoAspect = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                tracksVersion++
                if (!autoSubsChecked && !tracks.isEmpty) {
                    autoSubsChecked = true
                    autoDisableSubsForCzechAudio(tracks)
                }
            }
        })
        player = p
        return p
    }

    /** Při českém/slovenském zvuku titulky automaticky nezapínat. */
    private fun autoDisableSubsForCzechAudio(tracks: Tracks) {
        val p = player ?: return
        for (g in tracks.groups) {
            if (g.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until g.length) {
                if (!g.isTrackSelected(i)) continue
                val lang = (g.getTrackFormat(i).language ?: "").lowercase()
                if (lang.startsWith("cs") || lang.startsWith("cz") || lang.startsWith("sk") || lang == "slo") {
                    p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
                }
            }
        }
    }

    private fun subMime(path: String): String? = when (path.substringAfterLast('.').lowercase()) {
        "srt" -> MimeTypes.APPLICATION_SUBRIP
        "ass", "ssa" -> MimeTypes.TEXT_SSA
        "vtt" -> MimeTypes.TEXT_VTT
        else -> null
    }

    fun play(mediaId: Long, startMs: Long? = null, withSubs: Boolean = true) {
        val m = store.media(mediaId) ?: return
        val src = store.source(m.sourceId)
        if (src == null) {
            message = "Zdroj tohoto souboru už neexistuje."
            return
        }
        val p = ensurePlayer()
        if (current != null) saveProgress()
        if (withSubs) retriedWithoutSubs = false
        current = m
        playError = null
        autoSubsChecked = false
        val start = startMs ?: store.progress(m.id)?.let { if (it.inProgress) it.position else 0L } ?: 0L
        val subs = if (!withSubs) emptyList() else m.subs.mapNotNull { rel ->
            val mime = subMime(rel) ?: return@mapNotNull null
            val name = rel.substringAfterLast('/')
            val parts = name.lowercase().split('.')
            val lang = if (parts.size >= 3 && parts[parts.size - 2].length in 2..3) parts[parts.size - 2] else null
            MediaItem.SubtitleConfiguration.Builder(SmbPool.uri(src.id, rel))
                .setMimeType(mime).setLanguage(lang).setLabel(name).build()
        }
        val item = MediaItem.Builder()
            .setUri(SmbPool.uri(src.id, m.relPath))
            .setMediaId(m.id.toString())
            .setSubtitleConfigurations(subs)
            .build()
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).clearOverrides().build()
        SmbStats.reset()
        p.setMediaItem(item, maxOf(0L, start - 3000))
        p.prepare()
        p.playWhenReady = true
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
        val dur = p.duration
        if (dur == C.TIME_UNSET || dur <= 0) return
        val pos = p.currentPosition
        val watched = pos >= dur * 0.92 || (dur > 600_000 && dur - pos < 120_000)
        if (watched) store.setProgress(m.id, 0, dur, true) else store.setProgress(m.id, pos, dur, null)
    }

    private fun onEnded() {
        val m = current ?: return
        store.setProgress(m.id, 0, player?.duration?.takeIf { it > 0 } ?: 0, true)
        val next = if (store.autoplayNext) store.nextEpisode(m.id) else null
        if (next != null) play(next.id, 0) else closePlayer()
        bump()
    }

    fun nextEpisode(): MediaFile? = current?.let { store.nextEpisode(it.id) }

    fun retry() {
        val m = current ?: return
        val pos = player?.currentPosition ?: 0L
        play(m.id, pos)
    }

    fun playNext() {
        val n = nextEpisode() ?: return
        saveProgress()
        play(n.id, 0)
    }

    fun togglePlay() {
        val p = player ?: return
        if (p.isPlaying) p.pause() else p.play()
    }

    fun seekBy(ms: Long) {
        val p = player ?: return
        val dur = p.duration
        val target = maxOf(0L, p.currentPosition + ms)
        // délka ještě nemusí být známá (C.TIME_UNSET) – pak neomezovat shora, jinak by skok vedl na začátek
        p.seekTo(if (dur != C.TIME_UNSET && dur > 0) minOf(target, dur) else target)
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
        player?.clearMediaItems()
        current = null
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
