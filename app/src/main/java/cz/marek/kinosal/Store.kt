package cz.marek.kinosal

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Knihovna uložená v JSON souborech (bez databáze):
 *  - library.json: soubory, seriály, průběh sledování, ruční úpravy
 *  - meta/<klíč>.json: metadata z TMDB (movie_123, tv_55, season_55_1, person_9)
 *  - nastavení a zdroje: SharedPreferences
 * Všechny metody jsou synchronizované – sken běží na pozadí, UI čte zároveň.
 */
class Store(context: Context) {
    private val dir: File = context.filesDir
    private val metaDir = File(dir, "meta").apply { mkdirs() }
    init { Clouds.init(context) }
    val prefs: SharedPreferences = context.getSharedPreferences("kinosal", Context.MODE_PRIVATE)
    private val lock = Any()

    private val media = LinkedHashMap<Long, MediaFile>()
    /** index „zdroj|cesta“ → id (bez něj by sken 19 500 souborů byl kvadratický) */
    private val pathIndex = HashMap<String, Long>()
    private val saveLock = Any()
    private val shows = LinkedHashMap<String, Show>()
    private val progress = HashMap<Long, Progress>()
    private val overrides = HashMap<String, Override>()
    private var nextId = 1L
    @Volatile var dirty = false
        private set

    // cache metadat (klíč → JSON text nebo "" když soubor neexistuje)
    private val metaCache = HashMap<String, String>()
    private val metaParsed = HashMap<String, Any>()

    init {
        load()
    }

    // ============================================================ nastavení
    var tmdbKey: String
        get() = prefs.getString("tmdb_key", "") ?: ""
        set(v) = prefs.edit().putString("tmdb_key", v.trim()).apply()
    var language: String
        get() = prefs.getString("language", "cs-CZ") ?: "cs-CZ"
        set(v) = prefs.edit().putString("language", v).apply()
    var theme: String
        get() = prefs.getString("theme", "dark") ?: "dark"
        set(v) = prefs.edit().putString("theme", v).apply()
    /** Zobrazení knihovny: grid (velké plakáty) | small (malé) | list (seznam) | compact (jen text). */
    var viewMode: String
        get() = prefs.getString("view_mode", "grid") ?: "grid"
        set(v) = prefs.edit().putString("view_mode", v).apply()
    var autoplayNext: Boolean
        get() = prefs.getBoolean("autoplay_next", true)
        set(v) = prefs.edit().putBoolean("autoplay_next", v).apply()
    var minSizeMb: Int
        get() = prefs.getInt("min_size_mb", 30)
        set(v) = prefs.edit().putInt("min_size_mb", v).apply()

    /** Společný průběh sledování s PC verzí (soubor .kinosal-sync.json na serveru). */
    var syncProgress: Boolean
        get() = prefs.getBoolean("sync_progress", true)
        set(v) = prefs.edit().putBoolean("sync_progress", v).apply()
    /** Vyrovnávací paměť přehrávače v sekundách (delší = méně sekání na slabé Wi-Fi). */
    var bufferSec: Int
        get() = prefs.getInt("buffer_sec", 3)
        set(v) = prefs.edit().putInt("buffer_sec", v).apply()
    /** Hardwarové dekódování (vypnout jen při potížích s obrazem na konkrétním zařízení). */
    var hwDecode: Boolean
        get() = prefs.getBoolean("hw_decode", true)
        set(v) = prefs.edit().putBoolean("hw_decode", v).apply()
    /** Obraz: vyplnit celou plochu (ořez) místo celého videa s pruhy. */
    var videoFill: Boolean
        get() = prefs.getBoolean("video_fill", false)
        set(v) = prefs.edit().putBoolean("video_fill", v).apply()
    /** Odpočet před dalším dílem (s). */
    var nextCountdown: Int
        get() = prefs.getInt("next_countdown", 10)
        set(v) = prefs.edit().putInt("next_countdown", v).apply()

    var autoDiscover: Boolean
        get() = prefs.getBoolean("auto_discover", true)
        set(v) = prefs.edit().putBoolean("auto_discover", v).apply()

    /** Zapamatované přihlášení k serveru (klíč = jméno serveru nebo IP). */
    data class Cred(val user: String, val password: String, val domain: String, val guest: Boolean)

