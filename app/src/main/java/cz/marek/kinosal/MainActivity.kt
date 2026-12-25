package cz.marek.kinosal

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.Lifecycle
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    private val vm: AppVM by viewModels()

    /** PlayerView z PlayerHost – podle jeho polohy se animuje vstup do PiP. */
    var playerView: View? = null

    companion object {
        private const val ACTION_PIP = "cz.marek.kinosal.PIP_CONTROL"
        private const val CMD_BACK = 1
        private const val CMD_TOGGLE = 2
        private const val CMD_FWD = 3
    }

    // tlačítka v okně PiP (−10 s, přehrát/pauza, +30 s)
    private val pipReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra("cmd", 0)) {
                CMD_BACK -> vm.seekBy(-10_000)
                CMD_TOGGLE -> vm.togglePlay()
                CMD_FWD -> vm.seekBy(30_000)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // ViewModel vytvořit HNED – nesmí vzniknout až uvnitř snapshotFlow { } (snímek jen pro čtení):
        // jeho init zapisuje stav (spuštění skenu) a to by shodilo aplikaci
        // („Cannot modify a state object in a read-only snapshot“ – pád při každém startu se zdrojem)
        vm.hashCode()
        if (savedInstanceState == null) fromNotification(intent)
        enableEdgeToEdge()
        ContextCompat.registerReceiver(this, pipReceiver, IntentFilter(ACTION_PIP), ContextCompat.RECEIVER_NOT_EXPORTED)
        setContent {
            val dark = isDark(vm.themeMode)
            // ikony stavového řádku podle zvoleného motivu (ne podle systému)
            DisposableEffect(dark) {
                val t = android.graphics.Color.TRANSPARENT
                enableEdgeToEdge(
                    statusBarStyle = if (dark) SystemBarStyle.dark(t) else SystemBarStyle.light(t, t),
                    navigationBarStyle = if (dark) SystemBarStyle.dark(t) else SystemBarStyle.light(t, t),
                )
                onDispose {}
            }
            KinoTheme(vm.themeMode) { App(vm) }
        }
        // při změně přehrávání / poměru stran aktualizovat parametry PiP (auto-vstup, ikona pauzy)
        lifecycleScope.launch {
            snapshotFlow { Triple(vm.playing, vm.current?.id, vm.videoAspect) }.collect { updatePipParams() }
        }
    }

    private fun action(cmd: Int, icon: Int, title: String): RemoteAction {
        val intent = Intent(ACTION_PIP).setPackage(packageName).putExtra("cmd", cmd)
        val pi = PendingIntent.getBroadcast(this, cmd, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return RemoteAction(Icon.createWithResource(this, icon), title, title, pi)
    }

    private fun pipParams(): PictureInPictureParams {
        // povolený rozsah poměru stran je 1:2,39 až 2,39:1
        val ratio = vm.videoAspect.coerceIn(1f / 2.38f, 2.38f)
        val b = PictureInPictureParams.Builder()
            .setAspectRatio(Rational((ratio * 1000).roundToInt(), 1000))
            .setActions(
                listOf(
                    action(CMD_BACK, R.drawable.ic_pip_rewind, "−10 s"),
                    if (vm.playing) action(CMD_TOGGLE, R.drawable.ic_pip_pause, "Pauza")
                    else action(CMD_TOGGLE, R.drawable.ic_pip_play, "Přehrát"),
                    action(CMD_FWD, R.drawable.ic_pip_forward, "+30 s"),
                )
            )
        playerView?.let { v ->
            val r = Rect()
            if (v.isAttachedToWindow && v.getGlobalVisibleRect(r)) b.setSourceRectHint(r)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            b.setAutoEnterEnabled(vm.current != null && vm.playing)
            b.setSeamlessResizeEnabled(true)
        }
        return b.build()
    }

    fun updatePipParams() {
        try {
            setPictureInPictureParams(pipParams())
        } catch (_: Exception) {
        }
    }

    fun enterPip() {
        if (vm.current == null) return
        try {
            enterPictureInPictureMode(pipParams())
        } catch (_: Exception) {
        }
    }

    /** Klepnutí na oznámení „Připraveno“. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        fromNotification(intent)
    }

    private fun fromNotification(i: Intent?) {
        val id = i?.getLongExtra(AwayWorker.EXTRA_MEDIA, -1L) ?: -1L
        if (id < 0) return
        i?.removeExtra(AwayWorker.EXTRA_MEDIA)
        vm.play(id)
    }

    override fun onStart() { super.onStart(); AwayWorker.foreground = true }
    override fun onStop() { AwayWorker.foreground = false; super.onStop() }

    override fun onResume() {
        super.onResume()
        updatePipParams()
        vm.syncNow()             // po návratu do aplikace převzít, co se mezitím sledovalo na PC
    }

    // Android 8–11: vstup do PiP při odchodu z aplikace (12+ řeší setAutoEnterEnabled)
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && vm.current != null && vm.playing) enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        vm.inPip = isInPictureInPictureMode
        if (!isInPictureInPictureMode && vm.current != null) {
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                vm.expand()                 // okno PiP rozbaleno zpět do aplikace → velký přehrávač
            } else {
                vm.pauseAndSave()           // okno PiP zavřeno křížkem / stažením → pauza a uložení
                vm.minimize()
            }
        }
    }

    override fun onStop() {
        super.onStop()
        // odchod z aplikace bez PiP nebo zavření okna PiP = pauza a uložení pozice
        if (!isInPictureInPictureMode) vm.pauseAndSave()
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(pipReceiver)
        } catch (_: Exception) {
        }
        playerView = null
        super.onDestroy()
    }
}
