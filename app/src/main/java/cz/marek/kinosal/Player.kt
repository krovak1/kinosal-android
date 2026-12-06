package cz.marek.kinosal

import android.app.Activity
import android.content.pm.ActivityInfo
import androidx.annotation.OptIn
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
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * Přehrávač. [full] = celá obrazovka (nebo PiP); jinak je to pás nahoře přes celou šířku (16:9)
 * a pod ním aplikace pokračuje s informacemi – stejně jako v TV Watch.
 */
@OptIn(UnstableApi::class)
@Composable
fun PlayerHost(vm: AppVM, full: Boolean, modifier: Modifier = Modifier) {
    val p = vm.player
    val ctx = LocalContext.current
    var overlay by remember { mutableStateOf(true) }
    var touched by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var showTracks by remember { mutableStateOf(false) }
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
                pos = p.currentPosition
                dur = maxOf(0L, p.duration.takeIf { it != C.TIME_UNSET } ?: 0L)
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
                PlayerView(c).apply {
                    (c as? MainActivity)?.playerView = this      // pro sourceRectHint u PiP
                    useController = false
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    keepScreenOn = true
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                }
            },
            update = { if (it.player !== p) it.player = p },
            onRelease = { v ->
                v.player = null
                (v.context as? MainActivity)?.let { a -> if (a.playerView === v) a.playerView = null }
            },
            modifier = Modifier.fillMaxSize(),
        )
        // dotyk: klepnutí = ukázat/skrýt ovládání, dvojklepnutí vlevo/vpravo = −10/+30 s
        Box(Modifier.fillMaxSize().clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
            overlay = !overlay
            touched = System.currentTimeMillis()
        })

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
                val vf = p?.videoFormat
                val af = p?.audioFormat
                val info = buildList {
                    add("Načítám… %.1f MB · %.1f MB/s".format(mb, rate))
                    if (vf != null) add("Video: ${vf.sampleMimeType?.substringAfter('/')} ${vf.width}×${vf.height}" +
                        (if (vf.bitrate > 0) " · ${vf.bitrate / 1_000_000} Mb/s" else ""))
                    if (af != null) add("Zvuk: ${af.sampleMimeType?.substringAfter('/')} ${af.channelCount} kan.")
                    SmbStats.lastError?.let { add("Samba: $it") }
                    if (vf == null && tick > 10) add("Formát videa zatím neznámý – soubor se otevírá")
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
                            drag?.let { f -> if (dur > 0) p?.seekTo((f * dur).toLong()) }
                            drag = null
                        },
                        colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = AccentDark,
                            inactiveTrackColor = Color(0x55FFFFFF)),
                        modifier = Modifier.weight(1f).padding(horizontal = 6.dp).height(if (small) 28.dp else 40.dp),
                    )
                    Text(fmtTime(dur), color = Color.White, fontSize = 11.sp)
                    if (hasNext) CtlBtn(Icons.Default.SkipNext, "Další díl") { vm.playNext() }
                    CtlBtn(Icons.Default.Subtitles, "Zvuk a titulky") { showTracks = true }
                    CtlBtn(Icons.Default.PictureInPictureAlt, "Obraz v obraze") { (ctx as? MainActivity)?.enterPip() }
                    if (full) CtlBtn(Icons.Default.FullscreenExit, "Zmenšit") { vm.minimize() }
                    else CtlBtn(Icons.Default.Fullscreen, "Celá obrazovka") { vm.expand() }
                }
            }
        }
    }
    if (showTracks) TracksDialog(vm, onDismiss = { showTracks = false })
}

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
private fun trackLabel(f: Format, idx: Int): String {
    val parts = ArrayList<String>()
    val lang = f.language
    if (!lang.isNullOrBlank() && lang != "und") {
        val name = Locale(lang).getDisplayLanguage(Locale("cs", "CZ"))
        parts += if (name.isNotBlank() && name != lang) name.replaceFirstChar { it.uppercase() } else lang.uppercase()
    }
    if (!f.label.isNullOrBlank()) parts += f.label!!
    if (f.channelCount > 0) parts += when (f.channelCount) { 1 -> "mono"; 2 -> "stereo"; 6 -> "5.1"; 8 -> "7.1"; else -> "${f.channelCount}ch" }
    f.sampleMimeType?.substringAfter('/')?.let { if (it.isNotBlank()) parts += it.uppercase() }
    return parts.joinToString(" · ").ifEmpty { "Stopa ${idx + 1}" }
}

@OptIn(UnstableApi::class)
@Composable
fun TracksDialog(vm: AppVM, onDismiss: () -> Unit) {
    val p = vm.player ?: return
    @Suppress("UNUSED_VARIABLE") val tv = vm.tracksVersion
    val groups = p.currentTracks.groups
    val textOff = C.TRACK_TYPE_TEXT in p.trackSelectionParameters.disabledTrackTypes
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Zvuk a titulky") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Sect("Zvuk")
                var n = 0
                groups.filter { it.type == C.TRACK_TYPE_AUDIO }.forEach { g ->
                    for (i in 0 until g.length) {
                        if (!g.isTrackSupported(i)) continue
                        val sel = g.isTrackSelected(i)
                        val label = trackLabel(g.getTrackFormat(i), n++)
                        TextButton(onClick = {
                            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                                .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i)).build()
                            onDismiss()
                        }, modifier = Modifier.fillMaxWidth()) { Text((if (sel) "● " else "○ ") + label, modifier = Modifier.fillMaxWidth()) }
                    }
                }
                if (n == 0) Text("Žádná podporovaná zvuková stopa", color = Dim)
                Sect("Titulky")
                TextButton(onClick = {
                    p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
                    onDismiss()
                }, modifier = Modifier.fillMaxWidth()) { Text((if (textOff) "● " else "○ ") + "Vypnuto", modifier = Modifier.fillMaxWidth()) }
                var t = 0
                groups.filter { it.type == C.TRACK_TYPE_TEXT }.forEach { g ->
                    for (i in 0 until g.length) {
                        if (!g.isTrackSupported(i)) continue
                        val sel = !textOff && g.isTrackSelected(i)
                        val label = trackLabel(g.getTrackFormat(i), t++)
                        TextButton(onClick = {
                            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i)).build()
                            onDismiss()
                        }, modifier = Modifier.fillMaxWidth()) { Text((if (sel) "● " else "○ ") + label, modifier = Modifier.fillMaxWidth()) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Hotovo") } },
    )
}

@Composable
fun FullHeight() = Box(Modifier.fillMaxHeight())
