package cz.marek.kinosal

import android.app.Activity
import android.content.pm.ActivityInfo
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.delay
import org.videolan.libvlc.util.VLCVideoLayout

/**
 * Přehrávač. [full] = celá obrazovka (nebo PiP); jinak je to pás nahoře přes celou šířku (16:9)
 * a pod ním aplikace pokračuje s informacemi – stejně jako v TV Watch.
 */
@Composable
fun PlayerHost(vm: AppVM, full: Boolean, modifier: Modifier = Modifier) {
    val p = vm.player
    val ctx = LocalContext.current
    var overlay by remember { mutableStateOf(true) }
    var touched by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var showTracks by remember { mutableStateOf(false) }
    var showOptions by remember { mutableStateOf(false) }
    var pos by remember { mutableLongStateOf(0L) }
    var dur by remember { mutableLongStateOf(0L) }
    var drag by remember { mutableStateOf<Float?>(null) }
    val focus = remember { FocusRequester() }
    // „další díl“ jen při změně souboru/knihovny, ne při každém překreslení
    val hasNext = remember(vm.current?.id, vm.version) { vm.nextEpisode() != null }
    val showControls = overlay && !vm.inPip

    if (full && !vm.inPip) ApplyFullscreen()

    LaunchedEffect(p) {
        while (true) {
            if (p != null) {
                pos = p.time
                dur = p.length
            }
            delay(500)
        }
    }
    // auto-skrytí ovládání po 4 s (jako TV Watch)
    LaunchedEffect(touched, vm.playing) {
        if (vm.playing) {
            delay(4000)
            overlay = false
        }
    }
    // ovládání zmizelo → D-pad zpět na video (jinak by zůstal na skrytém tlačítku a dálkový ovladač „nereagoval“)
    LaunchedEffect(overlay) {
        if (!overlay && (full || isTv(ctx))) try { focus.requestFocus() } catch (_: Exception) {}
    }
    LaunchedEffect(full) {
        overlay = true
        touched = System.currentTimeMillis()
        if (full && !vm.inPip) try { focus.requestFocus() } catch (_: Exception) {}
    }

    Box(
        modifier.background(Color.Black)
            .focusRequester(focus)
            .focusable()
            .onKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                touched = System.currentTimeMillis()
                if (overlay) return@onKeyEvent false        // s ovládáním nechat D-pad pohybovat mezi tlačítky
                when (e.key) {
                    Key.DirectionLeft -> { vm.seekBy(-10_000); true }
                    Key.DirectionRight -> { vm.seekBy(30_000); true }
                    Key.DirectionCenter, Key.Enter, Key.MediaPlayPause, Key.Spacebar -> { vm.togglePlay(); overlay = true; true }
                    Key.DirectionUp, Key.DirectionDown, Key.Menu -> { overlay = true; true }
                    Key.MediaNext -> { vm.playNext(); true }
                    else -> false
                }
            },
    ) {
        AndroidView(
            factory = { c ->
                VLCVideoLayout(c).apply {
                    (c as? MainActivity)?.playerView = this      // pro sourceRectHint u PiP
                    keepScreenOn = true
                    setBackgroundColor(android.graphics.Color.BLACK)
                }
            },
            update = { v -> p?.attach(v) },
            onRelease = { v ->
                p?.detach(v)
                (v.context as? MainActivity)?.let { a -> if (a.playerView === v) a.playerView = null }
            },
            modifier = Modifier.fillMaxSize(),
        )
        // dotyk: klepnutí = ovládání, dvojklepnutí vlevo/vpravo = −10/+10 s, uprostřed = pauza;
        // na celé obrazovce tažení nahoru/dolů: vlevo jas, vpravo hlasitost
        var hint by remember { mutableStateOf<String?>(null) }
        var hintAt by remember { mutableLongStateOf(0L) }
        LaunchedEffect(hintAt) { if (hint != null) { delay(900); hint = null } }
        val activity = ctx as? android.app.Activity
        val audio = remember { ctx.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager }
        Box(Modifier.fillMaxSize()
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { overlay = !overlay; touched = System.currentTimeMillis() },
                    onDoubleTap = { o ->
                        val w = size.width
                        when {
                            o.x < w / 3f -> { vm.seekBy(-10_000); hint = "−10 s" }
                            o.x > w * 2f / 3f -> { vm.seekBy(10_000); hint = "+10 s" }
                            else -> { vm.togglePlay(); hint = if (vm.playing) "Pauza" else "Přehrát" }
                        }
                        hintAt = System.currentTimeMillis()
                    },
                )
            }
            .pointerInput(full) {
                if (!full) return@pointerInput
                var left = true
                var acc = 0f
                detectVerticalDragGestures(
                    onDragStart = { o -> left = o.x < size.width / 2f; acc = 0f },
                    onVerticalDrag = { _, dy ->
                        acc -= dy / size.height
                        if (left && activity != null) {
                            val lp = activity.window.attributes
                            val cur = if (lp.screenBrightness < 0) 0.5f else lp.screenBrightness
                            val v = (cur - dy / size.height).coerceIn(0.02f, 1f)
                            lp.screenBrightness = v
                            activity.window.attributes = lp
                            hint = "Jas ${(v * 100).toInt()} %"
                        } else if (!left) {
                            val max = audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
                            if (kotlin.math.abs(acc) * max * 1.5f >= 1f) {
                                val step = if (acc > 0) 1 else -1
                                acc = 0f
                                val v = (audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) + step).coerceIn(0, max)
                                audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, v, 0)
                                hint = "Hlasitost $v / $max"
                            }
                        }
                        hintAt = System.currentTimeMillis()
                    },
                )
            })
        hint?.let {
            Text(it, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.Center).clip(RoundedCornerShape(10.dp))
                    .background(Color(0xAA000000)).padding(horizontal = 16.dp, vertical = 10.dp))
        }

        // odpočet dalšího dílu
        val nu = vm.nextUp
        if (nu != null && !vm.inPip) {
            Column(Modifier.align(Alignment.BottomEnd).padding(12.dp).clip(RoundedCornerShape(10.dp))
                .background(Color(0xE6000000)).padding(12.dp)) {
                Text("Další díl za ${vm.countdown} s", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text(vm.lib.mediaTitle(nu).second.ifBlank { vm.lib.mediaTitle(nu).first }, color = Color(0xFFBBBBBB),
                    fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row {
                    TextButton(onClick = { vm.playNextNow() }) { Text("Přehrát hned", color = Accent) }
                    TextButton(onClick = { vm.cancelNext() }) { Text("Zrušit", color = Color.White) }
                }
            }
        }

        if (vm.buffering) {
            CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)
            // diagnostika: po 3 s načítání ukázat, kolik se stahuje a jakou rychlostí (a co je to za video)
            var since by remember { mutableLongStateOf(System.currentTimeMillis()) }
            LaunchedEffect(Unit) { since = System.currentTimeMillis() }
            var tick by remember { mutableLongStateOf(0L) }
            LaunchedEffect(Unit) { while (true) { delay(1000); tick++ } }
            if (tick >= 3 && !vm.inPip) {
                val mb = SmbStats.bytes / 1_048_576.0
                val rate = SmbStats.rate / 1_048_576.0
                val direct = p?.direct == true
                val vinfo = p?.videoInfo
                val info = buildList {
                    add(if (direct) "Načítám (VLC, přímo smb://)…" else "Načítám (VLC přes Kinosál)… %.1f MB · %.1f MB/s".format(mb, rate))
                    if (!vinfo.isNullOrBlank()) add("Video: $vinfo")
                    SmbStats.lastError?.let { add("Samba: $it") }
                    if (vinfo.isNullOrBlank() && tick > 10) add("Formát videa zatím neznámý – soubor se otevírá")
                }
                Text(info.joinToString("\n"), color = Color.White, fontSize = 11.sp, lineHeight = 14.sp,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 56.dp)
                        .clip(RoundedCornerShape(6.dp)).background(Color(0xAA000000)).padding(horizontal = 10.dp, vertical = 6.dp))
            }
        }
        val err = vm.playError
        if (err != null && !vm.inPip) {
            Column(Modifier.align(Alignment.Center).padding(12.dp).clip(RoundedCornerShape(8.dp))
                .background(Color(0xE6000000)).padding(12.dp).verticalScroll(rememberScrollState())) {
                Text("Chyba přehrávání", color = Bad, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text(err, color = Color.White, fontSize = 11.sp, lineHeight = 14.sp)
                Row {
                    TextButton(onClick = { vm.retry() }) { Text("Zkusit znovu", color = Color.White) }
                    TextButton(onClick = {
                        try {
                            val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            val m = vm.current
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("Kinosál – chyba přehrávání",
                                "Kinosál ${BuildConfig.VERSION_NAME}\nSoubor: ${m?.relPath}\n$err"))
                            vm.message = "Chyba zkopírována do schránky"
                        } catch (_: Exception) {}
                    }) { Text("Kopírovat", color = Color.White) }
                }
            }
        }

        if (showControls) {
            val (title, sub) = vm.current?.let { vm.lib.mediaTitle(it) } ?: ("" to "")
            val small = !full
            // horní lišta
            Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Color(0x99000000))
                .padding(horizontal = 4.dp, vertical = if (small) 0.dp else 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (full) IconButton(onClick = { vm.minimize() }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zpět", tint = Color.White)
                }
                Column(Modifier.weight(1f).padding(start = 8.dp)) {
                    Text(title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = if (small) 13.sp else 16.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (sub.isNotBlank()) Text(sub, color = Color(0xFFBBBBBB), fontSize = if (small) 11.sp else 12.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                // v horní liště, ať má posuvník dole dost místa i na úzkém telefonu
                IconButton(onClick = { showTracks = true }) { Icon(Icons.Default.Subtitles, "Zvuk a titulky", tint = Color.White) }
                IconButton(onClick = { showOptions = true }) { Icon(Icons.Default.Tune, "Možnosti přehrávání", tint = Color.White) }
                IconButton(onClick = { vm.closePlayer() }) { Icon(Icons.Default.Close, "Zavřít přehrávání", tint = Color.White) }
            }
            // prostřední tlačítka (−10 / přehrát / +30) – velké, jako v TV Watch
            Row(Modifier.align(Alignment.Center), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (small) 18.dp else 36.dp)) {
                BigBtn(Icons.Default.Replay10, "−10 s", small) { vm.seekBy(-10_000); touched = System.currentTimeMillis() }
                BigBtn(if (vm.playing) Icons.Default.Pause else Icons.Default.PlayArrow, "Přehrát / pauza", small, main = true) {
                    vm.togglePlay(); touched = System.currentTimeMillis()
                }
                BigBtn(Icons.Default.Forward30, "+30 s", small) { vm.seekBy(30_000); touched = System.currentTimeMillis() }
            }
            // spodní lišta: posuvník + další tlačítka
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color(0x99000000))
                .then(if (full) Modifier.navigationBarsPadding() else Modifier)
                .padding(horizontal = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val shown = drag?.let { (it * dur).toLong() } ?: pos
                    Text(fmtTime(shown), color = Color.White, fontSize = 11.sp)
                    Slider(
                        value = drag ?: if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f,
                        onValueChange = { drag = it; touched = System.currentTimeMillis() },
                        onValueChangeFinished = {
                            drag?.let { f -> if (dur > 0) vm.seekTo((f * dur).toLong()) }
                            drag = null
                        },
                        colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = AccentDark,
                            inactiveTrackColor = Color(0x55FFFFFF)),
                        modifier = Modifier.weight(1f).padding(horizontal = 6.dp).height(if (small) 28.dp else 40.dp),
                    )
                    Text(fmtTime(dur), color = Color.White, fontSize = 11.sp)
                    if (hasNext) CtlBtn(Icons.Default.SkipNext, "Další díl") { vm.playNext() }
                    CtlBtn(Icons.Default.PictureInPictureAlt, "Obraz v obraze") { (ctx as? MainActivity)?.enterPip() }
                    if (full) CtlBtn(Icons.Default.FullscreenExit, "Zmenšit") { vm.minimize() }
                    else CtlBtn(Icons.Default.Fullscreen, "Celá obrazovka") { vm.expand() }
                }
            }
        }
    }
    if (showTracks) TracksDialog(vm, onDismiss = { showTracks = false })
    if (showOptions) OptionsDialog(vm, onDismiss = { showOptions = false })
}