    fun cred(server: String): Cred? {
        val raw = prefs.getString("cred:" + server.lowercase(), null) ?: return null
        return try {
            val o = JSONObject(raw)
            Cred(o.optString("u"), o.optString("p"), o.optString("d"), o.optBoolean("g"))
        } catch (e: Exception) {
            null
        }
    }

    fun saveCred(server: String, c: Cred) {
        val o = JSONObject().put("u", c.user).put("p", c.password).put("d", c.domain).put("g", c.guest)
        prefs.edit().putString("cred:" + server.lowercase(), o.toString()).apply()
    }

    fun getInt(key: String, def: Int) = prefs.getInt(key, def)
    fun getString(key: String): String? = prefs.getString(key, null)
    fun putString(key: String, v: String?) = prefs.edit().putString(key, v).apply()
    fun putInt(key: String, v: Int) = prefs.edit().putInt(key, v).apply()

    // ============================================================ zdroje
    fun sources(): List<SmbSource> {
        val raw = prefs.getString("sources", "[]") ?: "[]"
        return try {
            val a = JSONArray(raw)
            (0 until a.length()).map { SmbSource.fromJson(a.getJSONObject(it)) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun source(id: String?): SmbSource? = sources().firstOrNull { it.id == id }

    fun saveSource(s: SmbSource): SmbSource {
        val src = if (s.id.isBlank()) s.copy(id = UUID.randomUUID().toString().replace("-", "").take(10)) else s
        val list = sources().filter { it.id != src.id } + src
        val a = JSONArray()
        list.forEach { a.put(it.toJson()) }
        prefs.edit().putString("sources", a.toString()).apply()
        return src
    }

    fun removeSource(id: String) {
        val a = JSONArray()
        sources().filter { it.id != id }.forEach { a.put(it.toJson()) }
        prefs.edit().putString("sources", a.toString()).apply()
        synchronized(lock) {
            val gone = media.values.filter { it.sourceId == id }.map { it.id }
            gone.forEach { removeMediaLocked(it) }
            cleanupShows()
            dirty = true
        }
    }

    // ============================================================ soubory
    fun allMedia(): List<MediaFile> = synchronized(lock) { media.values.toList() }
    fun media(id: Long?): MediaFile? = if (id == null) null else synchronized(lock) { media[id] }
    fun mediaByPath(sourceId: String, rel: String): MediaFile? =
        synchronized(lock) { pathIndex[pk(sourceId, rel)]?.let { media[it] } }

    fun mediaOf(sourceId: String): List<MediaFile> = synchronized(lock) { media.values.filter { it.sourceId == sourceId } }

    /** Vloží nový soubor nebo aktualizuje velikost/titulky. Vrací true, pokud je nový. */
    private fun pk(sourceId: String, rel: String) = "$sourceId|$rel"

    private fun removeMediaLocked(id: Long) {
        media.remove(id)?.let { pathIndex.remove(pk(it.sourceId, it.relPath)) }
        progress.remove(id)
    }

    fun upsertFile(sourceId: String, rel: String, size: Long, mtime: Long, subs: List<String>): Boolean = synchronized(lock) {
        val old = pathIndex[pk(sourceId, rel)]?.let { media[it] }
        if (old != null) {
            if (old.size != size || old.mtime != mtime || old.subs != subs) {
                media[old.id] = old.copy(size = size, mtime = mtime, subs = subs)
                dirty = true
            }
            false
        } else {
            val id = nextId++
            media[id] = MediaFile(id, sourceId, rel, size, mtime, subs = subs)
            pathIndex[pk(sourceId, rel)] = id
            dirty = true
            true
        }
    }

    fun removeMissing(sourceId: String, keep: Set<String>): Int = synchronized(lock) {
        val gone = media.values.filter { it.sourceId == sourceId && it.relPath !in keep }.map { it.id }
        gone.forEach { removeMediaLocked(it) }
        if (gone.isNotEmpty()) {
            cleanupShows()
            dirty = true
        }
        gone.size
    }

    /** Uloží změnu souboru jen pokud se mezitím nezměnil stav (sken nesmí přepsat ruční opravu). */
    fun updateIfState(id: Long, expectedState: String, fn: (MediaFile) -> MediaFile): Boolean {
        synchronized(lock) {
            val m = media[id] ?: return false
            if (m.matchState != expectedState) return false
            media[id] = fn(m)
            dirty = true
            return true
        }
    }

    fun update(id: Long, fn: (MediaFile) -> MediaFile) = synchronized(lock) {
        media[id]?.let { media[id] = fn(it); dirty = true }
    }

    // ============================================================ seriály
    fun shows(): List<Show> = synchronized(lock) { shows.values.toList() }
    fun show(key: String?): Show? = if (key == null) null else synchronized(lock) { shows[key] }

    fun ensureShow(key: String, tmdbId: Int?, title: String): Show = synchronized(lock) {
        shows.getOrPut(key) { dirty = true; Show(key, tmdbId, title) }
    }

    fun episodes(showKey: String): List<MediaFile> = synchronized(lock) {
        media.values.filter { it.showKey == showKey }
            .sortedWith(compareBy<MediaFile>({ it.season ?: 0 }, { it.episode ?: 0 }, { it.relPath }))
    }

    fun cleanupShows() = synchronized(lock) {
        val used = media.values.mapNotNull { it.showKey }.toSet()
        val gone = shows.keys.filter { it !in used }
        gone.forEach { shows.remove(it); overrides.remove("show:$it") }
        if (gone.isNotEmpty()) dirty = true
    }

    fun assignMovie(ids: List<Long>, tmdbId: Int) = synchronized(lock) {
        ids.forEach { id ->
            media[id]?.let {
                media[id] = it.copy(kind = "movie", tmdbId = tmdbId, showKey = null, season = null,
                    episode = null, matchState = "manual")
            }
        }
        cleanupShows()
        dirty = true
    }

    fun assignShow(ids: List<Long>, tmdbId: Int, title: String): String = synchronized(lock) {
        val key = "tmdb:$tmdbId"
        shows.getOrPut(key) { Show(key, tmdbId, title) }
        ids.forEach { id ->
            media[id]?.let {
                media[id] = it.copy(kind = "episode", tmdbId = null, showKey = key,
                    season = it.season ?: 1, matchState = "manual")
            }
        }
        cleanupShows()
        dirty = true
        key
    }

    fun nextEpisode(id: Long): MediaFile? {
        val m = media(id) ?: return null
        val key = m.showKey ?: return null
        val eps = episodes(key)
        val i = eps.indexOfFirst { it.id == id }
        return if (i >= 0 && i + 1 < eps.size) eps[i + 1] else null
    }

    // ============================================================ průběh sledování
    fun progress(id: Long): Progress? = synchronized(lock) { progress[id] }

    fun setProgress(id: Long, pos: Long, dur: Long, watched: Boolean? = null) = synchronized(lock) {
        val old = progress[id]
        val w = watched ?: (old?.watched ?: false)
        progress[id] = Progress(if (w) 0 else pos, dur, w, System.currentTimeMillis())
        dirty = true
    }

    fun setWatched(ids: Collection<Long>, watched: Boolean) = synchronized(lock) {
        ids.forEach { id ->
            val d = progress[id]?.duration ?: 0
            progress[id] = Progress(0, d, watched, System.currentTimeMillis())
        }
        dirty = true
    }

    /** Převzetí průběhu z jiného zařízení (se zachovaným časem změny). */
    fun putProgress(id: Long, p: Progress) = synchronized(lock) {
        progress[id] = p
        dirty = true
    }

    fun allProgress(): Map<Long, Progress> = synchronized(lock) { HashMap(progress) }

    // ============================================================ ruční úpravy
    fun override(key: String): Override? = synchronized(lock) { overrides[key] }

    fun setOverride(key: String, o: Override?) = synchronized(lock) {
        if (o == null || o.isEmpty) overrides.remove(key) else overrides[key] = o
        dirty = true
    }

    // ============================================================ metadata
    private fun metaFile(key: String) = File(metaDir, key.replace(':', '_').replace('/', '_') + ".json")

    fun metaRaw(key: String): JSONObject? {
        val txt = synchronized(lock) {
            metaCache.getOrPut(key) {
                val f = metaFile(key)
                if (f.exists()) f.readText() else ""
            }
        }
        return if (txt.isEmpty()) null else try { JSONObject(txt) } catch (e: Exception) { null }
    }

    fun hasMeta(key: String): Boolean = metaRaw(key) != null

    fun putMeta(key: String, o: JSONObject) {
        val txt = o.toString()
        synchronized(lock) {
            metaCache[key] = txt
            metaParsed.remove(key)
        }
        try {
            val f = metaFile(key)
            val tmp = File(f.path + ".tmp")
            tmp.writeText(txt)
            if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
        } catch (_: Exception) {
        }
    }

    fun deleteMeta(prefix: String) {
        synchronized(lock) {
            metaCache.keys.filter { it.startsWith(prefix) }.forEach { metaCache.remove(it) }
            metaParsed.keys.filter { it.startsWith(prefix) }.forEach { metaParsed.remove(it) }
        }
        val p = prefix.replace(':', '_')
        metaDir.listFiles()?.filter { it.name.startsWith(p) }?.forEach { it.delete() }
    }

    fun deleteAllMeta() {
        synchronized(lock) {
            metaCache.clear()
            metaParsed.clear()
        }
        metaDir.listFiles()?.filter { !it.name.startsWith("person_") }?.forEach { it.delete() }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> parsed(key: String, parse: (JSONObject) -> T): T? {
        synchronized(lock) { metaParsed[key]?.let { return it as T } }
        val raw = metaRaw(key) ?: return null
        val v = try { parse(raw) } catch (e: Exception) { return null }
        synchronized(lock) { metaParsed[key] = v }
        return v
    }

    fun movieMeta(tmdbId: Int?): Meta? = tmdbId?.let { parsed("movie:$it") { o -> Meta.fromJson(o) } }
    fun tvMeta(tmdbId: Int?): Meta? = tmdbId?.let { parsed("tv:$it") { o -> Meta.fromJson(o) } }
    fun seasonMeta(tvId: Int, season: Int): SeasonMeta? = parsed("season:$tvId:$season") { SeasonMeta.fromJson(it) }
    fun personMeta(id: Int): PersonMeta? = parsed("person:$id") { PersonMeta.fromJson(it) }

    // ============================================================ ukládání
    /**
     * Knihovna se ukládá po řádcích (library.jsonl): hlavička, pak jeden záznam na řádek.
     * Čtení i zápis jdou průběžně – i s 20 000 soubory spotřebují jen pár MB paměti
     * (dřív jeden obří JSON → OutOfMemoryError na telefonu a pád při každém spuštění).
     */
    private fun load() {
        val jl = File(dir, "library.jsonl")
        val legacy = File(dir, "library.json")
        if (jl.exists() && jl.length() > 0) {
            if (!loadLines(jl)) {
                quarantine(jl)
                val bak = File(dir, "library.bak.jsonl")
                if (bak.exists() && bak.length() > 0 && !loadLines(bak)) quarantine(bak)
            }
        } else if (legacy.exists() && legacy.length() > 0) {
            if (loadLegacy(legacy)) {
                dirty = true                 // uložit hned v novém formátu
            }
            quarantine(legacy)               // starý formát už nepoužívat (při chybě by padal pořád)
        }
    }

    private fun clearAllLocked() {
        media.clear(); pathIndex.clear(); shows.clear(); progress.clear(); overrides.clear(); nextId = 1
    }

    private fun quarantine(f: File) {
        try { f.renameTo(File(dir, f.name + ".bad")) } catch (_: Throwable) {}
    }

    private fun putMedia(m: MediaFile) {
        media[m.id] = m
        pathIndex[pk(m.sourceId, m.relPath)] = m.id
        if (m.id >= nextId) nextId = m.id + 1
    }

    /** Řádky: "H {…}", "M {…}", "S {…}", "P <id> {…}", "O <klíč>\t{…}". */
    private fun loadLines(f: File): Boolean = try {
        f.bufferedReader(Charsets.UTF_8).useLines { lines ->
            for (line in lines) {
                if (line.length < 3) continue
                try {
                    when (line[0]) {
                        'H' -> nextId = maxOf(nextId, JSONObject(line.substring(2)).optLong("next", 1))
                        'M' -> putMedia(MediaFile.fromJson(JSONObject(line.substring(2))))
                        'S' -> Show.fromJson(JSONObject(line.substring(2))).let { shows[it.key] = it }
                        'P' -> {
                            val sp = line.indexOf(' ', 2)
                            progress[line.substring(2, sp).toLong()] = Progress.fromJson(JSONObject(line.substring(sp + 1)))
                        }
                        'O' -> {
                            val tab = line.indexOf('\t', 2)
                            overrides[line.substring(2, tab)] = Override.fromJson(JSONObject(line.substring(tab + 1)))
                        }
                    }
                } catch (e: Exception) {
                    // jeden poškozený řádek nesmí shodit celou knihovnu
                }
            }
        }
        true
    } catch (t: Throwable) {        // i OutOfMemoryError
        clearAllLocked()
        false
    }

    /** Starý formát (verze 1.0–1.1): jeden velký JSON. Načte se chráněně a převede. */
    private fun loadLegacy(f: File): Boolean = try {
        val o = JSONObject(f.readText())
        nextId = o.optLong("next", 1)
        o.optJSONArray("media")?.let { a ->
            for (i in 0 until a.length()) {
                try { putMedia(MediaFile.fromJson(a.getJSONObject(i))) } catch (_: Exception) {}
            }
        }
        o.optJSONArray("shows")?.let { a ->
            for (i in 0 until a.length()) {
                try { Show.fromJson(a.getJSONObject(i)).let { shows[it.key] = it } } catch (_: Exception) {}
            }
        }
        o.optJSONObject("progress")?.let { p ->
            p.keys().forEach { k -> try { progress[k.toLong()] = Progress.fromJson(p.getJSONObject(k)) } catch (_: Exception) {} }
        }
        o.optJSONObject("overrides")?.let { p ->
            p.keys().forEach { k -> try { overrides[k] = Override.fromJson(p.getJSONObject(k)) } catch (_: Exception) {} }
        }
        true
    } catch (t: Throwable) {
        clearAllLocked()
        false
    }

    /** Vymaže knihovnu (soubory, seriály, průběh, úpravy) a cache metadat. Zdroje a nastavení zůstanou. */
    fun clearLibrary() {
        synchronized(lock) {
            clearAllLocked()
            metaCache.clear()
            metaParsed.clear()
            dirty = true
        }
        metaDir.listFiles()?.forEach { try { it.delete() } catch (_: Throwable) {} }
        save()
    }

    /** Načte metadata z disku do paměti (na pozadí), aby se seznamy na hlavním vlákně nesekaly. */
    fun warmMeta() {
        val files = metaDir.listFiles() ?: return
        for (file in files) {
            if (!file.name.endsWith(".json")) continue
            val n = file.name.removeSuffix(".json")
            val key = when {
                n.startsWith("movie_") -> "movie:" + n.removePrefix("movie_")
                n.startsWith("tv_") -> "tv:" + n.removePrefix("tv_")
                else -> continue                  // řady a osoby se načtou až při otevření
            }
            if (synchronized(lock) { metaCache.containsKey(key) }) continue
            val txt = try { file.readText() } catch (e: Exception) { continue }
            synchronized(lock) { metaCache.putIfAbsent(key, txt) }
        }
    }

    fun save() {
        synchronized(saveLock) { saveLocked() }        // jen jeden zápis najednou
    }

    private fun saveLocked() {
        // snímek pod zámkem (jen odkazy – záznamy jsou neměnné), zápis už mimo zámek
        val snap = synchronized(lock) {
            if (!dirty) return
            dirty = false
            Snapshot(nextId, media.values.toList(), shows.values.toList(), progress.toMap(), overrides.toMap())
        }
        val f = File(dir, "library.jsonl")
        val tmp = File(dir, "library.jsonl.tmp")
        try {
            java.io.FileOutputStream(tmp).use { fos ->
                val w = java.io.BufferedWriter(java.io.OutputStreamWriter(fos, Charsets.UTF_8), 1 shl 16)
                w.write("H "); w.write(JSONObject().put("next", snap.next).put("v", 2).toString()); w.newLine()
                for (m in snap.media) { w.write("M "); w.write(m.toJson().toString()); w.newLine() }
                for (sh in snap.shows) { w.write("S "); w.write(sh.toJson().toString()); w.newLine() }
                for ((k, v) in snap.progress) { w.write("P $k "); w.write(v.toJson().toString()); w.newLine() }
                for ((k, v) in snap.overrides) { w.write("O $k\t"); w.write(v.toJson().toString()); w.newLine() }
                w.flush()
                fos.fd.sync()
            }
            if (f.exists() && f.length() > 0) {
                val bak = File(dir, "library.bak.jsonl")
                bak.delete()
                f.renameTo(bak)
            }
            if (!tmp.renameTo(f)) {
                tmp.copyTo(f, overwrite = true)
                tmp.delete()
            }
        } catch (t: Throwable) {
            synchronized(lock) { dirty = true }      // zkusit znovu při dalším ukládání
        }
    }

    private class Snapshot(
        val next: Long,
        val media: List<MediaFile>,
        val shows: List<Show>,
        val progress: Map<Long, Progress>,
        val overrides: Map<String, Override>,
    )
}
