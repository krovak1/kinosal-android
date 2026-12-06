package cz.marek.kinosal

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Kódování cest uvnitř adres smbsrc://<zdroj>/<cesta>.
 * Každý segment se kóduje zvlášť (mezery, diakritika, #, %, ?, čárky, apostrofy, +, &…),
 * lomítka zůstávají. Čistý Kotlin – testovatelné na JVM bez Androidu.
 */
object PathCodec {
    private const val UTF8 = "UTF-8"

    fun encode(rel: String): String =
        rel.trim('/').split('/').joinToString("/") { seg ->
            URLEncoder.encode(seg, UTF8)
                .replace("+", "%20")      // URLEncoder kóduje mezeru jako +, v cestě musí být %20
                .replace("*", "%2A")
                .replace("%7E", "~")
        }

    fun decode(encoded: String): String =
        encoded.trim('/').split('/').joinToString("/") { seg ->
            // „+“ v cestě znamená plus, ne mezeru → před dekódováním ochránit
            URLDecoder.decode(seg.replace("+", "%2B"), UTF8)
        }

    fun uriString(sourceId: String, rel: String): String = "smbsrc://$sourceId/" + encode(rel)
}
