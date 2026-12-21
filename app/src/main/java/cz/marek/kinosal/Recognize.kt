package cz.marek.kinosal

/**
 * Chytřejší rozpoznání filmů (stejný algoritmus jako desktop recognize.py): čištění názvů
 * (DVDRip, aXXo, _converted…), pořadí dílu, tolerance překlepů a slepených slov, překlady (SK/EN…),
 * kolekce (Big Man 1–6, Ace Ventura 1–2).
 */
object Recognize {
    const val VERSION = 2
    const val GOOD = 0.80
    const val ACCEPT = 0.66

    data class Info(val full: String, val base: String, val num: Int?, val sub: String)

    private val JUNK = (
        "2160p 1080p 1080i 720p 576p 480p 4k uhd bluray blu ray bdrip brrip bdremux webdl web dl webrip web hdtv hdrip " +
            "dvdrip dvdscr dvd5 dvd9 dvd tvrip satrip vhsrip vhs camrip cam ts x264 x265 h264 h265 hevc avc xvid divx " +
            "aac ac3 eac3 dd51 ddp51 dts truehd atmos hdr10 hdr dv dovi remux proper repack extended unrated limited " +
            "internal retail converted convert axxo fxg klaxxon diamond ctu maxspeed yify yts rarbg ettv eztv " +
            "cz sk en eng cze czech slovak dabing dab cesky titulky tit subs sub multi dual audio cd1 cd2 cd3 " +
            "part1 part2 sample final complete remastered directors cut 25fps 23976 avi mkv mp4"
        ).split(" ").toSet()
    private val ROMAN = mapOf("i" to 1, "ii" to 2, "iii" to 3, "iv" to 4, "v" to 5, "vi" to 6, "vii" to 7,
        "viii" to 8, "ix" to 9, "x" to 10)
    private val ROMAN_OUT = ROMAN.entries.associate { it.value to it.key.uppercase() }
    private val PART = Regex("(?i)^(part|cast|dil|diel|pt|vol|chapter|kapitola)$")

    fun norm(s: String?): String = NameParser.normalize((s ?: "").replace("&", " and "))

    private fun tokens(s: String?): List<String> {
        var t = (s ?: "").replace(Regex("[\\[{][^\\]}]*[\\]}]"), " ")
        t = t.replace(Regex("(?<=[a-zA-Z])(?=\\d{1,2}(?:\\D|$))"), " ")
        return norm(t).split(' ').filter { it.isNotEmpty() }
    }

    fun clean(title: String?): String {
        val out = ArrayList<String>()
        for ((i, t) in tokens(title).withIndex()) {
            if (t in JUNK) { if (i > 0) break else continue }
            out += t
        }
        return out.joinToString(" ")
    }

    fun analyze(title: String?): Info {
        val toks = clean(title).split(' ').filter { it.isNotEmpty() }
        var num: Int? = null
        var base = toks
        var sub = emptyList<String>()
        for (i in 1 until toks.size) {
            val t = toks[i]
            var n: Int? = null
            if (t.length <= 2 && t.all { it.isDigit() } && t.toInt() in 1..20) n = t.toInt()
            else if (t in ROMAN && t != "i" && (t != "x" || i == toks.size - 1) && (t != "v" || i == toks.size - 1)) n = ROMAN[t]
            if (n != null) {
                var b = toks.subList(0, i)
                if (b.size > 1 && PART.matches(b.last())) b = b.dropLast(1)
                num = n; base = b; sub = toks.subList(i + 1, toks.size)
                break
            }
        }
        return Info(toks.joinToString(" "), base.joinToString(" "), num, sub.joinToString(" "))
    }

    fun asSeries(i: Info) = Info(i.full, i.full, null, "")

    private fun stripNum(n: String): String = analyze(n.split(Regex("\\s*[:–]\\s*|\\s+-\\s+"), 2)[0]).base

