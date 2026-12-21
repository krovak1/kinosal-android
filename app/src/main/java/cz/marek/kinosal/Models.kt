package cz.marek.kinosal

import org.json.JSONArray
import org.json.JSONObject

// ---------------------------------------------------------------- zdroje a knihovna

data class SmbSource(
    val id: String,
    val name: String,
    val host: String,
    val share: String,
    val path: String = "",
    val user: String = "",
    val password: String = "",
    val domain: String = "",
    val serverName: String = "",          // jméno z mDNS/NetBIOS – podle něj se dohledá změněná IP
    val mac: String = "",                 // MAC adresa serveru pro probuzení (Wake-on-LAN)
) {
    fun display(): String = "smb://" + listOf(host, share, path.trim('/', '\\')).filter { it.isNotEmpty() }.joinToString("/")

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("host", host).put("share", share).put("path", path)
        .put("user", user).put("password", password).put("domain", domain).put("sname", serverName).put("mac", mac)

    companion object {
        fun fromJson(o: JSONObject) = SmbSource(
            id = o.optString("id"), name = o.optString("name"), host = o.optString("host"),
            share = o.optString("share"), path = o.optString("path"), user = o.optString("user"),
            password = o.optString("password"), domain = o.optString("domain"),
            serverName = o.optString("sname"), mac = o.optString("mac"),
        )
    }
}

/** Jeden videosoubor na serveru. Neměnný – změny se dělají přes copy(). */
data class MediaFile(
    val id: Long,
    val sourceId: String,
    val relPath: String,
    val size: Long,
    val mtime: Long,
    val kind: String = "unknown",          // movie | episode | unknown
    val titleGuess: String = "",
    val yearGuess: Int? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val tmdbId: Int? = null,               // u filmu
    val showKey: String? = null,           // u epizody (tmdb:123 / name:xyz)
    val matchState: String = "new",        // new | matched | failed | manual
    val subs: List<String> = emptyList(),
    val added: Long = System.currentTimeMillis(),
    val epTitle: String? = null,           // název dílu z názvu souboru („03 - Pohádka…“)
) {
    val fileName: String get() = relPath.substringAfterLast('/')

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("src", sourceId).put("p", relPath).put("size", size).put("mt", mtime)
        .put("kind", kind).put("tg", titleGuess).put("yg", yearGuess ?: JSONObject.NULL)
        .put("s", season ?: JSONObject.NULL).put("e", episode ?: JSONObject.NULL)
        .put("tmdb", tmdbId ?: JSONObject.NULL).put("show", showKey ?: JSONObject.NULL)
        .put("st", matchState).put("subs", JSONArray(subs)).put("add", added)

    companion object {
        fun fromJson(o: JSONObject) = MediaFile(
            id = o.getLong("id"), sourceId = o.optString("src"), relPath = o.optString("p"),
            size = o.optLong("size"), mtime = o.optLong("mt"), kind = o.optString("kind", "unknown"),
            titleGuess = o.optString("tg"), yearGuess = o.optIntOrNull("yg"),
            season = o.optIntOrNull("s"), episode = o.optIntOrNull("e"),
            tmdbId = o.optIntOrNull("tmdb"), showKey = o.optStringOrNull("show"),
            matchState = o.optString("st", "new"), subs = o.optJSONArray("subs").toStringList(),
            added = o.optLong("add", System.currentTimeMillis()),
            epTitle = o.optStringOrNull("et"),
        )
    }
}

data class Show(val key: String, val tmdbId: Int?, val title: String) {
    fun toJson(): JSONObject = JSONObject().put("key", key).put("tmdb", tmdbId ?: JSONObject.NULL).put("title", title)

    companion object {
        fun fromJson(o: JSONObject) = Show(o.optString("key"), o.optIntOrNull("tmdb"), o.optString("title"))
    }
}

