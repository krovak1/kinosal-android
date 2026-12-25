package cz.marek.kinosal

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class TmdbException(msg: String) : IOException(msg)

/** The Movie Database – klíč v3 (API Key) i v4 (Read Access Token). */
class Tmdb(key: String, private val language: String = "cs-CZ", private val fallback: String = "en-US") {
    private val key = key.trim()
    val ok: Boolean get() = key.isNotEmpty()
    private var last = 0L

    data class SearchHit(
        val kind: String, val id: Int, val title: String, val original: String,
        val year: String, val posterPath: String?, val overview: String, val popularity: Double,
    )

    companion object {
        private const val API = "https://api.themoviedb.org/3"
        val http: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()

        fun img(path: String?, size: String = "w342"): String? =
            if (path.isNullOrBlank()) null else "https://image.tmdb.org/t/p/$size$path"
    }

    /** true = nebrat uložené odpovědi z NASu („Znovu stáhnout metadata“). */
    @Volatile var refresh = false

    private fun get(path: String, params: Map<String, String> = emptyMap()): JSONObject? {
        val shared = Nas.cacheable(path)
        if (shared && !refresh) Nas.tmdbGet(path, params)?.let { return it }   // společná databáze na NASu
        val d = getNet(path, params)
        if (shared && d != null) Nas.tmdbPut(path, params, JSONObject(d.toString()))
        return d
    }

    private fun getNet(path: String, params: Map<String, String>): JSONObject? {
        if (!ok) throw TmdbException("Chybí TMDB klíč (Nastavení → TMDB)")
        val b = "$API$path".toHttpUrl().newBuilder()
        params.forEach { (k, v) -> b.addQueryParameter(k, v) }
        if (key.length <= 40) b.addQueryParameter("api_key", key)
        val rb = Request.Builder().url(b.build()).header("Accept", "application/json")
        if (key.length > 40) rb.header("Authorization", "Bearer $key")
        for (attempt in 0 until 4) {
            synchronized(this) {                       // šetrně: max ~30 dotazů/s
                val wait = 34 - (System.currentTimeMillis() - last)
                if (wait > 0) Thread.sleep(wait)
                last = System.currentTimeMillis()
            }
            val r = http.newCall(rb.build()).execute()
            try {
                val code = r.code
                if (code == 429) {
                    Thread.sleep(2000)
                    continue
                }
                if (code == 401) throw TmdbException("Neplatný TMDB klíč")
                if (code == 404) return null
                if (!r.isSuccessful) throw TmdbException("TMDB HTTP $code")
                return JSONObject(r.body?.string() ?: "{}")
            } finally {
                r.close()
            }
        }
        throw TmdbException("TMDB nestíhá (429)")
    }

    fun verify(): Boolean = get("/configuration") != null

    // ------------------------------------------------------------ hledání
    private fun hits(o: JSONObject?, kindOverride: String?): List<SearchHit> {
        val a = o?.optJSONArray("results") ?: return emptyList()
        val out = ArrayList<SearchHit>()
        for (i in 0 until a.length()) {
            val r = a.getJSONObject(i)
            val kind = kindOverride ?: r.optString("media_type")
            if (kind != "movie" && kind != "tv") continue
            out += SearchHit(
                kind = kind, id = r.optInt("id"),
                title = r.optString("title").ifEmpty { r.optString("name") },
                original = r.optString("original_title").ifEmpty { r.optString("original_name") },
                year = r.optString("release_date").ifEmpty { r.optString("first_air_date") }.take(4),
                posterPath = r.optStringOrNull("poster_path"), overview = r.optString("overview"),
                popularity = r.optDouble("popularity", 0.0),
            )
        }
        return out
    }

