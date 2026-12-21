package cz.marek.kinosal

import java.text.Collator
import java.util.Locale

/** Převod knihovny na položky pro UI (obdoba library.py z desktopové verze). */
class Library(private val store: Store) {

    // ------------------------------------------------------------ klíče ručních úprav
    fun movieKey(m: MediaFile): String = if (m.tmdbId != null) "movie:${m.tmdbId}" else "file:${m.id}"
    fun showOverrideKey(showKey: String): String = "show:$showKey"

    fun fileTitle(m: MediaFile): String = m.titleGuess.ifBlank { m.fileName.substringBeforeLast('.') }

    /** Záložní název dílu, když ho TMDB nemá: z názvu souboru, jinak název seriálu. */
    fun episodeFileTitle(m: MediaFile): String = m.epTitle?.takeIf { it.isNotBlank() } ?: fileTitle(m)

    // ------------------------------------------------------------ metadata s ručními úpravami
    fun movieBase(m: MediaFile): Meta? = store.movieMeta(m.tmdbId)

    fun movieInfo(m: MediaFile): Meta {
        val base = movieBase(m) ?: Meta(kind = "movie", id = 0, title = fileTitle(m), year = m.yearGuess?.toString() ?: "")
        return base.withOverride(store.override(movieKey(m)))
    }

    fun showBase(s: Show): Meta? = store.tvMeta(s.tmdbId)

    fun showInfo(s: Show): Meta {
        val base = showBase(s) ?: Meta(kind = "tv", id = 0, title = s.title)
        return base.withOverride(store.override(showOverrideKey(s.key)))
    }

    fun episodeBase(s: Show?, m: MediaFile): EpisodeMeta? {
        val tv = s?.tmdbId ?: return null
        val season = m.season ?: return null
        return store.seasonMeta(tv, season)?.episodes?.firstOrNull { it.number == m.episode }
    }

    fun episodeInfo(s: Show?, m: MediaFile): EpisodeMeta {
        val base = episodeBase(s, m) ?: EpisodeMeta(m.episode ?: 0, "", "", null, "", 0)
        val o = store.override("ep:${m.id}")
        return base.copy(name = o?.episodeName ?: base.name, overview = o?.episodeOverview ?: base.overview)
    }

    /** Titulek pro přehrávač: „Seriál – S01E02 – Název dílu“. */
    fun mediaTitle(m: MediaFile): Pair<String, String> {
        if (m.kind == "episode" && m.showKey != null) {
            val s = store.show(m.showKey)
            val title = s?.let { showInfo(it).title } ?: fileTitle(m)
            val e = episodeInfo(s, m)
            return title to listOf(episodeCode(m), e.name.ifBlank { m.epTitle.orEmpty() }).filter { it.isNotBlank() }.joinToString(" – ")
        }
        val info = movieInfo(m)
        return info.title to info.year
    }

    // ------------------------------------------------------------ položky
    fun movieItem(m: MediaFile, prog: Progress?): PosterItem {
        val info = movieInfo(m)
        val sub = listOf(info.year, if (info.vote > 0) "★ %.1f".format(info.vote) else "").filter { it.isNotBlank() }.joinToString(" · ")
        return PosterItem(
            type = "movie", title = info.title, subtitle = sub, image = info.posterPath, mediaId = m.id,
            tmdbId = m.tmdbId, progress = prog?.fraction?.takeIf { it < 1f } ?: 0f, watched = prog?.watched == true,
            inProgress = prog?.inProgress == true, year = info.year.toIntOrNull() ?: 0, vote = info.vote,
            runtime = info.runtime, added = m.added, lastWatched = prog?.updated ?: 0, genres = info.genres,
            original = info.originalTitle, collectionId = info.collectionId,
        )
    }

    /** Jeden film = jedna položka (více verzí téhož filmu se sloučí). */
    fun movies(): List<PosterItem> {
        val prog = store.allProgress()
        val seen = HashSet<String>()
        val out = ArrayList<PosterItem>()
        for (m in store.allMedia().filter { it.kind == "movie" }.sortedBy { it.added }) {
            val k = m.tmdbId?.toString() ?: "f${m.id}"
            if (!seen.add(k)) continue
            out += movieItem(m, prog[m.id])
        }
        return out
    }

    fun showItem(s: Show, eps: List<MediaFile>, prog: Map<Long, Progress>): PosterItem {
        val info = showInfo(s)
        val n = eps.size
        val w = eps.count { prog[it.id]?.watched == true }
        val inProg = eps.any { prog[it.id]?.inProgress == true } || (w in 1 until n)
        val sub = listOf(info.year, "$n dílů").filter { it.isNotBlank() }.joinToString(" · ")
        return PosterItem(
            type = "show", title = info.title, subtitle = sub, image = info.posterPath, showKey = s.key,
            tmdbId = s.tmdbId, watched = n > 0 && w == n, inProgress = inProg,
            badge = if (w in 1 until n) "${n - w}" else "", year = info.year.toIntOrNull() ?: 0,
            vote = info.vote, runtime = info.runtime * n, added = eps.maxOfOrNull { it.added } ?: 0,
            lastWatched = eps.maxOfOrNull { prog[it.id]?.updated ?: 0 } ?: 0, genres = info.genres,
            original = info.originalTitle,
        )
    }