data class Progress(val position: Long, val duration: Long, val watched: Boolean, val updated: Long) {
    val fraction: Float get() = if (watched) 1f else if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 0.99f) else 0f
    val inProgress: Boolean get() = !watched && position > 30_000

    fun toJson(): JSONObject = JSONObject().put("p", position).put("d", duration).put("w", watched).put("u", updated)

    companion object {
        fun fromJson(o: JSONObject) = Progress(o.optLong("p"), o.optLong("d"), o.optBoolean("w"), o.optLong("u"))
    }
}

// ---------------------------------------------------------------- metadata z TMDB

data class PersonRef(val id: Int?, val name: String)

data class CastMember(val id: Int?, val name: String, val character: String, val profilePath: String?)

data class Meta(
    val kind: String,                     // movie | tv
    val id: Int,
    val title: String,
    val originalTitle: String = "",
    val year: String = "",
    val overview: String = "",
    val tagline: String = "",
    val genres: List<String> = emptyList(),
    val runtime: Int = 0,
    val vote: Double = 0.0,
    val posterPath: String? = null,
    val backdropPath: String? = null,
    val cast: List<CastMember> = emptyList(),
    val directors: List<PersonRef> = emptyList(),
    val certification: String = "",
    val networks: List<String> = emptyList(),
    val collectionId: Int = 0,              // kolekce TMDB (Matrix 1–3, Big Man…)
    val collectionName: String = "",
    val collectionPoster: String? = null,
) {
    fun toJson(): JSONObject {
        val c = JSONArray()
        cast.forEach {
            c.put(JSONObject().put("id", it.id ?: JSONObject.NULL).put("name", it.name)
                .put("character", it.character).put("profile_path", it.profilePath ?: JSONObject.NULL))
        }
        val d = JSONArray()
        directors.forEach { d.put(JSONObject().put("id", it.id ?: JSONObject.NULL).put("name", it.name)) }
        return JSONObject().put("kind", kind).put("id", id).put("title", title).put("original_title", originalTitle)
            .put("year", year).put("overview", overview).put("tagline", tagline).put("genres", JSONArray(genres))
            .put("runtime", runtime).put("vote", vote).put("poster_path", posterPath ?: JSONObject.NULL)
            .put("backdrop_path", backdropPath ?: JSONObject.NULL).put("cast", c).put("directors", d)
            .put("certification", certification).put("networks", JSONArray(networks))
            .put("col", if (collectionId > 0) JSONObject().put("id", collectionId).put("name", collectionName)
                .put("poster", collectionPoster ?: JSONObject.NULL) else JSONObject.NULL)
    }

    /** Ruční úpravy mají přednost před TMDB. */
    fun withOverride(o: Override?): Meta {
        if (o == null) return this
        return copy(
            title = o.title ?: title, originalTitle = o.originalTitle ?: originalTitle,
            year = o.year ?: year, genres = o.genres ?: genres, vote = o.vote ?: vote,
            tagline = o.tagline ?: tagline, overview = o.overview ?: overview,
        )
    }

    companion object {
        fun fromJson(o: JSONObject): Meta {
            val cast = mutableListOf<CastMember>()
            o.optJSONArray("cast")?.let { a ->
                for (i in 0 until a.length()) {
                    val x = a.getJSONObject(i)
                    cast += CastMember(x.optIntOrNull("id"), x.optString("name"), x.optString("character"), x.optStringOrNull("profile_path"))
                }
            }
            val dirs = mutableListOf<PersonRef>()
            o.optJSONArray("directors")?.let { a ->
                for (i in 0 until a.length()) {
                    val x = a.getJSONObject(i)
                    dirs += PersonRef(x.optIntOrNull("id"), x.optString("name"))
                }
            }
            return Meta(
                kind = o.optString("kind", "movie"), id = o.optInt("id"), title = o.optString("title"),
                originalTitle = o.optString("original_title"), year = o.optString("year"),
                overview = o.optString("overview"), tagline = o.optString("tagline"),
                genres = o.optJSONArray("genres").toStringList(), runtime = o.optInt("runtime"),
                vote = o.optDouble("vote", 0.0).let { if (it.isNaN()) 0.0 else it },
                posterPath = o.optStringOrNull("poster_path"), backdropPath = o.optStringOrNull("backdrop_path"),
                cast = cast, directors = dirs, certification = o.optString("certification"),
                networks = o.optJSONArray("networks").toStringList(),
                collectionId = o.optJSONObject("col")?.optInt("id") ?: 0,
                collectionName = o.optJSONObject("col")?.optString("name") ?: "",
                collectionPoster = o.optJSONObject("col")?.optStringOrNull("poster"),
            )
        }
    }
}

