package cz.marek.kinosal

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.EnumSet

/**
 * Společný průběh sledování s PC verzí Kinosálu.
 * V kořeni každého zdroje leží soubor `.kinosal-sync.json`:
 *   {"v":1,"items":{"Filmy/Matrix/The.Matrix.1999.mkv":{"p":125.0,"d":8160.0,"w":0,"t":1765000000.0}}}
 * p/d = pozice a délka v sekundách, w = zhlédnuto, t = čas změny (unix, sekundy).
 * Sloučení: u každé položky vyhrává novější změna. Bez práva zápisu se jen čte.
 */
object SyncFile {
    const val NAME = ".kinosal-sync.json"

    private fun read(s: SmbSource): JSONObject? = try {
        SmbPool.openRead(s, NAME).use { f -> JSONObject(f.inputStream.readBytes().toString(Charsets.UTF_8)) }
    } catch (e: Exception) {
        if (SmbPool.isConnectionError(e)) SmbPool.reset()      // mrtvé spojení nenechat v zásobě pro Složky
        android.util.Log.i("Kinosal", "sync čtení ${s.name}: ${e.javaClass.simpleName} ${e.message}")
        null
    }

    private fun write(s: SmbSource, o: JSONObject): Boolean = try {
        SmbPool.share(s).openFile(SmbPool.fullPath(s, NAME),
            EnumSet.of(AccessMask.GENERIC_WRITE, AccessMask.GENERIC_READ), null, SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OVERWRITE_IF, null).use { f ->
            f.outputStream.use { it.write(o.toString().toByteArray(Charsets.UTF_8)) }
        }
        true
    } catch (e: Exception) {
        if (SmbPool.isConnectionError(e)) SmbPool.reset()
        android.util.Log.i("Kinosal", "sync zápis ${s.name}: ${e.javaClass.simpleName} ${e.message}")
        false
    }

    /** Vrátí počet položek převzatých z ostatních zařízení, nebo null když soubor nejde ani číst ani zapsat. */
    fun syncSource(store: Store, s: SmbSource): Int? {
        val remote = read(s)
        val items = remote?.optJSONObject("items") ?: JSONObject()
        val local = store.allProgress()
        var taken = 0
        var changed = false
        val seen = HashSet<String>()
        // vzdálené → místní
        val keys = items.keys().asSequence().toList()
        for (rel in keys) {
            val e = items.optJSONObject(rel) ?: continue
            val m = store.mediaByPath(s.id, rel) ?: continue
            seen += rel
            val t = (e.optDouble("t", 0.0) * 1000).toLong()
            val lp = local[m.id]
            if (lp == null || t > lp.updated + 1000) {
                store.putProgress(m.id, Progress((e.optDouble("p", 0.0) * 1000).toLong(),
                    (e.optDouble("d", 0.0) * 1000).toLong(), e.optInt("w", 0) == 1, t))
                taken++
            } else if (lp.updated > t + 1000) {
                items.put(rel, entry(lp)); changed = true
            }
        }
        // místní, které vzdáleně chybí
        for ((id, p) in local) {
            val m = store.media(id) ?: continue
            if (m.sourceId != s.id || m.relPath in seen) continue
            if (p.position <= 0 && !p.watched) continue
            items.put(m.relPath, entry(p)); changed = true
        }
        if (changed || remote == null) {
            val ok = write(s, JSONObject().put("v", 1).put("items", items))
            if (!ok && remote == null) return null
        }
        return taken
    }

    private fun entry(p: Progress) = JSONObject()
        .put("p", p.position / 1000.0).put("d", p.duration / 1000.0)
        .put("w", if (p.watched) 1 else 0).put("t", p.updated / 1000.0)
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
