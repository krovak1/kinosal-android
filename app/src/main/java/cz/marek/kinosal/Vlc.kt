package cz.marek.kinosal

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.VLCVideoLayout
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * Místní HTTP server (jen 127.0.0.1) – zpřístupní soubory ze Samby přehrávači VLC přes stejnou
 * vrstvu jako ExoPlayer (SmbDataSource: čtení dopředu, znovupřipojení po výpadku).
 * Použije se, když VLC nedokáže soubor otevřít přímo přes smb://, a pro externí titulky.
 * Adresa: http://127.0.0.1:<port>/<idZdroje>/<kódovaná cesta>
 */
@OptIn(UnstableApi::class)
object LocalStream {
    @Volatile private var server: ServerSocket? = null
    private lateinit var store: Store

    @Synchronized
    fun start(st: Store): Int {
        store = st
        server?.let { if (!it.isClosed) return it.localPort }
        val s = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        server = s
        Thread({
            while (!s.isClosed) {
                val c = try { s.accept() } catch (_: Exception) { break }
                Thread({ serve(c) }, "kinosal-http").apply { isDaemon = true }.start()
            }
        }, "kinosal-http-accept").apply { isDaemon = true }.start()
        return s.localPort
    }

    fun url(st: Store, sourceId: String, rel: String): String =
        "http://127.0.0.1:${start(st)}/$sourceId/" + PathCodec.encode(rel)

    // --- video z cloudu: http://127.0.0.1:<port>/cloud/<účet>/<cesta>?<velikost>
    fun cloudUrl(st: Store, a: CloudAcc, rel: String, size: Long): String =
        "http://127.0.0.1:${start(st)}/cloud/${a.id}/" + PathCodec.encode(rel) + (if (size > 0) "?$size" else "")

    private fun serveCloud(out: OutputStream, method: String, target: String, range: String?) {
        val path = target.substringBefore('?').trimStart('/').removePrefix("cloud/")
        val a = Clouds.get(path.substringBefore('/'))
        val rel = PathCodec.decode(path.substringAfter('/', ""))
        if (a == null || rel.isEmpty()) { head(out, "404 Not Found", 0, null); return }
        val size = target.substringAfter('?', "").toLongOrNull()
        if (size == null) {                                   // titulky: malé, přečtou se celé
            val b = Clouds.read(a, rel)
            head(out, "200 OK", b.size.toLong(), null)
            if (method != "HEAD") { out.write(b); out.flush() }
            return
        }
        val m = range?.let { Regex("bytes=(\\d*)-(\\d*)").find(it) }
        var from = m?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        var to = m?.groupValues?.get(2)?.toLongOrNull() ?: (size - 1)
        if (m != null && m.groupValues[1].isEmpty()) { from = maxOf(0L, size - to); to = size - 1 }
        to = minOf(to, size - 1)
        if (from >= size) { head(out, "416 Range Not Satisfiable", 0, "Content-Range: bytes */$size"); return }
        head(out, if (m != null) "206 Partial Content" else "200 OK", to - from + 1,
            if (m != null) "Content-Range: bytes $from-$to/$size" else null)
        if (method == "HEAD") return
        Away.Reader(a, rel, from, size).use { r ->
            val buf = ByteArray(128 * 1024)
            var left = to - from + 1
            while (left > 0) {
                val n = r.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (n < 0) break
                out.write(buf, 0, n)
                left -= n
            }
            out.flush()
        }
    }