    fun shows(): List<PosterItem> {
        val prog = store.allProgress()
        val byShow = store.allMedia().filter { it.showKey != null }.groupBy { it.showKey!! }
        return store.shows().mapNotNull { s -> byShow[s.key]?.let { showItem(s, it, prog) } }
    }

    /** Kolekce s aspoň dvěma filmy v knihovně. */
    fun collections(movies: List<PosterItem> = movies()): List<PosterItem> {
        val names = HashMap<Int, Pair<String, String?>>()
        store.allMedia().filter { it.kind == "movie" && it.tmdbId != null }.distinctBy { it.tmdbId }.forEach { m ->
            store.movieMeta(m.tmdbId)?.takeIf { it.collectionId > 0 }?.let { names[it.collectionId] = it.collectionName to it.collectionPoster }
        }
        return movies.filter { it.collectionId > 0 }.groupBy { it.collectionId }.filter { it.value.size >= 2 }
            .map { (cid, list) ->
                val (name, poster) = names[cid] ?: ("" to null)
                PosterItem(type = "collection", title = name.ifBlank { list.first().title }, subtitle = "${list.size} filmů",
                    image = poster ?: list.minByOrNull { it.year }?.image, tmdbId = cid, collectionId = cid,
                    added = list.maxOf { it.added }, watched = list.all { it.watched })
            }.sortedByDescending { it.added }
    }

    fun unmatched(): List<PosterItem> {
        val prog = store.allProgress()
        val out = ArrayList<PosterItem>()
        store.allMedia().filter { it.kind == "movie" && it.tmdbId == null && it.matchState != "new" }.forEach {
            val sg = store.metaRaw("sugg:${it.id}")?.optJSONArray("list")?.optJSONObject(0)
            val hint = sg?.let { o -> "Možná: ${o.optString("title")}" + o.optString("year").let { y -> if (y.isNotBlank()) " ($y)" else "" } + " · " } ?: ""
            out += movieItem(it, prog[it.id]).copy(subtitle = hint + it.fileName)
        }
        val byShow = store.allMedia().filter { it.showKey != null }.groupBy { it.showKey!! }
        store.shows().filter { it.tmdbId == null }.forEach { s ->
            byShow[s.key]?.let { out += showItem(s, it, prog).copy(subtitle = "seriál · ${it.size} souborů") }
        }
        return out
    }

    fun continueWatching(): List<PosterItem> {
        val prog = store.allProgress()
        return prog.filter { it.value.inProgress }.entries.sortedByDescending { it.value.updated }.take(30)
            .mapNotNull { (id, p) ->
                val m = store.media(id) ?: return@mapNotNull null
                val left = p.duration - p.position
                val remain = if (left > 0) "zbývá ${fmtTime(left)}" else ""
                if (m.kind == "episode" && m.showKey != null) {
                    val s = store.show(m.showKey)
                    val info = s?.let { showInfo(it) }
                    PosterItem("resume", info?.title ?: fileTitle(m),
                        listOf(episodeCode(m), remain).filter { it.isNotBlank() }.joinToString(" · "),
                        info?.posterPath, mediaId = m.id, showKey = m.showKey, progress = p.fraction, position = p.position)
                } else {
                    val info = movieInfo(m)
                    PosterItem("resume", info.title, remain, info.posterPath, mediaId = m.id, tmdbId = m.tmdbId,
                        progress = p.fraction, position = p.position)
                }
            }
    }

    /** Další nezhlédnutý díl u seriálů, které se sledují. */
    fun nextUp(): List<PosterItem> {
        val prog = store.allProgress()
        val busy = continueWatching().mapNotNull { it.showKey }.toSet()
        val out = ArrayList<PosterItem>()
        val byShow = store.allMedia().filter { it.showKey != null }.groupBy { it.showKey!! }
        val recent = byShow.entries.mapNotNull { (k, eps) ->
            val last = eps.maxOfOrNull { prog[it.id]?.updated ?: 0 } ?: 0
            if (last == 0L) null else Triple(k, eps, last)
        }.sortedByDescending { it.third }.take(20)
        for ((k, _, _) in recent) {
            if (k in busy) continue
            val eps = store.episodes(k)
            val lastWatched = eps.indexOfLast { prog[it.id]?.watched == true }
            if (lastWatched < 0 || lastWatched + 1 >= eps.size) continue
            val e = eps[lastWatched + 1]
            val s = store.show(k) ?: continue
            val info = showInfo(s)
            val em = episodeInfo(s, e)
            out += PosterItem("resume", info.title, listOf(episodeCode(e), em.name).filter { it.isNotBlank() }.joinToString(" · "),
                info.posterPath, mediaId = e.id, showKey = k, position = 0)
        }
        return out
    }

