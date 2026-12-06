package cz.marek.kinosal

import java.text.Normalizer

/** Rozpoznání filmu / epizody z cesty k souboru (obdoba guessit z desktopové verze). */
object NameParser {
    data class Parsed(
        val kind: String, val title: String, val year: Int?, val season: Int?, val episode: Int?,
        val epTitle: String? = null,
    )

    private val SXE = Regex("(?iu)(?<![a-z0-9])s(\\d{1,2})[ ._-]*e(\\d{1,3})")
    private val NXN = Regex("(?<![0-9])(\\d{1,2})x(\\d{2,3})(?![0-9])")
    private val EP_WORD = Regex("(?iu)(?:^|[ ._\\-])(?:e|ep|epizoda|díl|dil|cast|část|episode)[ ._\\-]?(\\d{1,3})(?=$|[ ._\\-])")
    private val LEADING_NUM = Regex("^(\\d{1,3})(?=[ ._\\-])")
    private val TRAILING_NUM = Regex("(?<![0-9])(\\d{1,3})$")
    private val SEASON_DIR = Regex("(?iu)^(?:season|serie|série|series|řada|rada|sezona|sezóna|s)[ ._\\-]*(\\d{1,2})$")
    private val YEAR = Regex("(?<![0-9x])((?:19|20)\\d{2})(?![0-9]|x\\d)")
    private val BRACKETS = Regex("\\[[^\\]]*]")
    /** Kořenové složky seriálů: „Seriály/Návštěvníci/03.avi“ je díl, i bez S01E03 v názvu. */
    private val SERIES_ROOT = Regex(
        "(?iu)^(seri[aá]l[yie]?|serialy|series|tv|tv[ ._-]?(shows?|series|seri[aá]ly)|po[řr]ady|anime|" +
            "ve[cč]er[nň][ií][cč]ky|kreslen[eé]( seri[aá]ly| pohádky)?|pohádkové seriály)$"
    )
    private val MOVIE_ROOT = Regex("(?iu)^(filmy?|movies?|kino|videa?|video)$")
    private val ANY_NUM = Regex("(?<![0-9])(\\d{1,3})(?![0-9])")
    private val JUNK = Regex(
        "(?iu)(?<![a-z0-9])(2160p|1080p|1080i|720p|576p|480p|4k|uhd|bluray|blu-ray|bdrip|brrip|bdremux|web-?dl|webrip|web|" +
            "hdtv|hdrip|dvdrip|dvd|x264|x265|h\\.?264|h\\.?265|hevc|avc|xvid|divx|aac|ac3|eac3|ddp?5\\.1|dd5\\.1|dts|truehd|" +
            "atmos|hdr10\\+?|hdr|dv|dovi|remux|proper|repack|extended|unrated|limited|cz|sk|en|eng|cze|czech|slovak|dabing|" +
            "dab|titulky|tit|subs?|multi|dual|cesky|česky)(?![a-z0-9]).*"
    )