    fun searchMovie(title: String, year: Int?): List<SearchHit> {
        val p = mutableMapOf("query" to title, "language" to language, "include_adult" to "false")
        if (year != null) p["year"] = year.toString()
        var res = hits(get("/search/movie", p), "movie")
        if (res.isEmpty() && year != null) {
            p.remove("year")
            p["primary_release_year"] = year.toString()
            res = hits(get("/search/movie", p), "movie")
        }
        return res
    }

    fun searchTv(title: String, year: Int?): List<SearchHit> {
        val p = mutableMapOf("query" to title, "language" to language)
        if (year != null) p["first_air_date_year"] = year.toString()
        var res = hits(get("/search/tv", p), "tv")
        if (res.isEmpty() && year != null) {
            p.remove("first_air_date_year")
            res = hits(get("/search/tv", p), "tv")
        }
        return res
    }

    /** Názvy ve všech jazycích (slovenský, anglický…) + alternativní – pro rozpoznání. */
    fun otherTitles(kind: String, id: Int): List<String> {
        val d = get("/${if (kind == "movie") "movie" else "tv"}/$id", mapOf("append_to_response" to "translations,alternative_titles"))
            ?: return emptyList()
        val out = LinkedHashSet<String>()
        d.optJSONObject("translations")?.optJSONArray("translations")?.let { a ->
            for (i in 0 until a.length()) {
                val data = a.getJSONObject(i).optJSONObject("data") ?: continue
                val n = data.optString("title").ifEmpty { data.optString("name") }
                if (n.isNotBlank()) out += n
            }
        }
        d.optJSONObject("alternative_titles")?.let { alt ->
            for (key in listOf("titles", "results")) alt.optJSONArray(key)?.let { a ->
                for (i in 0 until a.length()) a.getJSONObject(i).optString("title").takeIf { it.isNotBlank() }?.let { out += it }
            }
        }
        return out.toList()
    }

    /** Id kolekce, do které film patří (nebo null). */
    fun collectionId(movieId: Int): Int? =
        get("/movie/$movieId", mapOf("language" to language))?.optJSONObject("belongs_to_collection")
            ?.optInt("id")?.takeIf { it > 0 }

    /** Díly kolekce seřazené podle premiéry. */
    fun collectionParts(collectionId: Int): List<SearchHit> {
        val d = get("/collection/$collectionId", mapOf("language" to language)) ?: return emptyList()
        val a = d.optJSONArray("parts") ?: return emptyList()
        val out = ArrayList<Pair<String, SearchHit>>()
        for (i in 0 until a.length()) {
            val r = a.getJSONObject(i)
            val date = r.optString("release_date")
            if (date.isBlank()) continue
            out += date to SearchHit("movie", r.optInt("id"), r.optString("title"), r.optString("original_title"),
                date.take(4), r.optStringOrNull("poster_path"), r.optString("overview"), r.optDouble("popularity", 0.0))
        }
        return out.sortedBy { it.first }.map { it.second }
    }

    /** Nejlepší shoda: přesný název, rok, oblíbenost, pořadí. */
    fun pick(results: List<SearchHit>, title: String, year: Int?): SearchHit? {
        if (results.isEmpty()) return null
        val nt = NameParser.normalize(title)
        val top = results.take(8)
        return top.maxByOrNull { r ->
            var sc = 0.0
            if (NameParser.normalize(r.title) == nt || NameParser.normalize(r.original) == nt) sc += 50
            val ry = r.year.toIntOrNull()
            if (year != null && ry != null) {
                val d = kotlin.math.abs(ry - year)
                sc += if (d == 0) 40.0 else if (d == 1) 15.0 else -20.0
            }
            sc += minOf(r.popularity, 100.0) / 10
            sc -= top.indexOf(r) * 2
            sc
        }
    }

    // ------------------------------------------------------------ detaily
    private fun fillFallback(d: JSONObject, path: String, keys: List<String> = listOf("overview", "tagline")) {
        if (language == fallback) return
        if (keys.all { d.optString(it).isNotEmpty() }) return
        val fb = get(path, mapOf("language" to fallback)) ?: return
        keys.forEach { k -> if (d.optString(k).isEmpty() && fb.optString(k).isNotEmpty()) d.put(k, fb.optString(k)) }
    }