    private fun serve(sock: Socket) {
        sock.use { c ->
            try {
                c.soTimeout = 120_000
                val inp = BufferedReader(InputStreamReader(c.getInputStream(), Charsets.ISO_8859_1))
                val first = inp.readLine() ?: return
                val parts = first.split(' ')
                if (parts.size < 2) return
                val method = parts[0]
                var range: String? = null
                while (true) {
                    val l = inp.readLine() ?: break
                    if (l.isEmpty()) break
                    if (l.startsWith("Range:", true)) range = l.substringAfter(':').trim()
                }
                val out = c.getOutputStream()
                if (parts[1].startsWith("/cloud/")) { serveCloud(out, method, parts[1], range); return }
                val path = parts[1].substringBefore('?').trimStart('/')
                val sid = path.substringBefore('/')
                val rel = PathCodec.decode(path.substringAfter('/', ""))
                if (store.source(sid) == null || rel.isEmpty()) {
                    head(out, "404 Not Found", 0, null); return
                }
                var start = 0L
                var last = -1L
                val m = range?.let { Regex("bytes=(\\d*)-(\\d*)").find(it) }
                if (m != null) {
                    start = m.groupValues[1].toLongOrNull() ?: 0L
                    last = m.groupValues[2].toLongOrNull() ?: -1L
                }
                val ds = SmbDataSource(store)
                try {
                    val len = ds.open(DataSpec.Builder()
                        .setUri(SmbPool.uri(sid, rel))
                        .setPosition(start)
                        .setLength(if (last >= start) last - start + 1 else C.LENGTH_UNSET.toLong())
                        .build())
                    val known = len != C.LENGTH_UNSET.toLong()
                    val total = if (known && last < 0) start + len
                    else store.mediaByPath(sid, rel)?.size?.takeIf { it > 0 } ?: -1L
                    if (range != null) {
                        val end = if (known) start + len - 1 else maxOf(start, total - 1)
                        head(out, "206 Partial Content", if (known) len else -1,
                            "Content-Range: bytes $start-$end/${if (total > 0) total else "*"}")
                    } else {
                        head(out, "200 OK", if (known) len else -1, null)
                    }
                    if (method == "HEAD") return
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val n = ds.read(buf, 0, buf.size)
                        if (n == C.RESULT_END_OF_INPUT || n < 0) break
                        out.write(buf, 0, n)
                    }
                    out.flush()
                } finally {
                    try { ds.close() } catch (_: Exception) {}
                }
            } catch (_: Exception) {
                // klient (VLC) spojení zavřel – při posunu v čase běžné
            }
        }
    }

    private fun head(out: OutputStream, status: String, len: Long, extra: String?) {
        val sb = StringBuilder("HTTP/1.1 $status\r\n")
        sb.append("Content-Type: application/octet-stream\r\n")
        sb.append("Accept-Ranges: bytes\r\n")
        if (len >= 0) sb.append("Content-Length: $len\r\n")
        if (extra != null) sb.append(extra).append("\r\n")
        sb.append("Connection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        out.flush()
    }
}

/**
 * Druhý přehrávač: jádro VLC (LibVLC). Soubor otevře přímo přes smb:// (vlastní klient libsmb2);
 * když to nejde, přes místní server [LocalStream]. Zvládne téměř všechny formáty (DTS, TrueHD, AVI…)
 * a stylované titulky ASS/SSA.
 */
class VlcEngine(ctx: Context, private val store: Store, private val cb: Callbacks) {
    interface Callbacks {
        fun onPlaying(playing: Boolean)
        fun onBuffering(buffering: Boolean)
        fun onEnded()
        /** Chyba přímého otevření přes smb:// – volající zkusí [LocalStream] (pozice v ms). */
        fun onDirectFailed(posMs: Long)
        /** Přehrávání skončilo dřív než video (výpadek spojení se tváří jako konec souboru). */
        fun onPrematureEnd(posMs: Long)
        fun onError(msg: String)
        fun onAspect(aspect: Float)
        fun onTracks()
    }

    private val lib = LibVLC(ctx, arrayListOf(
        "--network-caching=3000",
        "--file-caching=3000",
        "--audio-time-stretch",
        "--subsdec-encoding=Windows-1250",       // české titulky .srt bývají ve Windows-1250 (UTF-8 se pozná samo)
        "--audio-language=cs,cze,ces,sk,slo,en,eng",
        "--sub-language=cs,cze,ces,sk,slo",
    ))
    val mp = MediaPlayer(lib)