data class EpisodeMeta(
    val number: Int,
    val name: String,
    val overview: String,
    val stillPath: String?,
    val airDate: String,
    val runtime: Int,
)

data class SeasonMeta(val number: Int, val episodes: List<EpisodeMeta>) {
    fun toJson(): JSONObject {
        val a = JSONArray()
        episodes.forEach {
            a.put(JSONObject().put("n", it.number).put("name", it.name).put("overview", it.overview)
                .put("still", it.stillPath ?: JSONObject.NULL).put("air", it.airDate).put("rt", it.runtime))
        }
        return JSONObject().put("season", number).put("episodes", a)
    }

    companion object {
        fun fromJson(o: JSONObject): SeasonMeta {
            val list = mutableListOf<EpisodeMeta>()
            o.optJSONArray("episodes")?.let { a ->
                for (i in 0 until a.length()) {
                    val x = a.getJSONObject(i)
                    list += EpisodeMeta(x.optInt("n"), x.optString("name"), x.optString("overview"),
                        x.optStringOrNull("still"), x.optString("air"), x.optInt("rt"))
                }
            }
            return SeasonMeta(o.optInt("season"), list)
        }
    }
}

data class Credit(
    val mediaType: String,
    val id: Int,
    val title: String,
    val year: String,
    val role: String,
    val posterPath: String?,
    val vote: Double,
    val votes: Int,
    val popularity: Double,
)

data class PersonMeta(
    val id: Int,
    val name: String,
    val biography: String,
    val birthday: String,
    val deathday: String,
    val placeOfBirth: String,
    val profilePath: String?,
    val knownFor: String,
    val credits: List<Credit>,
    val fetched: Long,
) {
    fun toJson(): JSONObject {
        val a = JSONArray()
        credits.forEach {
            a.put(JSONObject().put("mt", it.mediaType).put("id", it.id).put("title", it.title).put("year", it.year)
                .put("role", it.role).put("poster", it.posterPath ?: JSONObject.NULL).put("vote", it.vote)
                .put("votes", it.votes).put("pop", it.popularity))
        }
        return JSONObject().put("id", id).put("name", name).put("bio", biography).put("born", birthday)
            .put("died", deathday).put("place", placeOfBirth).put("profile", profilePath ?: JSONObject.NULL)
            .put("known", knownFor).put("credits", a).put("fetched", fetched)
    }

    companion object {
        fun fromJson(o: JSONObject): PersonMeta {
            val list = mutableListOf<Credit>()
            o.optJSONArray("credits")?.let { a ->
                for (i in 0 until a.length()) {
                    val x = a.getJSONObject(i)
                    list += Credit(x.optString("mt"), x.optInt("id"), x.optString("title"), x.optString("year"),
                        x.optString("role"), x.optStringOrNull("poster"), x.optDouble("vote", 0.0),
                        x.optInt("votes"), x.optDouble("pop", 0.0))
                }
            }
            return PersonMeta(o.optInt("id"), o.optString("name"), o.optString("bio"), o.optString("born"),
                o.optString("died"), o.optString("place"), o.optStringOrNull("profile"), o.optString("known"),
                list, o.optLong("fetched"))
        }
    }
}

