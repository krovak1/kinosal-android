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
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.OpenInFull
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

/** Přehrávač jako vrstva nad aplikací: celá obrazovka, mini okno v rohu, nebo PiP. */
@OptIn(UnstableApi::class)
@Composable
fun PlayerHost(vm: AppVM) {
    val full = vm.playerMode == "full" || vm.inPip
    val mini = !full && vm.playerMode == "mini"
    val p = vm.player
    val ctx = LocalContext.current
    var overlay by remember { mutableStateOf(true) }
    var touched by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var showTracks by remember { mutableStateOf(false) }
    var pos by remember { mutableLongStateOf(0L) }
    var dur by remember { mutableLongStateOf(0L) }
    var drag by remember { mutableStateOf<Float?>(null) }
    val focus = remember { FocusRequester() }
    // „další díl“ jen při změně souboru/knihovny, ne při každém překreslení (pozice se mění 2× za s)
    val hasNext = remember(vm.current?.id, vm.version) { vm.nextEpisode() != null }

    if (vm.playerMode == "full" && !vm.inPip) ApplyFullscreen()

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
    LaunchedEffect(touched, vm.playing, full) {
        if (full && vm.playing) {
            delay(4000)
            overlay = false
        }
    }
    LaunchedEffect(full) {
        if (full && !vm.inPip) {
            overlay = true
            touched = System.currentTimeMillis()
            try { focus.requestFocus() } catch (_: Exception) {}
        }
    }

    Box(Modifier.fillMaxSize()) {
        val videoMod = if (full) {
            Modifier.fillMaxSize()
        } else {
            Modifier.align(Alignment.BottomEnd).safeDrawingPadding().padding(12.dp)
                .width(if (isWide()) 320.dp else 220.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp))
        }
        Box(
            videoMod.background(Color.Black)
                .focusRequester(focus)
                .focusable()
                .onKeyEvent { e ->
                    if (!full || e.type != KeyEventType.KeyDown) return@onKeyEvent false
                    touched = System.currentTimeMillis()
                    if (overlay) {
                        // s viditelným ovládáním nechat pohyb mezi tlačítky na systému
                        return@onKeyEvent false
                    }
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
                    v.player = null                                    // neuvolněný PlayerView by držel přehrávač
                    (v.context as? MainActivity)?.let { a -> if (a.playerView === v) a.playerView = null }
                },
                modifier = Modifier.fillMaxSize(),
            )
            // průhledná vrstva pro dotyk (klepnutí = ovládání / zvětšit)
            Box(Modifier.fillMaxSize().clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                if (mini) vm.expand() else {
                    overlay = !overlay
                    touched = System.currentTimeMillis()
                }
            })

            if (vm.buffering && !mini) {
                CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)
            }
            val err = vm.playError
            if (err != null && !mini) {
                Text("Chyba přehrávání: $err", color = Bad, modifier = Modifier.align(Alignment.Center).padding(24.dp)
                    .clip(RoundedCornerShape(8.dp)).background(Color(0xAA000000)).padding(12.dp))
            }

            if (mini) {
                MiniControls(vm, pos, dur, onPip = { (ctx as? MainActivity)?.enterPip() })
            } else if (full && !vm.inPip && overlay) {
                val (title, sub) = vm.current?.let { vm.lib.mediaTitle(it) } ?: ("" to "")
                // horní lišta
                Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Color(0x99000000)).padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { vm.minimize() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zmenšit", tint = Color.White) }
                    Column(Modifier.weight(1f).padding(start = 4.dp)) {
                        Text(title, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (sub.isNotBlank()) Text(sub, color = Color(0xFFBBBBBB), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    IconButton(onClick = { vm.closePlayer() }) { Icon(Icons.Default.Close, "Zavřít", tint = Color.White) }
                }
                // spodní ovládání
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color(0x99000000))
                    .navigationBarsPadding().padding(horizontal = 12.dp, vertical = 4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val shown = drag?.let { (it * dur).toLong() } ?: pos
                        Text(fmtTime(shown), color = Color.White, fontSize = 12.sp)
                        Slider(
                            value = drag ?: if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f,
                            onValueChange = { drag = it; touched = System.currentTimeMillis() },
                            onValueChangeFinished = {
                                drag?.let { f -> p?.seekTo((f * dur).toLong()) }
                                drag = null
                            },
                            colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = AccentDark,
                                inactiveTrackColor = Color(0x55FFFFFF)),
                            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                        )
                        Text(fmtTime(dur), color = Color.White, fontSize = 12.sp)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        CtlBtn(Icons.Default.Replay10, "−10 s") { vm.seekBy(-10_000); touched = System.currentTimeMillis() }
                        CtlBtn(if (vm.playing) Icons.Default.Pause else Icons.Default.PlayArrow, "Přehrát / pauza") {
                            vm.togglePlay(); touched = System.currentTimeMillis()
                        }
                        CtlBtn(Icons.Default.Forward30, "+30 s") { vm.seekBy(30_000); touched = System.currentTimeMillis() }
                        if (hasNext) CtlBtn(Icons.Default.SkipNext, "Další díl") { vm.playNext() }
                        CtlBtn(Icons.Default.Subtitles, "Zvuk a titulky") { showTracks = true }
                        CtlBtn(Icons.Default.PictureInPictureAlt, "Obraz v obraze") { (ctx as? MainActivity)?.enterPip() }
                        CtlBtn(Icons.Default.FullscreenExit, "Zmenšit") { vm.minimize() }
                    }
                }
            }
        }
    }
    if (showTracks) TracksDialog(vm, onDismiss = { showTracks = false })
}

@Composable
private fun MiniControls(vm: AppVM, pos: Long, dur: Long, onPip: () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().background(Color(0x66000000)).padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundBtn(Icons.Default.OpenInFull, "Zvětšit") { vm.expand() }
            Spacer(Modifier.width(4.dp))
            RoundBtn(if (vm.playing) Icons.Default.Pause else Icons.Default.PlayArrow, "Přehrát / pauza") { vm.togglePlay() }
            Spacer(Modifier.width(4.dp))
            RoundBtn(Icons.Default.PictureInPictureAlt, "Obraz v obraze") { onPip() }
            Spacer(Modifier.weight(1f))
            RoundBtn(Icons.Default.Close, "Zavřít přehrávání", danger = true) { vm.closePlayer() }
        }
        if (dur > 0) {
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth((pos.toFloat() / dur).coerceIn(0f, 1f)).height(3.dp).background(AccentDark))
        }
    }
}

@Composable
private fun RoundBtn(icon: ImageVector, desc: String, danger: Boolean = false, onClick: () -> Unit) {
    Box(Modifier.size(34.dp).clip(CircleShape).background(if (danger) Color(0xCCD9363E) else Color(0x99000000))
        .clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, desc, tint = Color.White, modifier = Modifier.size(20.dp))
    }
}

@Composable
fun CtlBtn(icon: ImageVector, desc: String, onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(icon, desc, tint = Color.White) }
}

/** Celá obrazovka: na šířku, skryté systémové lišty (vrátí se tažením). */
@Composable
fun ApplyFullscreen() {
    val act = LocalContext.current as? Activity ?: return
    DisposableEffect(Unit) {
        act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        val ctl = WindowCompat.getInsetsController(act.window, act.window.decorView)
        ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        ctl.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            ctl.show(WindowInsetsCompat.Type.systemBars())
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