    fun movie(id: Int): Meta? {
        val d = get("/movie/$id", mapOf("language" to language, "append_to_response" to "credits,release_dates")) ?: return null
        fillFallback(d, "/movie/$id")
        return slim(d, "movie")
    }

    fun tv(id: Int): Meta? {
        val d = get("/tv/$id", mapOf("language" to language, "append_to_response" to "aggregate_credits")) ?: return null
        fillFallback(d, "/tv/$id")
        return slim(d, "tv")
    }

    fun season(tvId: Int, season: Int): SeasonMeta? {
        val d = get("/tv/$tvId/season/$season", mapOf("language" to language)) ?: return null
        val eps = d.optJSONArray("episodes") ?: JSONArray()
        var fb: Map<Int, JSONObject> = emptyMap()
        var needFb = false
        for (i in 0 until eps.length()) {
            val e = eps.getJSONObject(i)
            if (e.optString("overview").isEmpty() || e.optString("name").isEmpty()) needFb = true
        }
        if (needFb && language != fallback) {
            val f = get("/tv/$tvId/season/$season", mapOf("language" to fallback))
            val fa = f?.optJSONArray("episodes")
            if (fa != null) fb = (0 until fa.length()).map { fa.getJSONObject(it) }.associateBy { it.optInt("episode_number") }
        }
        val list = (0 until eps.length()).map { i ->
            val e = eps.getJSONObject(i)
            val n = e.optInt("episode_number")
            val f = fb[n]
            EpisodeMeta(
                number = n,
                name = e.optString("name").ifEmpty { f?.optString("name") ?: "" },
                overview = e.optString("overview").ifEmpty { f?.optString("overview") ?: "" },
                stillPath = e.optStringOrNull("still_path"),
                airDate = e.optString("air_date"),
                runtime = e.optInt("runtime"),
            )
        }
        return SeasonMeta(d.optInt("season_number", season), list)
    }

    private fun slim(d: JSONObject, kind: String): Meta {
        val credits = d.optJSONObject("credits") ?: d.optJSONObject("aggregate_credits") ?: JSONObject()
        val cast = ArrayList<CastMember>()
        credits.optJSONArray("cast")?.let { a ->
            for (i in 0 until minOf(a.length(), 20)) {
                val c = a.getJSONObject(i)
                var role = c.optString("character")
                if (role.isEmpty()) role = c.optJSONArray("roles")?.optJSONObject(0)?.optString("character") ?: ""
                cast += CastMember(c.optInt("id"), c.optString("name"), role, c.optStringOrNull("profile_path"))
            }
        }
        val people = ArrayList<PersonRef>()
        if (kind == "tv") {
            d.optJSONArray("created_by")?.let { a ->
                for (i in 0 until a.length()) people += PersonRef(a.getJSONObject(i).optInt("id"), a.getJSONObject(i).optString("name"))
            }
        } else {
            credits.optJSONArray("crew")?.let { a ->
                for (i in 0 until a.length()) {
                    val c = a.getJSONObject(i)
                    if (c.optString("job") == "Director" && people.none { it.id == c.optInt("id") }) {
                        people += PersonRef(c.optInt("id"), c.optString("name"))
                    }
                }
            }
        }
        var cert = ""
        d.optJSONObject("release_dates")?.optJSONArray("results")?.let { a ->
            for (cc in listOf("CZ", "US")) {
                for (i in 0 until a.length()) {
                    val r = a.getJSONObject(i)
                    if (r.optString("iso_3166_1") != cc) continue
                    val rd = r.optJSONArray("release_dates") ?: continue
                    for (j in 0 until rd.length()) {
                        val c = rd.getJSONObject(j).optString("certification")
                        if (c.isNotEmpty() && cert.isEmpty()) cert = c
                    }
                }
                if (cert.isNotEmpty()) break
            }
        }
        val genres = ArrayList<String>()
        d.optJSONArray("genres")?.let { a -> for (i in 0 until a.length()) genres += a.getJSONObject(i).optString("name") }
        val networks = ArrayList<String>()
        d.optJSONArray("networks")?.let { a -> for (i in 0 until a.length()) networks += a.getJSONObject(i).optString("name") }
        var runtime = d.optInt("runtime")
        if (runtime == 0) runtime = d.optJSONArray("episode_run_time")?.optInt(0) ?: 0
        val vote = d.optDouble("vote_average", 0.0)
        return Meta(
            kind = kind, id = d.optInt("id"),
            title = d.optString("title").ifEmpty { d.optString("name") },
            originalTitle = d.optString("original_title").ifEmpty { d.optString("original_name") },
            year = d.optString("release_date").ifEmpty { d.optString("first_air_date") }.take(4),
            overview = d.optString("overview"), tagline = d.optString("tagline"), genres = genres,
            runtime = runtime, vote = if (vote.isNaN()) 0.0 else vote,
            posterPath = d.optStringOrNull("poster_path"), backdropPath = d.optStringOrNull("backdrop_path"),
            cast = cast, directors = people, certification = cert, networks = networks,
            collectionId = d.optJSONObject("belongs_to_collection")?.optInt("id") ?: 0,
            collectionName = d.optJSONObject("belongs_to_collection")?.optString("name") ?: "",
            collectionPoster = d.optJSONObject("belongs_to_collection")?.optStringOrNull("poster_path"),
        )
    }

