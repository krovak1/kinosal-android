package cz.marek.kinosal

import org.json.JSONArray
import org.json.JSONObject

/** Nastavitelná karta Domů (stejné řady jako PC verze): pořadí, skrytí, vlastní řady podle žánru. */
object HomeLayout {
    data class Sec(val id: String, val on: Boolean)

    // id, název, výchozí zapnuto
    val SECTIONS = listOf(
        Triple("continue", "Pokračovat ve sledování", true),
        Triple("next", "Další díly", true),
        Triple("new_movies", "Nově přidané filmy", true),
        Triple("new_shows", "Nově přidané seriály", true),
        Triple("collections", "Kolekce", true),
        Triple("top_genres", "Nejčastější žánry (4 řady)", true),
        Triple("recent_watched", "Naposledy sledované", false),
        Triple("top_rated", "Nejlépe hodnocené filmy", false),
        Triple("top_rated_shows", "Nejlépe hodnocené seriály", false),
        Triple("unwatched", "Nezhlédnuté filmy", false),
        Triple("random", "Náhodný výběr", false),
        Triple("unmatched", "Nerozpoznané", true),
    )
    private val NAMES = SECTIONS.associate { it.first to it.second }

    fun name(id: String) = if (id.startsWith("genre:")) "Žánr: ${id.removePrefix("genre:")}" else NAMES[id] ?: id

    fun defaults() = SECTIONS.map { Sec(it.first, it.third) }

    fun load(store: Store): List<Sec> {
        val txt = store.getString("home_layout") ?: return defaults()
        val out = try {
            val a = JSONArray(txt)
            (0 until a.length()).map { a.getJSONObject(it) }.map { Sec(it.optString("id"), it.optBoolean("on", true)) }
                .filter { it.id in NAMES || it.id.startsWith("genre:") }
        } catch (e: Exception) { return defaults() }
        if (out.isEmpty()) return defaults()
        val have = out.map { it.id }.toSet()
        return out + SECTIONS.filter { it.first !in have }.map { Sec(it.first, false) }   // nové typy řad vypnuté na konci
    }

    fun save(store: Store, lay: List<Sec>?) {
        if (lay == null) { store.putString("home_layout", null); return }
        val a = JSONArray()
        lay.forEach { a.put(JSONObject().put("id", it.id).put("on", it.on)) }
        store.putString("home_layout", a.toString())
    }

    /** Řada na Domů: název, položky, přehrát rovnou (pokračování). */
    class Row(val id: String, val title: String, val items: List<PosterItem>, val play: Boolean = false)

    /** Spočítá obsah zapnutých řad (na pozadí). */
    fun build(lib: Library, lay: List<Sec>): List<Row> {
        val movies by lazy { lib.movies() }
        val shows by lazy { lib.shows() }
        val out = ArrayList<Row>()
        for (s in lay.filter { it.on }) {
            when {
                s.id == "continue" -> out += Row(s.id, name(s.id), lib.continueWatching(), play = true)
                s.id == "next" -> out += Row(s.id, name(s.id), lib.nextUp(), play = true)
                s.id == "new_movies" -> out += Row(s.id, name(s.id), movies.filter { it.tmdbId != null }.sortedByDescending { it.added }.take(30))
                s.id == "new_shows" -> out += Row(s.id, name(s.id), shows.filter { it.tmdbId != null }.sortedByDescending { it.added }.take(30))
                s.id == "collections" -> out += Row(s.id, name(s.id), lib.collections(movies))
                s.id == "top_genres" -> {
                    val all = movies + shows
                    all.flatMap { it.genres }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(4)
                        .forEach { (g, _) ->
                            out += Row("top_genres", g, all.filter { g in it.genres }.sortedByDescending { it.vote }.take(30))
                        }
                }
                s.id == "recent_watched" -> out += Row(s.id, name(s.id),
                    (movies + shows).filter { it.lastWatched > 0 }.sortedByDescending { it.lastWatched }.take(30))
                s.id == "top_rated" -> out += Row(s.id, name(s.id), movies.filter { it.vote > 0 }.sortedByDescending { it.vote }.take(30))
                s.id == "top_rated_shows" -> out += Row(s.id, name(s.id), shows.filter { it.vote > 0 }.sortedByDescending { it.vote }.take(30))
                s.id == "unwatched" -> out += Row(s.id, name(s.id),
                    movies.filter { it.tmdbId != null && !it.watched && !it.inProgress }.sortedByDescending { it.added }.take(30))
                s.id == "random" -> out += Row(s.id, name(s.id), movies.filter { it.tmdbId != null }.shuffled().take(20))
                s.id == "unmatched" -> out += Row(s.id, name(s.id), lib.unmatched())
                s.id.startsWith("genre:") -> {
                    val g = s.id.removePrefix("genre:")
                    out += Row(s.id, g, (movies + shows).filter { g in it.genres }.sortedByDescending { it.vote }.take(30))
                }
            }
        }
        return out.filter { it.items.isNotEmpty() }
    }
}
