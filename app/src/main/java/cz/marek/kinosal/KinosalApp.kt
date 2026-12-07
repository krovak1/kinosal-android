package cz.marek.kinosal

import android.app.Application
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Zachytí každý pád aplikace a zapíše ho do filesDir/crash.txt (verze, zařízení, Android, výpis chyby).
 * Při dalším spuštění se aplikace otevře v nouzovém režimu a chybu ukáže (Kopírovat / Sdílet).
 */
class KinosalApp : Application(), coil.ImageLoaderFactory {
    /** Plakáty a fotky z TMDB se nemění → velká trvalá cache na disku, knihovna se načte hned i bez sítě. */
    override fun newImageLoader(): coil.ImageLoader = coil.ImageLoader.Builder(this)
        .memoryCache { coil.memory.MemoryCache.Builder(this).maxSizePercent(0.20).build() }
        .diskCache {
            coil.disk.DiskCache.Builder().directory(cacheDir.resolve("obrazky")).maxSizeBytes(500L * 1024 * 1024).build()
        }
        .respectCacheHeaders(false)
        .crossfade(true)
        .build()

    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                writeCrash(this, thread, error)
            } catch (_: Throwable) {
            }
            previous?.uncaughtException(thread, error)   // proces nechat spadnout standardně
        }
    }

    companion object {
        fun crashFile(app: Application): File = File(app.filesDir, "crash.txt")

        fun writeCrash(app: Application, thread: Thread, error: Throwable) {
            val sw = StringWriter()
            error.printStackTrace(PrintWriter(sw))
            val text = buildString {
                append("Kinosál ").append(BuildConfig.VERSION_NAME).append(" (").append(BuildConfig.VERSION_CODE).append(")\n")
                append("Čas: ").append(SimpleDateFormat("d. M. yyyy HH:mm:ss", Locale("cs", "CZ")).format(Date())).append('\n')
                append("Zařízení: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n')
                append("Android: ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
                append("Vlákno: ").append(thread.name).append("\n\n")
                append(sw.toString().take(60_000))
            }
            val f = crashFile(app)
            val tmp = File(f.path + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
        }

        fun readCrash(app: Application): String? = try {
            crashFile(app).takeIf { it.exists() && it.length() > 0 }?.readText()
        } catch (_: Throwable) {
            null
        }
    }
}