// ======================================================================= rychlost, časovač, posun titulků, Chromecast
@Composable
fun OptionsDialog(vm: AppVM, onDismiss: () -> Unit) {
    val p = vm.player ?: return
    var speed by remember { mutableStateOf(p.rate) }
    var spu by remember { mutableLongStateOf(p.spuDelayMs) }
    var aud by remember { mutableLongStateOf(p.audioDelayMs) }
    LaunchedEffect(Unit) { vm.startCastDiscovery() }
    @Suppress("UNUSED_VARIABLE") val rv = vm.renderersVersion
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Možnosti přehrávání") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Sect("Rychlost")
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f).forEach { r ->
                        FilterChip(selected = speed == r, onClick = { speed = r; p.setSpeed(r) },
                            label = { Text(if (r == 1f) "1×" else "${r}×".replace('.', ',')) })
                    }
                }
                Sect("Obraz")
                var fill by remember { mutableStateOf(p.fill) }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilterChip(selected = !fill, onClick = { fill = false; p.fill = false; vm.store.videoFill = false },
                        label = { Text("Celé video") })
                    FilterChip(selected = fill, onClick = { fill = true; p.fill = true; vm.store.videoFill = true },
                        label = { Text("Vyplnit plochu") })
                }
                var hw by remember { mutableStateOf(vm.store.hwDecode) }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilterChip(selected = hw, onClick = { hw = true; vm.store.hwDecode = true; vm.retry() },
                        label = { Text("Hardwarové dekódování") })
                    FilterChip(selected = !hw, onClick = { hw = false; vm.store.hwDecode = false; vm.retry() },
                        label = { Text("Softwarové") })
                }
                Text("Softwarové zkuste, když obraz zlobí (černo, kostičky); víc zatíží procesor.", fontSize = 11.sp, color = Dim)
                Sect("Časovač vypnutí")
                val sleepLabel = when {
                    vm.sleepAfterEpisode -> "po tomto dílu"
                    vm.sleepUntil > 0 -> "za ${((vm.sleepUntil - System.currentTimeMillis()) / 60_000 + 1)} min"
                    else -> "vypnuto"
                }
                Text("Nastaveno: $sleepLabel", fontSize = 12.sp, color = Dim)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(0 to "Vypnout", 15 to "15 min", 30 to "30 min", 60 to "1 h", -1 to "Po dílu").forEach { (m, n) ->
                        AssistChip(onClick = { vm.setSleep(m); onDismiss() }, label = { Text(n) })
                    }
                }
                Sect("Posun titulků: ${fmtDelay(spu)}")
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(-500L to "−0,5 s", -100L to "−0,1", 100L to "+0,1", 500L to "+0,5 s").forEach { (d, n) ->
                        AssistChip(onClick = { spu += d; p.setSpuDelay(spu) }, label = { Text(n) })
                    }
                    TextButton(onClick = { spu = 0; p.setSpuDelay(0) }) { Text("0") }
                }
                Sect("Posun zvuku: ${fmtDelay(aud)}")
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(-500L to "−0,5 s", -100L to "−0,1", 100L to "+0,1", 500L to "+0,5 s").forEach { (d, n) ->
                        AssistChip(onClick = { aud += d; p.setAudioDelay(aud) }, label = { Text(n) })
                    }
                    TextButton(onClick = { aud = 0; p.setAudioDelay(0) }) { Text("0") }
                }
                Sect("Přehrát v televizi (Chromecast)")
                if (p.castingTo != null) {
                    Text("Přehrává se na: ${p.castingTo}", fontSize = 13.sp)
                    TextButton(onClick = { p.castTo(null); vm.message = "Přehrávání zpět v telefonu"; onDismiss() }) { Text("Zpět do telefonu") }
                }
                val list = p.renderers.toList()
                if (list.isEmpty()) Text("Hledám zařízení v síti…", fontSize = 12.sp, color = Dim)
                list.forEach { r ->
                    TextButton(onClick = { p.castTo(r); vm.message = "Posílám do: ${r.displayName}"; onDismiss() },
                        modifier = Modifier.fillMaxWidth()) {
                        Text("📺 " + (r.displayName ?: r.name), modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Hotovo") } },
    )
}

private fun fmtDelay(ms: Long): String = if (ms == 0L) "0 s" else
    (if (ms > 0) "+" else "−") + "%.1f s".format(kotlin.math.abs(ms) / 1000.0).replace('.', ',')

@Composable
private fun BigBtn(icon: ImageVector, desc: String, small: Boolean, main: Boolean = false, onClick: () -> Unit) {
    val size = when {
        main && small -> 52.dp
        main -> 72.dp
        small -> 40.dp
        else -> 56.dp
    }
    Box(Modifier.size(size).clip(CircleShape).background(Color(0x66000000)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center) {
        Icon(icon, desc, tint = Color.White, modifier = Modifier.size(size * 0.6f))
    }
}

@Composable
fun CtlBtn(icon: ImageVector, desc: String, onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(icon, desc, tint = Color.White) }
}

/**
 * Celá obrazovka: na šířku, skryté systémové lišty (vrátí se tažením).
 * Po odchodu z celé obrazovky se TELEFON vrátí na výšku (jako YouTube) a automatické otáčení se znovu
 * zapne, až ho uživatel skutečně otočí na výšku; tablety a TV zůstanou, jak jsou.
 */
@Composable
fun ApplyFullscreen() {
    val act = LocalContext.current as? Activity ?: return
    DisposableEffect(Unit) {
        act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        val ctl = WindowCompat.getInsetsController(act.window, act.window.decorView)
        ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        ctl.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            ctl.show(WindowInsetsCompat.Type.systemBars())
            val phone = act.resources.configuration.smallestScreenWidthDp < 600
            if (!phone) {
                act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            } else {
                act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT
                // uvolnit, až bude telefon fyzicky na výšku (jinak by se hned zase otočil naležato)
                val listener = object : android.view.OrientationEventListener(act) {
                    override fun onOrientationChanged(deg: Int) {
                        if (deg == ORIENTATION_UNKNOWN) return
                        if (deg < 25 || deg > 335) {
                            act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                            disable()
                        }
                    }
                }
                if (listener.canDetectOrientation()) listener.enable()
                else act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
    }
}

// ======================================================================= zvuk a titulky (jako TracksDialog v TV Watch)
@Composable
fun TracksDialog(vm: AppVM, onDismiss: () -> Unit) {
    val p = vm.player ?: return
    @Suppress("UNUSED_VARIABLE") val tv = vm.tracksVersion
    val audio = remember(tv) { p.audioTracks() }
    val spu = remember(tv) { p.spuTracks() }
    val curA = p.audioTrack
    val curS = p.spuTrack
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Zvuk a titulky") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Sect("Zvuk")
                audio.forEach { t ->
                    TextButton(onClick = { p.setAudio(t.id); vm.bumpTracks(); onDismiss() }, modifier = Modifier.fillMaxWidth()) {
                        Text((if (t.id == curA) "● " else "○ ") + t.name, modifier = Modifier.fillMaxWidth())
                    }
                }
                if (audio.isEmpty()) Text("Žádná zvuková stopa", color = Dim)
                Sect("Titulky")
                TextButton(onClick = { p.setSpu(-1); vm.bumpTracks(); onDismiss() }, modifier = Modifier.fillMaxWidth()) {
                    Text((if (curS < 0) "● " else "○ ") + "Vypnuto", modifier = Modifier.fillMaxWidth())
                }
                spu.forEach { t ->
                    TextButton(onClick = { p.setSpu(t.id); vm.bumpTracks(); onDismiss() }, modifier = Modifier.fillMaxWidth()) {
                        Text((if (t.id == curS) "● " else "○ ") + t.name, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Hotovo") } },
    )
}

@Composable
fun FullHeight() = Box(Modifier.fillMaxHeight())