    /** true = soubor otevřen přímo přes smb://, false = přes místní server. */
    var direct = false
        private set
    var started = false            // už jednou hrálo (chyba potom = výpadek, ne nepodporované otevření)
        private set
    private var lastTime = 0L
    private var knownLength = 0L
    private var layout: VLCVideoLayout? = null
    private var autoSubsDone = false
    private var pendingPlay = false     // přehrát až po připojení plochy pro obraz (jinak by VLC hrál bez obrazu)

    init {
        mp.setEventListener { ev ->
            when (ev.type) {
                MediaPlayer.Event.Playing -> {
                    if (pendingSeek >= 0) { val ps = pendingSeek; pendingSeek = -1; try { mp.setTime(ps) } catch (_: Throwable) {} }
                    if (!started) log("hraje (přímo=$direct)"); started = true; cb.onPlaying(true); cb.onBuffering(false) }
                MediaPlayer.Event.Paused, MediaPlayer.Event.Stopped -> cb.onPlaying(false)
                MediaPlayer.Event.Buffering -> cb.onBuffering(ev.buffering < 100f)
                MediaPlayer.Event.EndReached -> {
                    cb.onPlaying(false); cb.onBuffering(false)
                    val len = length.takeIf { it > 0 } ?: knownLength
                    log("konec: čas=$lastTime délka=$len přímo=$direct")
                    // skutečný konec jen blízko konce videa; jinak spadlo spojení (VLC to hlásí jako konec souboru)
                    if (len > 0 && lastTime >= len - 15_000) cb.onEnded()
                    else if (direct) cb.onDirectFailed(lastTime)
                    else cb.onPrematureEnd(lastTime)
                }
                MediaPlayer.Event.LengthChanged -> if (ev.lengthChanged > 0) knownLength = ev.lengthChanged
                MediaPlayer.Event.EncounteredError -> {
                    log("chyba: čas=$lastTime přímo=$direct")
                    cb.onPlaying(false); cb.onBuffering(false)
                    if (direct) cb.onDirectFailed(lastTime)
                    else cb.onError("VLC: soubor nelze přehrát (chyba otevření nebo čtení)")
                }
                MediaPlayer.Event.TimeChanged -> lastTime = ev.timeChanged
                MediaPlayer.Event.Vout -> updateAspect()
                MediaPlayer.Event.ESAdded, MediaPlayer.Event.ESSelected -> {
                    updateAspect()
                    if (!autoSubsDone && (mp.audioTracksCount > 0)) {
                        autoSubsDone = true
                        autoDisableSubsForCzechAudio()
                    }
                    cb.onTracks()
                }
                else -> {}
            }
        }
    }

    private fun log(m: String) = android.util.Log.i("KinosalVLC", m)

    private fun updateAspect() {
        try {
            val t = mp.currentVideoTrack ?: return
            if (t.width <= 0 || t.height <= 0) return
            val sar = if (t.sarNum > 0 && t.sarDen > 0) t.sarNum.toFloat() / t.sarDen else 1f
            cb.onAspect(t.width * sar / t.height)
        } catch (_: Throwable) {}
    }

    /** Při českém/slovenském zvuku titulky nezapínat (stejně jako u ExoPlayeru). */
    private fun autoDisableSubsForCzechAudio() {
        try {
            val cur = mp.audioTrack
            val name = mp.audioTracks?.firstOrNull { it.id == cur }?.name.orEmpty().lowercase()
            if (listOf("czech", "češ", "cesk", "česk", "slovak", "sloven", "[cs]", "[cze]", "[ces]", "[sk]").any { it in name }) {
                mp.setSpuTrack(-1)
            }
        } catch (_: Throwable) {}
    }

    // ------------------------------------------------------------------ obraz
    // VLC 3 neumí přesunout běžící obraz na jinou plochu (okno → celá obrazovka → PiP, změna velikosti):
    // zůstane černo. Spolehlivý postup jako v aplikaci VLC: před odpojením plochy vypnout video stopu
    // a po vytvoření nové plochy ji znovu zapnout – VLC tím otevře výstup obrazu na nové ploše.
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var videoOff = false