/** Ruční úprava metadat (null = beze změny). */
data class Override(
    val title: String? = null,
    val originalTitle: String? = null,
    val year: String? = null,
    val genres: List<String>? = null,
    val vote: Double? = null,
    val tagline: String? = null,
    val overview: String? = null,
    val episodeName: String? = null,
    val episodeOverview: String? = null,
) {
    val isEmpty: Boolean
        get() = listOf(title, originalTitle, year, genres, vote, tagline, overview, episodeName, episodeOverview).all { it == null }

    fun toJson(): JSONObject {
        val o = JSONObject()
        title?.let { o.put("title", it) }
        originalTitle?.let { o.put("original_title", it) }
        year?.let { o.put("year", it) }
        genres?.let { o.put("genres", JSONArray(it)) }
        vote?.let { o.put("vote", it) }
        tagline?.let { o.put("tagline", it) }
        overview?.let { o.put("overview", it) }
        episodeName?.let { o.put("ep_name", it) }
        episodeOverview?.let { o.put("ep_overview", it) }
        return o
    }

    companion object {
        fun fromJson(o: JSONObject) = Override(
            title = o.optStringOrNull("title"), originalTitle = o.optStringOrNull("original_title"),
            year = o.optStringOrNull("year"),
            genres = if (o.has("genres")) o.optJSONArray("genres").toStringList() else null,
            vote = if (o.has("vote")) o.optDouble("vote") else null,
            tagline = o.optStringOrNull("tagline"), overview = o.optStringOrNull("overview"),
            episodeName = o.optStringOrNull("ep_name"), episodeOverview = o.optStringOrNull("ep_overview"),
        )
    }
}

// ---------------------------------------------------------------- položky pro UI

/** Plakát v mřížce / řadě. */
data class PosterItem(
    val type: String,                     // movie | show | resume | tmdb
    val title: String,
    val subtitle: String,
    val image: String?,
    val mediaId: Long? = null,
    val showKey: String? = null,
    val tmdbId: Int? = null,
    val mediaType: String? = null,        // u „tmdb“ položek (další tvorba osoby)
    val progress: Float = 0f,
    val watched: Boolean = false,
    val inProgress: Boolean = false,
    val badge: String = "",
    val year: Int = 0,
    val vote: Double = 0.0,
    val runtime: Int = 0,
    val added: Long = 0,
    val lastWatched: Long = 0,
    val popularity: Double = 0.0,
    val genres: List<String> = emptyList(),
    val original: String = "",
    val position: Long = 0,
    val collectionId: Int = 0,
) {
    val key: String get() = "$type:${mediaId ?: showKey ?: tmdbId}:${mediaType ?: ""}"
}

// ---------------------------------------------------------------- pomocné funkce pro JSON

fun JSONObject.optIntOrNull(name: String): Int? =
    if (!has(name) || isNull(name)) null else optInt(name)

fun JSONObject.optStringOrNull(name: String): String? =
    if (!has(name) || isNull(name)) null else optString(name).ifEmpty { null }

fun JSONArray?.toStringList(): List<String> {
    if (this == null) return emptyList()
    val out = ArrayList<String>(length())
    for (i in 0 until length()) out += optString(i)
    return out
}

fun fmtTime(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

fun fmtRuntime(min: Int): String = when {
    min <= 0 -> ""
    min >= 60 -> "${min / 60} h ${min % 60} min"
    else -> "$min min"
}

fun fmtSize(bytes: Long): String {
    var v = bytes.toDouble()
    for (u in listOf("B", "kB", "MB", "GB", "TB")) {
        if (v < 1024 || u == "TB") return if (u == "B") "${bytes} B" else "%.1f %s".format(v, u)
        v /= 1024
    }
    return "$bytes B"
}

fun fmtDate(iso: String): String {
    val p = iso.split("-")
    return if (p.size == 3) "${p[2].toIntOrNull() ?: p[2]}. ${p[1].toIntOrNull() ?: p[1]}. ${p[0]}" else iso
}

fun episodeCode(m: MediaFile): String =
    if (m.season == null || m.episode == null) "" else "S%02dE%02d".format(m.season, m.episode)
