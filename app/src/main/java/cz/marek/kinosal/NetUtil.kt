package cz.marek.kinosal

/**
 * Čistý Kotlin (bez Androidu) – NetBIOS dotazy/odpovědi a výpočet rozsahu podsítě.
 * Odděleno, aby šlo testovat na běžném JVM.
 */
object NetUtil {

    data class NbName(val name: String, val suffix: Int, val group: Boolean)

    data class NbStatus(val names: List<NbName>) {
        /** Jméno počítače: unikátní jméno se sufixem 0x20 (server) nebo 0x00 (pracovní stanice). */
        val computer: String?
            get() = names.firstOrNull { !it.group && it.suffix == 0x20 }?.name
                ?: names.firstOrNull { !it.group && it.suffix == 0x00 }?.name
        /** Pracovní skupina / doména: skupinové jméno se sufixem 0x00. */
        val workgroup: String?
            get() = names.firstOrNull { it.group && it.suffix == 0x00 }?.name
        /** Nabízí sdílení souborů (služba Server, sufix 0x20). */
        val isFileServer: Boolean get() = names.any { !it.group && it.suffix == 0x20 }
    }

    /** NetBIOS „first-level“ kódování jména (16 bajtů → 32 znaků A–P). */
    fun encodeName(name: String, suffix: Int = 0x00, pad: Int = 0x20): ByteArray {
        val raw = ByteArray(16) { pad.toByte() }
        val src = name.uppercase().toByteArray(Charsets.US_ASCII)
        if (name == "*") {
            raw.fill(0)
            raw[0] = '*'.code.toByte()
        } else {
            for (i in 0 until minOf(15, src.size)) raw[i] = src[i]
            raw[15] = suffix.toByte()
        }
        val out = ByteArray(34)
        out[0] = 0x20
        for (i in 0 until 16) {
            val b = raw[i].toInt() and 0xFF
            out[1 + i * 2] = ('A'.code + (b shr 4)).toByte()
            out[2 + i * 2] = ('A'.code + (b and 0x0F)).toByte()
        }
        out[33] = 0
        return out
    }

    /** Dotaz „Node Status“ (NBSTAT) na jméno „*“ – odpoví každý počítač s NetBIOS (UDP 137). */
    fun buildNodeStatusQuery(txId: Int): ByteArray {
        val q = ByteArray(12 + 34 + 4)
        q[0] = (txId shr 8).toByte()
        q[1] = txId.toByte()
        q[2] = 0x00                // flags: standardní dotaz
        q[3] = 0x00
        q[4] = 0x00; q[5] = 0x01   // QDCOUNT = 1
        System.arraycopy(encodeName("*"), 0, q, 12, 34)
        q[46] = 0x00; q[47] = 0x21 // QTYPE = NBSTAT
        q[48] = 0x00; q[49] = 0x01 // QCLASS = IN
        return q
    }

    private fun u16(b: ByteArray, i: Int) = ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)

    /** Přeskočí jméno v DNS/NetBIOS zprávě (i komprimovaný ukazatel). Vrací index za jménem. */
    private fun skipName(b: ByteArray, start: Int): Int {
        var i = start
        while (i < b.size) {
            val len = b[i].toInt() and 0xFF
            if (len == 0) return i + 1
            if (len and 0xC0 == 0xC0) return i + 2
            i += len + 1
        }
        return -1
    }

    /** Rozparsuje odpověď na NBSTAT. Vrací null, pokud to není platná odpověď. */
    fun parseNodeStatus(b: ByteArray, len: Int = b.size): NbStatus? {
        val d = if (len < b.size) b.copyOf(len) else b
        if (d.size < 12 + 2 + 10 + 1) return null
        val flags = u16(d, 2)
        if (flags and 0x8000 == 0) return null          // není odpověď
        val ancount = u16(d, 6)
        if (ancount < 1) return null
        var i = skipName(d, 12)
        if (i < 0 || i + 10 > d.size) return null
        val type = u16(d, i)
        if (type != 0x21) return null
        val rdlen = u16(d, i + 8)
        i += 10
        if (i >= d.size || rdlen < 1) return null
        val count = d[i].toInt() and 0xFF
        i += 1
        val names = ArrayList<NbName>()
        for (n in 0 until count) {
            if (i + 18 > d.size) break
            val name = String(d, i, 15, Charsets.ISO_8859_1).trimEnd(' ', '\u0000')
            val suffix = d[i + 15].toInt() and 0xFF
            val nameFlags = u16(d, i + 16)
            names += NbName(name, suffix, nameFlags and 0x8000 != 0)
            i += 18
        }
        return if (names.isEmpty()) null else NbStatus(names)
    }

    // ------------------------------------------------------------ podsíť
    fun ipToInt(ip: String): Int? {
        val p = ip.trim().split('.')
        if (p.size != 4) return null
        var v = 0
        for (x in p) {
            val n = x.toIntOrNull() ?: return null
            if (n !in 0..255) return null
            v = (v shl 8) or n
        }
        return v
    }

    fun intToIp(v: Int): String = "${(v ushr 24) and 255}.${(v ushr 16) and 255}.${(v ushr 8) and 255}.${v and 255}"

    /**
     * Adresy k prohledání v podsíti zařízení. Větší sítě než /24 se omezí na /24 kolem vlastní IP
     * (max 254 adres). Vlastní adresa, adresa sítě a broadcast se vynechají.
     */
    fun subnetHosts(ip: String, prefix: Int): List<String> {
        val addr = ipToInt(ip) ?: return emptyList()
        val p = prefix.coerceIn(0, 32).let { if (it < 24) 24 else it }
        if (p >= 31) return emptyList()
        val mask = if (p == 0) 0 else (-1 shl (32 - p))
        val net = addr and mask
        val bcast = net or mask.inv()
        val out = ArrayList<String>()
        var h = net + 1
        while (h < bcast) {
            if (h != addr) out += intToIp(h)
            h++
        }
        return out
    }

    /** Broadcast adresa podsítě (pro NetBIOS dotaz). */
    fun broadcast(ip: String, prefix: Int): String? {
        val addr = ipToInt(ip) ?: return null
        val p = prefix.coerceIn(1, 30)
        val mask = -1 shl (32 - p)
        return intToIp((addr and mask) or mask.inv())
    }

    fun isIpv4(s: String): Boolean = ipToInt(s) != null
}