    private fun hasMedia() = try { mp.media != null } catch (_: Throwable) { false }

    private fun videoOffNow() {
        if (!hasMedia() || videoOff) return
        videoOff = true
        try { mp.setVideoTrackEnabled(false) } catch (_: Throwable) {}
    }

    private fun videoOnNow() {
        if (!videoOff) return
        val v = layout ?: return
        if (!v.isAttachedToWindow) return
        videoOff = false
        try { mp.setVideoTrackEnabled(true) } catch (_: Throwable) {}
        applyScale()
        // pozastavené video: překreslit snímek drobným posunem na stejné místo
        if (!isPlaying) try { mp.setTime(time) } catch (_: Throwable) {}
        log("obraz znovu připojen")
    }

    private val voutCb = object : org.videolan.libvlc.interfaces.IVLCVout.Callback {
        override fun onSurfacesCreated(vout: org.videolan.libvlc.interfaces.IVLCVout?) {
            main.post { videoOnNow() }
        }
        override fun onSurfacesDestroyed(vout: org.videolan.libvlc.interfaces.IVLCVout?) {
            // plocha zmizela bez odpojení (přechod do PiP, aplikace na pozadí) → po návratu zapnout znovu
            main.post { videoOffNow() }
        }
    }

    init {
        try { mp.vlcVout.addCallback(voutCb) } catch (_: Throwable) {}
    }

    fun attach(v: VLCVideoLayout) {
        if (layout === v) return
        log("attach (čeká přehrání=$pendingPlay)")
        val old = layout
        if (old != null) {
            videoOffNow()
            old.removeOnLayoutChangeListener(relayout)
            try { mp.detachViews() } catch (_: Throwable) {}
        }
        layout = v
        // TextureView: na rozdíl od SurfaceView se v Compose správně kreslí při přechodech a změnách velikosti
        try { mp.attachViews(v, null, true, true) } catch (_: Throwable) {}
        applyScale()
        v.addOnLayoutChangeListener(relayout)
        // pojistka, kdyby VLC neohlásil vytvoření plochy
        main.postDelayed({ videoOnNow() }, 600)
        if (pendingPlay) {
            pendingPlay = false
            mp.play()
        }
    }

    // změna velikosti okna (okno nahoře mění tvar podle videa) → přepočítat velikost obrazu
    private val relayout = android.view.View.OnLayoutChangeListener { v, l, t, r, b, ol, ot, orr, ob ->
        if (r - l != orr - ol || b - t != ob - ot) v.post {
            try { mp.updateVideoSurfaces() } catch (_: Throwable) {}
            applyScale()
        }
    }

    /** true = vyplnit celou plochu (ořízne okraje), false = celé video (případně s pruhy). */
    var fill = false
        set(v) { field = v; applyScale() }

    private fun applyScale() {
        try {
            mp.setVideoScale(if (fill) MediaPlayer.ScaleType.SURFACE_FIT_SCREEN else MediaPlayer.ScaleType.SURFACE_BEST_FIT)
        } catch (_: Throwable) {}
    }

    fun detach(v: VLCVideoLayout) {
        if (layout !== v) return
        log("detach")
        videoOffNow()
        v.removeOnLayoutChangeListener(relayout)
        try { mp.detachViews() } catch (_: Throwable) {}
        layout = null
    }

    private fun seg(s: String) = Uri.encode(s)

    /** smb://[host]/[sdílení]/[cesta] (každý segment zakódovaný). */
    private fun smbUrl(s: SmbSource, rel: String): String {
        val path = listOf(s.path.replace('\\', '/').trim('/'), rel.trim('/'))
            .filter { it.isNotEmpty() }.joinToString("/")
        return "smb://" + s.host.trim().trim('/', '\\') + "/" + seg(s.share.trim().trim('/', '\\')) + "/" +
            path.split('/').joinToString("/") { seg(it) }
    }

