package cz.marek.kinosal

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.EnumSet

/**
 * Databáze sledování na NASu, společná s PC verzí (kinosal/sync.py).
 * Na sdílené složce je `.kinosal/sync/`, každé zařízení zapisuje jen do svého `<id>.json`, ostatní jen čte →
 * žádné kolize. Položka: {"k":"movie:603"|"tv:1399:1:3"|null, "f":"video/filmy/x.mkv", "p","d" (s), "w", "t" (unix s)}.
 * k = shoda podle TMDB (i jiná verze souboru / jiná cesta), f = cesta ve sdílení malými písmeny. Vyhrává novější změna.
 */
object NasSync {
    private const val DIR = "kinosal-sync"     // podsložka ve zvolené složce (na všech zařízeních stejné)

    class Result(val taken: Int, val devices: List<Pair<String, Double>>, val error: String?)

    fun deviceId(store: Store): String {
        store.getString("device_id")?.let { return it }
        val id = "android-" + java.util.UUID.randomUUID().toString().replace("-", "").take(10)
        store.putString("device_id", id)
        return id
    }

    fun deviceName() = "Android – ${android.os.Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${android.os.Build.MODEL}"

    /** Složka na NASu zvolená pro databázi (při prvním spuštění / v Nastavení), jinak null. */
    fun target(store: Store): SmbSource? = store.getString("sync_loc")?.let {
        try { SmbSource.fromJson(JSONObject(it)).takeIf { s -> s.host.isNotBlank() && s.share.isNotBlank() } } catch (e: Exception) { null }
    }

    fun setTarget(store: Store, s: SmbSource) {
        store.putString("sync_loc", s.copy(id = "sync").toJson().toString())
        store.putString("sync_hash", null)
    }

    fun label(s: SmbSource?): String {
        if (s == null) return "není vybraná"
        val p = s.path.replace('/', '\\').trim('\\')
        return "\\\\${s.serverName.ifBlank { s.host }}\\${s.share}" + if (p.isNotEmpty()) "\\$p" else ""
    }

    private fun sharePath(s: SmbSource, rel: String): String =
        listOf(s.share, s.path.replace('\\', '/').trim('/'), rel.replace('\\', '/').trim('/'))
            .filter { it.isNotEmpty() }.joinToString("/").lowercase()

    private fun mkdirs(root: SmbSource) {
        val sh = SmbPool.share(root)
        val full = SmbPool.fullPath(root, DIR)
        var cur = ""
        for (part in full.split('\\').filter { it.isNotEmpty() }) {
            cur = if (cur.isEmpty()) part else "$cur\\$part"
            try { if (!sh.folderExists(cur)) sh.mkdir(cur) } catch (_: Exception) {}
        }
    }

    private fun readText(root: SmbSource, rel: String): String =
        SmbPool.openRead(root, rel).use { f -> f.inputStream.readBytes().toString(Charsets.UTF_8) }

    private fun writeText(root: SmbSource, rel: String, text: String) {
        SmbPool.share(root).openFile(SmbPool.fullPath(root, rel),
            EnumSet.of(AccessMask.GENERIC_WRITE, AccessMask.GENERIC_READ), null, SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OVERWRITE_IF, null).use { f ->
            f.outputStream.use { it.write(text.toByteArray(Charsets.UTF_8)) }
        }
    }

    private data class Loc(val m: MediaFile, val k: String?, val f: String?)

    private fun locals(store: Store): List<Loc> {
        val srcs = store.sources().associateBy { it.id }
        return store.allMedia().mapNotNull { m ->
            val s = srcs[m.sourceId] ?: return@mapNotNull null
            val k = when {
                m.kind == "movie" && m.tmdbId != null -> "movie:${m.tmdbId}"
                m.kind == "episode" && m.season != null && m.episode != null ->
                    store.show(m.showKey)?.tmdbId?.let { "tv:$it:${m.season}:${m.episode}" }
                else -> null
            }
            Loc(m, k, sharePath(s, m.relPath))
        }
    }