    fun normalize(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
            .lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()

    private fun clean(s: String): String {
        var t = BRACKETS.replace(s, " ")
        t = t.replace('.', ' ').replace('_', ' ')
        t = JUNK.replace(t, "")
        t = t.replace(Regex("\\(\\s*\\)"), " ").replace(Regex("\\s+"), " ")
        return t.trim(' ', '-', '(', '[', ',', '–')
    }

    private fun stem(name: String): String = if ('.' in name) name.substringBeforeLast('.') else name

    /** Název seriálu ze složek (přeskočí složky typu „Season 01“). */
    private fun showFromFolders(dirs: List<String>): String {
        for (d in dirs.reversed()) {
            if (SEASON_DIR.matches(d.trim())) continue
            val c = clean(YEAR.replace(d, " "))
            if (c.isNotBlank()) return c
        }
        return ""
    }

    /** Verze pravidel – při změně se knihovna přeřadí (jen soubory, kterým se změní typ). */
    const val VERSION = 3

    /** Název dílu: co zbude z názvu souboru po odstranění čísla dílu a názvu seriálu. */
    fun epTitleOf(st: String, show: String): String? {
        var t = st
        SXE.find(t)?.let { t = t.substring(it.range.last + 1) }
            ?: NXN.find(t)?.let { t = t.substring(it.range.last + 1) }
            ?: EP_WORD.find(t)?.let { t = t.substring(it.range.last + 1) }
            ?: LEADING_NUM.find(t)?.let { t = t.substring(it.range.last + 1) }
        t = clean(t)
        // název seriálu na začátku pryč („Arabela 05“ → nic)
        if (show.isNotBlank() && normalize(t).startsWith(normalize(show))) t = clean(t.substring(minOf(t.length, show.length)))
        t = t.replace(TRAILING_NUM, "").trim(' ', '-', '–', '.', ',')
        if (t.length < 2 || normalize(t) == normalize(show)) return null
        return if (t == t.uppercase() && t.any { it.isLetter() }) t.lowercase().replaceFirstChar { it.uppercase() } else t
    }

    /** Číslo dílu z názvu souboru (bez roku, rozlišení apod.). */
    private fun episodeNumber(st: String): Int? {
        EP_WORD.find(st)?.let { return it.groupValues[1].toInt() }
        LEADING_NUM.find(st)?.let { return it.groupValues[1].toInt() }
        val c = clean(YEAR.replace(st, " "))
        TRAILING_NUM.find(c)?.let { return it.groupValues[1].toInt() }
        return ANY_NUM.findAll(c).map { it.groupValues[1].toInt() }.firstOrNull { it in 1..300 }
    }

    /**
     * [siblings] = kolik videí je ve stejné složce (dodá skener); 3+ videí s čísly v názvu = díly seriálu.
     */
    fun parse(relPath: String, siblings: Int = 0): Parsed {
        val p = parseRaw(relPath, siblings)
        if (p.kind != "episode") return p
        val st = stem(relPath.substringAfterLast('/'))
        return p.copy(epTitle = try { epTitleOf(st, p.title) } catch (e: Exception) { null })
    }

    private fun parseRaw(relPath: String, siblings: Int): Parsed {
        val parts = relPath.split('/').filter { it.isNotEmpty() }
        val name = parts.lastOrNull() ?: relPath
        val dirs = parts.dropLast(1)
        val st = stem(name)
        val seasonOf = { d: String -> SEASON_DIR.find(d.trim())?.groupValues?.get(1)?.toIntOrNull() }

        // název seriálu ze složky pod „Seriály/…“ má přednost (diakritika: „Přátelé“ místo „Pratele“)
        val rootShow = dirs.indexOfFirst { SERIES_ROOT.matches(it.trim()) }.takeIf { it >= 0 && it < dirs.size - 1 }
            ?.let { r -> dirs.subList(r + 1, dirs.size).firstOrNull { !SEASON_DIR.matches(it.trim()) } }
            ?.let { clean(YEAR.replace(it, " ")) }.orEmpty()

        // 1) S01E02
        SXE.find(st)?.let { m ->
            val title = rootShow.ifBlank { clean(st.substring(0, m.range.first)) }.ifBlank { showFromFolders(dirs) }
            return Parsed("episode", title.ifBlank { st }, null, m.groupValues[1].toInt(), m.groupValues[2].toInt())
        }
        // 2) 1x02
        NXN.find(st)?.let { m ->
            val title = rootShow.ifBlank { clean(st.substring(0, m.range.first)) }.ifBlank { showFromFolders(dirs) }
            return Parsed("episode", title.ifBlank { st }, null, m.groupValues[1].toInt(), m.groupValues[2].toInt())
        }
        // 2b) soubor pod kořenovou složkou seriálů („Seriály/Název/…/03.avi“)
        val rootIdx = dirs.indexOfFirst { SERIES_ROOT.matches(it.trim()) }
        if (rootIdx >= 0 && rootIdx < dirs.size - 1) {
            val inner = dirs.subList(rootIdx + 1, dirs.size)
            val showName = inner.firstOrNull { !SEASON_DIR.matches(it.trim()) }
                ?.let { clean(YEAR.replace(it, " ")) }.orEmpty()
            if (showName.isNotBlank()) {
                val season = inner.mapNotNull { seasonOf(it) }.lastOrNull() ?: 1
                return Parsed("episode", showName, null, season, episodeNumber(st))
            }
        }
        // 2c) složka s 3+ videi, název souboru má číslo → díly seriálu pojmenovaného podle složky
        // (ne pro soubory s rokem v názvu – „Rocky 2 (1979)“ – ani přímo ve složce typu „Filmy“)
        if (siblings >= 3 && dirs.isNotEmpty() && !YEAR.containsMatchIn(st) && !MOVIE_ROOT.matches(dirs.last().trim())) {
            val ep = EP_WORD.find(st)?.groupValues?.get(1)?.toInt()
                ?: LEADING_NUM.find(st)?.groupValues?.get(1)?.toInt()
                ?: TRAILING_NUM.find(clean(YEAR.replace(st, " ")))?.groupValues?.get(1)?.toInt()
            if (ep != null && ep in 1..300) {
                val lastNonSeason = dirs.indexOfLast { !SEASON_DIR.matches(it.trim()) }
                val showName = if (lastNonSeason >= 0) clean(YEAR.replace(dirs[lastNonSeason], " ")) else ""
                val season = dirs.mapNotNull { seasonOf(it) }.lastOrNull() ?: 1
                if (showName.isNotBlank() && !SERIES_ROOT.matches(showName)) return Parsed("episode", showName, null, season, ep)
            }
        }
        // 3) složka „Season 01“ + číslo dílu v názvu
        val seasonDirIdx = dirs.indexOfLast { SEASON_DIR.matches(it.trim()) }
        if (seasonDirIdx >= 0) {
            val season = SEASON_DIR.find(dirs[seasonDirIdx].trim())!!.groupValues[1].toInt()
            val ep = EP_WORD.find(st)?.groupValues?.get(1)?.toInt()
                ?: LEADING_NUM.find(st)?.groupValues?.get(1)?.toInt()
                ?: TRAILING_NUM.find(clean(st))?.groupValues?.get(1)?.toInt()
            val title = showFromFolders(dirs.subList(0, seasonDirIdx)).ifBlank { clean(st) }
            return Parsed("episode", title, null, season, ep)
        }
        // 4) „Díl 3“ / „E03“ bez řady → 1. řada
        EP_WORD.find(st)?.let { m ->
            val before = clean(st.substring(0, m.range.first))
            val title = before.ifBlank { showFromFolders(dirs) }
            if (title.isNotBlank()) return Parsed("episode", title, null, 1, m.groupValues[1].toInt())
        }

        // 5) „Název 03“ ve složce stejného jména → díl 1. řady
        val parentName = dirs.lastOrNull().orEmpty()
        TRAILING_NUM.find(clean(st))?.let { m ->
            val n = m.groupValues[1].toInt()
            val before = clean(clean(st).substring(0, m.range.first))
            if (n in 1..199 && before.isNotBlank() && parentName.isNotBlank() &&
                NameParser.normalize(before) == NameParser.normalize(clean(YEAR.replace(parentName, " ")))
            ) return Parsed("episode", clean(parentName), null, 1, n)
        }

        // 6) film
        val years = YEAR.findAll(st).toList().filter { it.range.first > 0 }
        val y = years.lastOrNull()
        var year = y?.groupValues?.get(1)?.toInt()
        var title = clean(if (y != null) st.substring(0, y.range.first) else st)
        val parent = dirs.lastOrNull().orEmpty()
        val generic = title.length < 2 || normalize(title) in setOf("movie", "film", "video", "main", "feature")
        if (generic || (year == null && YEAR.containsMatchIn(parent))) {
            val py = YEAR.findAll(parent).toList().filter { it.range.first > 0 }.lastOrNull()
            val pt = clean(if (py != null) parent.substring(0, py.range.first) else parent)
            if (pt.isNotBlank() && (generic || normalize(pt).startsWith(normalize(title).take(4)))) {
                title = pt
                if (year == null) year = py?.groupValues?.get(1)?.toInt()
            }
        }
        return Parsed("movie", title.ifBlank { st }, year, null, null)
    }
}