    // Ratcliff/Obershelp (jako difflib.SequenceMatcher.ratio)
    private fun matches(a: String, b: String): Int {
        if (a.isEmpty() || b.isEmpty()) return 0
        var best = 0; var ai = 0; var bi = 0
        val prev = IntArray(b.length + 1)
        val cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            for (j in 1..b.length) {
                cur[j] = if (a[i - 1] == b[j - 1]) prev[j - 1] + 1 else 0
                if (cur[j] > best) { best = cur[j]; ai = i - best; bi = j - best }
            }
            System.arraycopy(cur, 0, prev, 0, cur.size)
            java.util.Arrays.fill(cur, 0)
        }
        if (best == 0) return 0
        return best + matches(a.substring(0, ai), b.substring(0, bi)) +
            matches(a.substring(ai + best), b.substring(bi + best))
    }

    private fun ratio(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val r1 = 2.0 * matches(a, b) / (a.length + b.length)
        val a2 = a.replace(" ", ""); val b2 = b.replace(" ", "")
        val r2 = 2.0 * matches(a2, b2) / (a2.length + b2.length)
        return maxOf(r1, r2)
    }

    fun similarity(info: Info, name: String?): Double {
        val n = norm(name)
        if (n.isEmpty()) return 0.0
        var s = maxOf(ratio(info.full, n), ratio(info.base, stripNum(name!!)) * 0.97)
        if (info.sub.isNotEmpty()) s = maxOf(s, ratio("${info.base} ${info.sub}", n), ratio(info.sub, n) * 0.9)
        if (info.base.length >= 4 && (n.startsWith(info.base + " ") || n == info.base)) s = maxOf(s, 0.86)
        return s
    }

    fun numIn(name: String?): Int? {
        for (t in tokens(name).drop(1)) {
            if (t.length <= 2 && t.all { it.isDigit() } && t.toInt() in 1..20) return t.toInt()
            if (t in ROMAN && t !in setOf("i", "v", "x")) return ROMAN[t]
        }
        return null
    }

    fun queries(info: Info, maxQ: Int = 16): List<String> {
        val out = ArrayList<String>()
        fun add(q: String) { val t = q.trim(); if (t.length >= 2 && t !in out) out += t }
        add(info.full)
        info.num?.let { add("${info.base} $it"); add("${info.base} ${ROMAN_OUT[it] ?: it}") }
        if (info.sub.isNotEmpty()) { add("${info.base} ${info.sub}"); add(info.sub) }
        add(info.base)
        val words = info.base.split(' ').filter { it.isNotEmpty() }
        if (words.size == 1 && words[0].length in 5..12) {
            val w = words[0]; val mid = w.length / 2
            (2 until w.length - 1).sortedBy { kotlin.math.abs(it - mid) }.take(4).forEach { add("${w.take(it)} ${w.drop(it)}") }
        }
        for ((i, w) in words.withIndex()) {
            if (w.length < 4) continue
            for (k in listOf(w.length - 1, 2)) add((words.take(i) + w.take(k) + words.drop(i + 1)).joinToString(" "))
        }
        if (words.size >= 2) {
            for (i in words.indices) add((words.take(i) + words.drop(i + 1)).joinToString(" "))
            words.filter { it.length >= 5 }.sortedByDescending { it.length }.take(2).forEach { add(it) }
        }
        return out.take(maxQ)
    }

    /** (shoda 0..1, skóre) */
    fun score(info: Info, h: Tmdb.SearchHit, year: Int?, extra: List<String> = emptyList()): Pair<Double, Double> {
        val names = listOf(h.title, h.original) + extra
        val sim = names.filter { it.isNotBlank() }.maxOfOrNull { similarity(info, it) } ?: 0.0
        var sc = sim
        val ry = h.year.toIntOrNull()
        if (year != null && ry != null) {
            val d = kotlin.math.abs(ry - year)
            sc += if (d == 0) 0.15 else if (d == 1) 0.05 else -0.12
        }
        val n = numIn(h.title) ?: numIn(h.original)
        if (info.num != null && info.num > 1) sc += if (n == info.num) 0.06 else if (n != null) -0.05 else 0.0
        else if (n != null && n > 1) sc -= 0.05
        sc += minOf(h.popularity, 100.0) / 2000
        return sim to sc
    }

    class Result(val hit: Tmdb.SearchHit?, val sim: Double, val candidates: List<Pair<Tmdb.SearchHit, Double>>)

    fun best(
        info: Info, year: Int?, search: (String, Int?) -> List<Tmdb.SearchHit>,
        altTitles: ((Tmdb.SearchHit) -> List<String>)? = null, maxQ: Int = 16,
    ): Result {
        var bestHit: Tmdb.SearchHit? = null
        var bestSim = 0.0
        var bestSc = -9.0
        val seen = LinkedHashMap<Int, Triple<Tmdb.SearchHit, Double, Double>>()
        for ((qi, q) in queries(info, maxQ).withIndex()) {
            var res = search(q, year)
            if (res.isEmpty() && year != null) res = search(q, null)
            for ((pos, r) in res.take(12).withIndex()) {
                if (seen.containsKey(r.id)) continue
                var (sim, sc) = score(info, r, year)
                sc -= pos * 0.004 + qi * 0.003
                seen[r.id] = Triple(r, sim, sc)
                if (sc > bestSc) { bestHit = r; bestSim = sim; bestSc = sc }
            }
            if (bestSim >= GOOD) break
        }
        if (bestSim < GOOD && altTitles != null && seen.isNotEmpty()) {
            val top = seen.values.sortedByDescending { it.first.popularity / 100 + it.third }.take(4)
            for ((r, _, _) in top) {
                val extra = try { altTitles(r) } catch (e: Exception) { emptyList() }
                val (sim, sc) = score(info, r, year, extra)
                if (sim > bestSim) { bestHit = r; bestSim = sim; bestSc = sc }
                if (bestSim >= GOOD) break
            }
        }
        val ranked = seen.values.sortedByDescending { it.third }.sortedBy { it.first.id != bestHit?.id }
        val cands = ranked.filter { it.second >= 0.35 }.take(5).map { it.first to it.second }
        return if (bestSim < ACCEPT) Result(null, bestSim, cands) else Result(bestHit, bestSim, cands)
    }

    fun sameSeries(a: Info, b: Info) = a.base.isNotEmpty() && b.base.isNotEmpty() && ratio(a.base, b.base) >= 0.86
}