    // ------------------------------------------------------------ osoby
    private fun roleIn(meta: Meta, id: Int?, name: String): String? {
        val nn = NameParser.normalize(name)
        val roles = ArrayList<String>()
        meta.cast.firstOrNull { (id != null && it.id == id) || ((it.id == null || id == null) && NameParser.normalize(it.name) == nn) }
            ?.let { roles += if (it.character.isNotBlank()) "jako ${it.character}" else "herec" }
        meta.directors.firstOrNull { (id != null && it.id == id) || ((it.id == null || id == null) && NameParser.normalize(it.name) == nn) }
            ?.let { roles += if (meta.kind == "movie") "režie" else "tvůrce" }
        return roles.joinToString(", ").ifEmpty { null }
    }

    /** Tituly v knihovně, kde osoba hraje nebo je režisér/tvůrce. Vrací položky + klíče (typ, tmdbId). */
    fun personLibrary(id: Int?, name: String): Pair<List<PosterItem>, Set<String>> {
        val out = ArrayList<PosterItem>()
        val keys = HashSet<String>()
        for (it in movies()) {
            val m = store.media(it.mediaId) ?: continue
            val meta = movieBase(m)?.withOverride(store.override(movieKey(m))) ?: continue
            val role = roleIn(meta, id, name) ?: continue
            out += it.copy(subtitle = listOf(it.year.takeIf { y -> y > 0 }?.toString() ?: "", role).filter { s -> s.isNotBlank() }.joinToString(" · "))
            m.tmdbId?.let { t -> keys += "movie:$t" }
        }
        for (it in shows()) {
            val s = store.show(it.showKey) ?: continue
            val meta = showBase(s)?.withOverride(store.override(showOverrideKey(s.key))) ?: continue
            val role = roleIn(meta, id, name) ?: continue
            out += it.copy(subtitle = listOf(it.year.takeIf { y -> y > 0 }?.toString() ?: "", role).filter { x -> x.isNotBlank() }.joinToString(" · "))
            s.tmdbId?.let { t -> keys += "tv:$t" }
        }
        return out to keys
    }

    // ------------------------------------------------------------ řazení a filtry
    companion object {
        val SORTS = listOf(
            Triple("Naposledy přidané", "added", true),
            Triple("Název A–Z", "title", false),
            Triple("Název Z–A", "title", true),
            Triple("Rok – nejnovější", "year", true),
            Triple("Rok – nejstarší", "year", false),
            Triple("Hodnocení", "vote", true),
            Triple("Délka", "runtime", true),
            Triple("Naposledy sledované", "lastWatched", true),
        )
        val FILTERS = listOf("Vše", "Nezhlédnuté", "Rozkoukané", "Zhlédnuté", "Rozpoznané", "Nerozpoznané")

        private val collator: Collator = Collator.getInstance(Locale("cs", "CZ")).apply { strength = Collator.SECONDARY }

        fun sort(items: List<PosterItem>, key: String, desc: Boolean): List<PosterItem> = when (key) {
            "title" -> {
                val c = collator.clone() as Collator      // Collator není bezpečný pro více vláken
                items.sortedWith { a, b -> c.compare(a.title, b.title) }.let { if (desc) it.reversed() else it }
            }
            "year" -> {
                val has = items.filter { it.year > 0 }
                (if (desc) has.sortedByDescending { it.year } else has.sortedBy { it.year }) + items.filter { it.year <= 0 }
            }
            "vote" -> items.sortedByDescending { it.vote }
            "runtime" -> items.sortedByDescending { it.runtime }
            "lastWatched" -> items.sortedByDescending { it.lastWatched }
            "popularity" -> items.sortedByDescending { it.popularity }
            else -> items.sortedByDescending { it.added }
        }

        fun filter(items: List<PosterItem>, state: Int, genre: String?, query: String, collection: Int = 0): List<PosterItem> {
            var r = items
            if (collection > 0) r = r.filter { it.collectionId == collection }.sortedBy { if (it.year > 0) it.year else 9999 }
            when (state) {
                1 -> r = r.filter { !it.watched }
                2 -> r = r.filter { it.inProgress }
                3 -> r = r.filter { it.watched }
                4 -> r = r.filter { it.tmdbId != null }        // spárované s TMDB
                5 -> r = r.filter { it.tmdbId == null }        // bez metadat – k opravě shody
            }
            if (!genre.isNullOrEmpty()) r = r.filter { genre in it.genres }
            if (query.isNotBlank()) {
                val q = NameParser.normalize(query)
                r = r.filter { NameParser.normalize(it.title).contains(q) || NameParser.normalize(it.original).contains(q) }
            }
            return r
        }
    }
}
