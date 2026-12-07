package cz.marek.kinosal

import android.content.Context
import android.os.Environment
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import java.io.File

/**
 * Stažení videí do telefonu (na cestu bez sítě). Soubory leží ve složce aplikace
 * (Android/data/cz.marek.kinosal/files/Movies/<zdroj>/<cesta>), při odinstalaci se smažou.
 * Přehrávač stažený soubor použije automaticky místo Samby.
 */
@OptIn(UnstableApi::class)
object Downloads {
    private var base: File? = null

    fun init(ctx: Context) {
        if (base == null) base = (ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: File(ctx.filesDir, "Movies"))
    }

    private fun target(sid: String, rel: String): File? {
        val b = base ?: return null
        val safe = rel.split('/').filter { it.isNotBlank() && it != ".." }.joinToString("/")
        return File(File(b, sid.replace(Regex("[^A-Za-z0-9_-]"), "_")), safe)
    }

    /** Stažený (kompletní) soubor, nebo null. */
    @Suppress("UNUSED_PARAMETER")
    fun file(store: Store, sid: String, rel: String): File? = target(sid, rel)?.takeIf { it.isFile && it.length() > 0 }

    fun delete(sid: String, rel: String) {
        target(sid, rel)?.let { f -> f.delete(); File(f.path + ".part").delete() }
    }

    /** Volné místo v telefonu (B). */
    fun freeSpace(): Long = base?.let { it.mkdirs(); it.usableSpace } ?: 0L

    fun totalSize(): Long = base?.walkTopDown()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L

    fun deleteAll() { base?.listFiles()?.forEach { it.deleteRecursively() } }

    /**
     * Stáhne soubor (pokračuje v přerušeném stahování). [progress] dostává (staženo, celkem).
     * [cancelled] = zrušit. Vrací true po úspěšném dokončení.
     */
    fun download(store: Store, sid: String, rel: String, total: Long,
                 progress: (Long, Long) -> Unit, cancelled: () -> Boolean): Boolean {
        val f = target(sid, rel) ?: return false
        f.parentFile?.mkdirs()
        val part = File(f.path + ".part")
        var done = if (part.exists()) part.length() else 0L
        val ds = SmbDataSource(store)
        try {
            val len = ds.open(DataSpec.Builder().setUri(SmbPool.uri(sid, rel)).setPosition(done).build())
            val all = if (len != C.LENGTH_UNSET.toLong()) done + len else total
            java.io.FileOutputStream(part, true).use { out ->
                val buf = ByteArray(512 * 1024)
                var last = 0L
                while (true) {
                    if (cancelled()) return false
                    val n = ds.read(buf, 0, buf.size)
                    if (n == C.RESULT_END_OF_INPUT || n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    val now = System.currentTimeMillis()
                    if (now - last > 500) { last = now; progress(done, all) }
                }
            }
            if (all > 0 && done < all) return false
            f.delete()
            return part.renameTo(f)
        } finally {
            try { ds.close() } catch (_: Exception) {}
        }
    }
}