    // ------------------------------------------------------------ osoby
    fun searchPerson(name: String): Int? =
        get("/search/person", mapOf("query" to name, "language" to language))
            ?.optJSONArray("results")?.optJSONObject(0)?.optInt("id")

    fun person(id: Int): PersonMeta? {
        val d = get("/person/$id", mapOf("language" to language, "append_to_response" to "combined_credits")) ?: return null
        var bio = d.optString("biography")
        if (bio.isEmpty() && language != fallback) bio = get("/person/$id", mapOf("language" to fallback))?.optString("biography") ?: ""
        val credits = ArrayList<Credit>()
        val cc = d.optJSONObject("combined_credits")
        for (arrName in listOf("cast", "crew")) {
            val a = cc?.optJSONArray(arrName) ?: continue
            for (i in 0 until a.length()) {
                val c = a.getJSONObject(i)
                val mt = c.optString("media_type")
                if (mt != "movie" && mt != "tv") continue
                val job = c.optString("job")
                if (arrName == "crew" && job != "Director" && job != "Creator") continue
                val role = c.optString("character").ifEmpty {
                    when (job) { "Director" -> "Režie"; "Creator" -> "Tvůrce"; else -> job }
                }
                credits += Credit(
                    mediaType = mt, id = c.optInt("id"),
                    title = c.optString("title").ifEmpty { c.optString("name") },
                    year = c.optString("release_date").ifEmpty { c.optString("first_air_date") }.take(4),
                    role = role, posterPath = c.optStringOrNull("poster_path"),
                    vote = c.optDouble("vote_average", 0.0).let { if (it.isNaN()) 0.0 else it },
                    votes = c.optInt("vote_count"), popularity = c.optDouble("popularity", 0.0),
                )
            }
        }
        return PersonMeta(
            id = d.optInt("id"), name = d.optString("name"), biography = bio,
            birthday = d.optString("birthday").let { if (it == "null") "" else it },
            deathday = d.optString("deathday").let { if (it == "null") "" else it },
            placeOfBirth = d.optString("place_of_birth").let { if (it == "null") "" else it },
            profilePath = d.optStringOrNull("profile_path"), knownFor = d.optString("known_for_department"),
            credits = credits, fetched = System.currentTimeMillis(),
        )
    }
}