    fun sync(store: Store): Result {
        val root = target(store) ?: return Result(0, emptyList(), "Není vybraná složka pro databázi (Nastavení).")
        val me = deviceId(store)
        val entries = try {
            SmbPool.list(root, DIR)
        } catch (e: Exception) {
            try { mkdirs(root); SmbPool.list(root, DIR) } catch (e2: Exception) {
                if (SmbPool.isConnectionError(e2)) SmbPool.reset()
                return Result(0, emptyList(), "Na ${label(root)} nejde číst ani vytvořit složku (${e2.message})")
            }
        }
        var loc = locals(store)
        val byK = HashMap<String, MutableList<MediaFile>>()
        val byF = HashMap<String, MutableList<MediaFile>>()
        loc.forEach { l -> l.k?.let { byK.getOrPut(it) { ArrayList() } += l.m }; l.f?.let { byF.getOrPut(it) { ArrayList() } += l.m } }
        val newest = HashMap<Long, Progress>()
        val devices = ArrayList<Pair<String, Double>>()
        for (e in entries) {
            if (e.isDir || !e.name.endsWith(".json") || e.name.removeSuffix(".json") == me) continue
            val o = try { JSONObject(readText(root, "$DIR/${e.name}")) } catch (ex: Exception) { continue }
            devices += o.optString("device", e.name) to o.optDouble("updated", 0.0)
            val items = o.optJSONArray("items") ?: continue
            for (i in 0 until items.length()) {
                val it = items.optJSONObject(i) ?: continue
                val t = (it.optDouble("t", 0.0) * 1000).toLong()
                val targets = ((if (it.isNull("k")) null else byK[it.optString("k")]).orEmpty() +
                    (if (it.isNull("f")) null else byF[it.optString("f")]).orEmpty()).distinctBy { m -> m.id }
                for (m in targets) {
                    val cur = newest[m.id]
                    if (cur == null || t > cur.updated) newest[m.id] = Progress(
                        (it.optDouble("p", 0.0) * 1000).toLong(), (it.optDouble("d", 0.0) * 1000).toLong(), it.optInt("w", 0) == 1, t)
                }
            }
        }
        val local = store.allProgress()
        var taken = 0
        for ((id, p) in newest) {
            val lp = local[id]
            if (lp == null || p.updated > lp.updated + 1000) { store.putProgress(id, p); taken++ }
        }
        if (taken > 0) store.save()
        // vlastní soubor – celý místní stav, jen když se změnil
        val prog = store.allProgress()
        val seen = HashSet<String>()
        val arr = JSONArray()
        loc.sortedWith(compareBy({ it.k ?: "" }, { it.f ?: "" })).forEach { l ->
            val p = prog[l.m.id] ?: return@forEach
            val key = l.k ?: l.f ?: return@forEach
            if (!seen.add(key)) return@forEach
            arr.put(JSONObject().put("k", l.k ?: JSONObject.NULL).put("f", l.f ?: JSONObject.NULL)
                .put("p", Math.round(p.position / 100.0) / 10.0).put("d", Math.round(p.duration / 100.0) / 10.0)
                .put("w", if (p.watched) 1 else 0).put("t", p.updated / 1000.0))
        }
        val digest = arr.toString().hashCode().toString()
        val mine = entries.any { it.name == "$me.json" }
        if (digest != store.getString("sync_hash") || !mine) {
            try {
                writeText(root, "$DIR/$me.json", JSONObject().put("v", 2).put("device", deviceName())
                    .put("updated", System.currentTimeMillis() / 1000.0).put("items", arr).toString())
                store.putString("sync_hash", digest)
            } catch (e: Exception) {
                if (SmbPool.isConnectionError(e)) SmbPool.reset()
                return Result(taken, devices, "Nejde zapsat na ${label(root)} – zkontrolujte právo zápisu (${e.message})")
            }
        }
        return Result(taken, devices, null)
    }
}

/** Probuzení NAS po síti (Wake-on-LAN): magický paket na všesměrovou adresu, port 9 a 7. */
object WakeOnLan {
    fun parseMac(mac: String): ByteArray? {
        val hex = mac.replace(Regex("[^0-9A-Fa-f]"), "")
        if (hex.length != 12) return null
        return ByteArray(6) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    fun send(mac: String, host: String = ""): Boolean {
        val m = parseMac(mac) ?: return false
        val pkt = ByteArray(6 + 16 * 6)
        for (i in 0 until 6) pkt[i] = 0xFF.toByte()
        for (i in 1..16) System.arraycopy(m, 0, pkt, i * 6, 6)
        return try {
            DatagramSocket().use { sock ->
                sock.broadcast = true
                val targets = mutableListOf(InetAddress.getByName("255.255.255.255"))
                // i na všesměrovou adresu podsítě serveru (x.y.z.255), některé routery 255.255.255.255 nepustí
                Regex("^(\\d+\\.\\d+\\.\\d+)\\.\\d+$").find(host.trim())?.let {
                    targets += InetAddress.getByName(it.groupValues[1] + ".255")
                }
                for (t in targets) for (port in listOf(9, 7)) sock.send(DatagramPacket(pkt, pkt.size, t, port))
            }
            true
        } catch (_: Exception) { false }
    }
}
