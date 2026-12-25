package cz.marek.kinosal

import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap

/** Stav požadavku, jak ho hlásí server (počítač doma s Kinosálem v roli Server). */
data class AwayStatus(
    val id: String, val title: String, val state: String, val progress: Float, val bytes: Long, val total: Long,
    val eta: Long, val error: String, val file: String, val subs: List<String>, val size: Long, val created: Long,
) {
    companion object {
        fun of(o: JSONObject) = AwayStatus(
            o.optString("id"), o.optString("title"), o.optString("state"), o.optDouble("progress", 0.0).toFloat(),
            o.optLong("bytes"), o.optLong("total"), if (o.isNull("eta")) 0 else o.optLong("eta"), o.optString("error"), o.optString("file"),
            o.optJSONArray("subs")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty(),
            o.optLong("size"), (o.optDouble("created", 0.0) * 1000).toLong(),
        )
    }

    /** Text pro uživatele. */
    fun text(): String = when (state) {
        "waiting" -> "Server o videu ví, čeká ve frontě za jiným."
        "transcoding" -> "Server video zmenšuje… ${(progress * 100).toInt()} %"
        "uploading" -> "Server nahrává video do cloudu… " +
            (if (total > 0) "%.2f z %.2f GB".format(bytes / 1073741824.0, total / 1073741824.0) else "") +
            if (eta > 0) ", zbývá asi ${maxOf(1, Math.round(eta / 60.0))} min" else ""
        "ready" -> "Připraveno."
        "error" -> "Nepovedlo se: ${error.ifEmpty { "neznámá chyba" }}"
        else -> state
    }
}

/**
 * Přehrávání mimo domov (stejný protokol jako PC, kinosal/away.py): telefon zapíše požadavek do cloudu,
 * server doma video nahraje a telefon ho odtud streamuje.
 * Id požadavku = „<čas>-<otisk sdílení a cesty>“; předpona „z“ = příprava dalšího dílu předem.
 */
object Away {
    private const val BASE = "na-cestu"
    const val QUIET_MS = 90_000L

    data class Ref(val share: String, val path: String, val host: String)

    fun ref(s: SmbSource, rel: String) = Ref(s.share.trim().trim('/', '\\'),
        listOf(s.path.replace('\\', '/').trim('/'), rel.trim('/')).filter { it.isNotEmpty() }.joinToString("/"),
        s.host.trim().trim('/', '\\'))

    /** Vidí telefon domácí úložiště? */
    fun reachable(s: SmbSource, timeoutMs: Int = 2500): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(s.host.trim().trim('/', '\\'), 445), timeoutMs) }
        true
    } catch (_: Exception) { false }

    private fun digest(r: Ref) = Nas.sha1(Normalizer.normalize("${r.share}/${r.path}", Normalizer.Form.NFC).lowercase(java.util.Locale.ROOT)).take(12)

    fun status(a: CloudAcc, rid: String): AwayStatus? = try {
        AwayStatus.of(JSONObject(Clouds.read(a, "$BASE/stav/$rid.json").toString(Charsets.UTF_8)))
    } catch (_: CloudMissing) { null } catch (_: org.json.JSONException) { null }

    private fun names(a: CloudAcc, dir: String) = try {
        Clouds.list(a, "$BASE/$dir").filter { !it.isDir && it.name.endsWith(".json") }.map { it.name.removeSuffix(".json") }
    } catch (_: CloudMissing) { emptyList() }

    /** Poslední požadavek na totéž video (z kteréhokoli zařízení), nebo null. */
    fun find(a: CloudAcc, r: Ref): Pair<String, AwayStatus?>? {
        val d = "-" + digest(r)
        val rid = (names(a, "stav") + names(a, "pozadavky")).filter { it.endsWith(d) }.maxByOrNull { it.trimStart('z') } ?: return null
        return rid to status(a, rid)
    }

    /** Hotový či rozdělaný požadavek; když žádný není (nebo skončil chybou), založí nový. */
    fun ensure(a: CloudAcc, r: Ref, title: String, auto: Boolean = false): Pair<String, AwayStatus?> {
        find(a, r)?.let { (rid, st) ->
            val stale = st?.state == "error" || (rid.startsWith("z") && !auto && st == null)
            if (!stale) return rid to st
            delete(a, rid)
        }
        val rid = (if (auto) "z" else "") + System.currentTimeMillis() + "-" + digest(r)
        Clouds.write(a, "$BASE/pozadavky/$rid.json", JSONObject().put("v", 1).put("id", rid)
            .put("t", System.currentTimeMillis() / 1000.0).put("title", title).put("device", NasSync.deviceName())
            .put("share", r.share).put("path", r.path).put("host", r.host).toString().toByteArray())
        return rid to null
    }

    fun items(a: CloudAcc): List<AwayStatus> = names(a, "stav").mapNotNull { status(a, it) }.sortedByDescending { it.created }

    fun delete(a: CloudAcc, rid: String) {
        Clouds.delete(a, "$BASE/pozadavky/$rid.json")       // nejdřív požadavek: server podle toho pozná zrušení
        Clouds.delete(a, "$BASE/video/$rid", dir = true)
        Clouds.delete(a, "$BASE/stav/$rid.json")
    }

    // ---------------------------------------------------------------- čtení videa
    private val links = ConcurrentHashMap<String, Pair<String, Long>>()

    /**
     * Video v cloudu čtené od [pos]. Výpadek signálu, přechod mezi sítěmi i vypršelou adresu řeší samo:
     * naváže od stejného místa s čerstvou adresou.
     */
    class Reader(private val a: CloudAcc, private val rel: String, private var pos: Long, val size: Long) : InputStream() {
        private var resp: okhttp3.Response? = null
        private var inp: InputStream? = null
        private val key = "${a.id}/$rel"

        private fun open() {
            val now = System.currentTimeMillis()
            val u = links[key]?.takeIf { now - it.second < 1_800_000 }?.first ?: Clouds.link(a, rel).also { links[key] = it to now }
            val r = Clouds.http.newCall(okhttp3.Request.Builder().url(u).header("Range", "bytes=$pos-").build()).execute()
            if (!r.isSuccessful || (pos > 0 && r.code != 206)) { val c = r.code; r.close(); throw IOException("cloud HTTP $c") }
            resp = r
            inp = r.body!!.byteStream()
        }

        override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xff }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= size) return -1
            val t0 = System.currentTimeMillis()
            var wait = 500L
            while (true) {
                try {
                    if (inp == null) open()
                    val n = inp!!.read(b, off, minOf(len.toLong(), size - pos).toInt())
                    if (n > 0) { pos += n; return n }
                    throw IOException("spojení skončilo předčasně")
                } catch (e: CloudMissing) {
                    throw e
                } catch (e: Exception) {
                    close()
                    links.remove(key)
                    if (System.currentTimeMillis() - t0 > 25_000) throw IOException("cloud: ${e.message}", e)
                    SmbStats.lastError = "Čekám na připojení… (${e.message})"
                    Thread.sleep(wait)
                    wait = minOf(4000L, wait * 2)
                }
            }
        }

        override fun close() {
            try { resp?.close() } catch (_: Exception) {}
            resp = null; inp = null
        }
    }
}