    /**
     * Přehrát soubor. [viaProxy] = rovnou přes místní server (např. když přímé smb:// selhalo).
     * [subs] = relativní cesty externích titulků.
     */
    fun play(s: SmbSource, rel: String, startMs: Long, subs: List<String>, viaProxy: Boolean,
             cloud: Pair<CloudAcc, AwayStatus>? = null) {
        direct = !viaProxy && cloud == null
        started = false
        knownLength = 0L
        videoOff = false
        log("přehrát ${if (cloud != null) "z cloudu (${cloud.first.name})" else if (direct) "přímo smb://" else "přes Kinosál"}: $rel od ${startMs / 1000} s")
        autoSubsDone = false
        lastTime = startMs
        cb.onBuffering(true)
        val local = if (cloud != null) null else Downloads.file(store, s.id, rel)
        if (local != null) direct = false
        val url = if (cloud != null) LocalStream.cloudUrl(store, cloud.first, cloud.second.file, cloud.second.size) else if (local != null) Uri.fromFile(local).toString() else if (direct) smbUrl(s, rel) else LocalStream.url(store, s.id, rel)
        val media = Media(lib, Uri.parse(url))
        media.addOption(":network-caching=${(if (cloud != null) maxOf(10, store.bufferSec) else store.bufferSec).coerceIn(1, 30) * 1000}")
        // Hardwarové dekódování BEZ přímého vykreslování (jako volba „Akcelerace dekódování“ v aplikaci VLC):
        // přímé vykreslování váže dekodér na jednu plochu → po posunu, celé obrazovce nebo PiP jen černo
        if (store.hwDecode) {
            media.setHWDecoderEnabled(true, false)
            media.addOption(":no-mediacodec-dr")
            media.addOption(":no-omxil-dr")
        } else {
            media.setHWDecoderEnabled(false, false)
        }
        if (local == null && direct && s.user.isNotBlank()) {
            media.addOption(":smb-user=${s.user.trim()}")
            media.addOption(":smb-pwd=${s.password}")
            if (s.domain.isNotBlank()) media.addOption(":smb-domain=${s.domain.trim()}")
        }
        if (startMs > 0) media.addOption(":start-time=${startMs / 1000.0}")
        for (sub in subs) {
            try {
                media.addSlave(IMedia.Slave(IMedia.Slave.Type.Subtitle, 4, 
                    if (cloud != null) LocalStream.cloudUrl(store, cloud.first, sub, 0) else LocalStream.url(store, s.id, sub)))
            } catch (_: Throwable) {}
        }
        mp.setMedia(media)
        media.release()
        try { mp.setRate(rate) } catch (_: Throwable) {}
        try { mp.setSpuDelay(spuDelayMs * 1000); mp.setAudioDelay(audioDelayMs * 1000) } catch (_: Throwable) {}
        if (layout != null) mp.play() else pendingPlay = true
        log("play → ${if (layout != null) "hned" else "až po připojení plochy"}")
    }

    val time: Long get() = try { if (mp.time > 0) mp.time else lastTime } catch (_: Throwable) { lastTime }
    val length: Long get() = try { maxOf(0L, mp.length) } catch (_: Throwable) { 0L }
    val isPlaying: Boolean get() = try { mp.isPlaying } catch (_: Throwable) { false }

    fun seekTo(ms: Long) {
        try {
            mp.setTime(maxOf(0L, ms))
            lastTime = maxOf(0L, ms)
        } catch (_: Throwable) {}
    }

    fun pause() = try { mp.pause() } catch (_: Throwable) {}
    fun resume() = try { mp.play() } catch (_: Throwable) {}
    fun stop() { pendingPlay = false; try { mp.stop() } catch (_: Throwable) {} }

    // ---------------------------------------------------------------- rychlost, posun titulků/zvuku
    var rate = 1f
        private set
    var spuDelayMs = 0L
        private set
    var audioDelayMs = 0L
        private set
    fun setSpeed(r: Float) { rate = r; try { mp.setRate(r) } catch (_: Throwable) {} }
    fun setSpuDelay(ms: Long) { spuDelayMs = ms; try { mp.setSpuDelay(ms * 1000) } catch (_: Throwable) {} }
    fun setAudioDelay(ms: Long) { audioDelayMs = ms; try { mp.setAudioDelay(ms * 1000) } catch (_: Throwable) {} }

    // ---------------------------------------------------------------- Chromecast (vyhledání zařízení v síti)
    private var discoverers = listOf<org.videolan.libvlc.RendererDiscoverer>()
    val renderers = mutableListOf<org.videolan.libvlc.RendererItem>()
    var castingTo: String? = null
        private set
    var onRenderersChanged: (() -> Unit)? = null
    private var pendingSeek = -1L

    fun startRendererDiscovery() {
        if (discoverers.isNotEmpty()) return
        discoverers = try {
            org.videolan.libvlc.RendererDiscoverer.list(lib).mapNotNull { d ->
                try {
                    org.videolan.libvlc.RendererDiscoverer(lib, d.name).apply {
                        setEventListener { ev ->
                            val item = ev.item ?: return@setEventListener
                            when (ev.type) {
                                org.videolan.libvlc.RendererDiscoverer.Event.ItemAdded ->
                                    if (renderers.none { it.name == item.name }) renderers += item
                                org.videolan.libvlc.RendererDiscoverer.Event.ItemDeleted ->
                                    renderers.removeAll { it.name == item.name }
                            }
                            onRenderersChanged?.invoke()
                        }
                        start()
                    }
                } catch (_: Throwable) { null }
            }
        } catch (_: Throwable) { emptyList() }
    }

    fun stopRendererDiscovery() {
        discoverers.forEach { try { it.stop(); it.release() } catch (_: Throwable) {} }
        discoverers = emptyList()
    }

    /** Přepnout výstup na zařízení (null = zpět do telefonu); přehrávání pokračuje od stejného místa. */
    fun castTo(item: org.videolan.libvlc.RendererItem?) {
        val t = time
        try { mp.setRenderer(item) } catch (_: Throwable) {}
        castingTo = item?.displayName
        if (mp.media != null) {
            pendingSeek = t
            try { mp.stop(); mp.play() } catch (_: Throwable) {}
        }
    }

    data class Track(val id: Int, val name: String)

    fun audioTracks(): List<Track> = try {
        mp.audioTracks.orEmpty().filter { it.id >= 0 }.map { Track(it.id, it.name ?: "Stopa ${it.id}") }
    } catch (_: Throwable) { emptyList() }

    fun spuTracks(): List<Track> = try {
        mp.spuTracks.orEmpty().filter { it.id >= 0 }.map { Track(it.id, it.name ?: "Titulky ${it.id}") }
    } catch (_: Throwable) { emptyList() }

    val audioTrack: Int get() = try { mp.audioTrack } catch (_: Throwable) { -1 }
    val spuTrack: Int get() = try { mp.spuTrack } catch (_: Throwable) { -1 }
    fun setAudio(id: Int) { try { mp.setAudioTrack(id) } catch (_: Throwable) {} }
    fun setSpu(id: Int) { try { mp.setSpuTrack(id) } catch (_: Throwable) {} }

    val videoInfo: String? get() = try {
        mp.currentVideoTrack?.let { "${it.codec ?: ""} ${it.width}×${it.height}".trim() }
    } catch (_: Throwable) { null }

    fun release() {
        stopRendererDiscovery()
        try { mp.setEventListener(null) } catch (_: Throwable) {}
        try { mp.stop() } catch (_: Throwable) {}
        try { mp.detachViews() } catch (_: Throwable) {}
        try { mp.release() } catch (_: Throwable) {}
        try { lib.release() } catch (_: Throwable) {}
    }
}
