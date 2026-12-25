package cz.marek.kinosal

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.EnumSet
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Společná databáze Kinosálu na NASu (stejný formát jako PC verze, kinosal/nas.py + libsync.py):
 *   kinosal-sync/<zařízení>.json            průběh sledování (NasSync)
 *   kinosal-sync/matches/<zařízení>.json    rozpoznané soubory: cesta ve sdílení → TMDB (i ruční opravy)
 *   kinosal-sync/tmdb/<jazyk>/<dotaz>.json  odpovědi TMDB (metadata)
 *   kinosal-sync/img/<velikost>/<soubor>    plakáty a fotky
 *   kinosal-sync/settings/common.json       společné nastavení (zdroje, TMDB klíč, jazyk, karta Domů)
 *   kinosal-sync/settings/android.json      ostatní nastavení Android verze (obnova po čisté instalaci)
 * Když NAS neodpovídá, na 5 minut se nepoužívá a vše jde postaru z TMDB.
 */
object Nas {
    private const val ROOT = "kinosal-sync"
    @Volatile var target: SmbSource? = null
        private set
    @Volatile private var downUntil = 0L
    private val made = HashSet<String>()
    private val pool = Executors.newFixedThreadPool(2)

    fun configure(store: Store) {
        val t = if (store.syncProgress) NasSync.target(store) else null
        if (t != target) synchronized(made) { made.clear() }
        target = t
    }

    val enabled: Boolean get() = target != null && System.currentTimeMillis() >= downUntil

    private fun missing(e: Throwable) = (e.message ?: "").let {
        it.contains("NOT_FOUND", true) || it.contains("0xc0000034", true) || it.contains("0xc000003a", true)
    }

    private fun fail(e: Throwable) {
        if (SmbPool.isConnectionError(e)) {
            downUntil = System.currentTimeMillis() + 5 * 60_000
            SmbPool.reset()
        }
    }

    private fun ensureDir(rel: String) {
        val t = target ?: return
        synchronized(made) { if (rel in made) return }
        try {
            val sh = SmbPool.share(t)
            var cur = ""
            for (part in SmbPool.fullPath(t, "$ROOT/$rel").split('\\').filter { it.isNotEmpty() }) {
                cur = if (cur.isEmpty()) part else "$cur\\$part"
                try { if (!sh.folderExists(cur)) sh.mkdir(cur) } catch (_: Exception) {}
            }
            synchronized(made) { made += rel }
        } catch (e: Exception) { fail(e) }
    }

    fun readBytes(rel: String): ByteArray? {
        val t = target ?: return null
        if (!enabled) return null
        return try {
            SmbPool.openRead(t, "$ROOT/$rel").use { f -> f.inputStream.readBytes() }
        } catch (e: Exception) {
            if (!missing(e)) fail(e)
            null
        }
    }

    fun writeBytes(rel: String, data: ByteArray): Boolean {
        val t = target ?: return false
        if (!enabled) return false
        return try {
            if (rel.contains('/')) ensureDir(rel.substringBeforeLast('/'))
            SmbPool.share(t).openFile(SmbPool.fullPath(t, "$ROOT/$rel"),
                EnumSet.of(AccessMask.GENERIC_WRITE, AccessMask.GENERIC_READ), null, SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OVERWRITE_IF, null).use { f -> f.outputStream.use { it.write(data) } }
            true
        } catch (e: Exception) { fail(e); false }
    }

    fun readJson(rel: String): JSONObject? = readBytes(rel)?.let {
        try { JSONObject(it.toString(Charsets.UTF_8)) } catch (e: Exception) { null }
    }

    fun writeJson(rel: String, o: JSONObject) = writeBytes(rel, o.toString().toByteArray(Charsets.UTF_8))

    fun listNames(rel: String): List<String> {
        val t = target ?: return emptyList()
        if (!enabled) return emptyList()
        return try { SmbPool.list(t, "$ROOT/$rel").filter { !it.isDir }.map { it.name } } catch (e: Exception) {
            if (!missing(e)) fail(e); emptyList()
        }
    }

    fun later(fn: () -> Unit) { if (enabled) pool.execute { try { fn() } catch (_: Exception) {} } }

    // ------------------------------------------------------------ obrázky
    /** "w342/abc.jpg" → img/w342/abc.jpg */
    fun imgRel(sizeAndPath: String): String? {
        val size = sizeAndPath.substringBefore('/')
        val name = sizeAndPath.substringAfter('/').trim('/').replace(Regex("[^A-Za-z0-9._-]"), "_")
        return if (size.isBlank() || name.isBlank()) null else "img/$size/$name"
    }

    // ------------------------------------------------------------ odpovědi TMDB
    private val CACHEABLE = Regex("^/(movie|tv|collection|person)/\\d+(/season/\\d+)?(/[a-z_]+)?$")
    fun cacheable(path: String) = CACHEABLE.matches(path)

    private fun tmdbRel(path: String, params: Map<String, String>): String {
        val lang = (params["language"] ?: "xx").replace(Regex("[^A-Za-z-]"), "").ifEmpty { "xx" }
        return "tmdb/$lang/${path.trim('/').replace('/', '_')}.json"
    }

    fun tmdbGet(path: String, params: Map<String, String>): JSONObject? {
        val d = readJson(tmdbRel(path, params)) ?: return null
        val kind = if ("/season/" in path) "season" else path.trim('/').substringBefore('/')
        val ttlDays = when (kind) { "tv", "season" -> 7; else -> 60 }
        if (System.currentTimeMillis() / 1000.0 - d.optDouble("_kinosal_t", 0.0) > ttlDays * 86400) return null
        for (k in (params["append_to_response"] ?: "").split(',').map { it.trim() }.filter { it.isNotEmpty() })
            if (!d.has(k)) return null
        d.remove("_kinosal_t")
        return d
    }

    fun tmdbPut(path: String, params: Map<String, String>, data: JSONObject) {
        val rel = tmdbRel(path, params)
        later {
            val merged = readJson(rel) ?: JSONObject()
            data.keys().forEach { k -> merged.put(k, data.get(k)) }    // sjednotit přílohy PC i Androidu
            merged.put("_kinosal_t", System.currentTimeMillis() / 1000.0)
            writeJson(rel, merged)
        }
    }

    // ------------------------------------------------------------ shody
    data class Match(val f: String, val k: String, val manual: Boolean, val t: Double)

    fun readAllMatches(me: String): Map<String, Match> {
        val out = HashMap<String, Match>()
        for (n in listNames("matches")) {
            if (!n.endsWith(".json") || n.removeSuffix(".json") == me) continue
            val a = readJson("matches/$n")?.optJSONArray("items") ?: continue
            for (i in 0 until a.length()) {
                val e = a.optJSONObject(i) ?: continue
                val f = e.optString("f"); val k = e.optString("k")
                if (f.isEmpty() || k.isEmpty() || e.isNull("k")) continue
                val m = Match(f, k, e.optInt("m", 0) == 1, e.optDouble("t", 0.0))
                val cur = out[f]
                if (cur == null || compareValuesBy(m, cur, { if (it.manual) 1 else 0 }, { it.t }) > 0) out[f] = m
            }
        }
        return out
    }

    fun sharePath(s: SmbSource, rel: String): String =
        listOf(s.share, s.path.replace('\\', '/').trim('/'), rel.replace('\\', '/').trim('/'))
            .filter { it.isNotEmpty() }.joinToString("/").lowercase()

    fun sha1(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}

/** Synchronizace knihovny přes NAS: společné nastavení, záloha nastavení Androidu, rozpoznané soubory. */
object LibSync {
    class Result(val settings: Boolean, val sources: Boolean, val jobs: List<Pair<String, Int>>)

    private val NOT_BACKED = setOf("sources", "tmdb_key", "language", "home_layout", "device_id", "sync_hash",
        "common_hash", "common_t", "android_hash", "matches_hash", "sync_loc", "sync_asked", "sync_target",
        "recognize_version", "parser_version")

    private fun srcKey(host: String, share: String, path: String) =
        Triple(host.lowercase(), share.lowercase(), path.replace('\\', '/').trim('/').lowercase())

    private fun commonLocal(store: Store): JSONObject {
        val srcs = JSONArray()
        store.sources().sortedWith(compareBy({ it.host.lowercase() }, { it.share.lowercase() }, { it.path.lowercase() }))
            .forEach { s ->
                srcs.put(JSONObject().put("id", s.id).put("name", s.name).put("host", s.host).put("share", s.share)
                    .put("path", s.path.replace('\\', '/').trim('/')).put("username", s.user).put("password", s.password)
                    .put("domain", s.domain).put("server_name", s.serverName))
            }
        val lay = try { JSONArray(store.getString("home_layout") ?: "[]") } catch (e: Exception) { JSONArray() }
        return JSONObject().put("tmdb_key", store.tmdbKey).put("language", store.language)
            .put("home_layout", lay).put("sources", srcs)
    }

    /** Stejné „otisky“ jako PC (json.dumps(sort_keys=True)) nejsou nutné – stačí stabilní v rámci zařízení. */
    private fun digest(o: JSONObject): String = Nas.sha1(canon(o))

    private fun canon(v: Any?): String = when (v) {
        is JSONObject -> v.keys().asSequence().sorted().joinToString(",", "{", "}") { "\"$it\":" + canon(v.opt(it)) }
        is JSONArray -> (0 until v.length()).joinToString(",", "[", "]") { canon(v.opt(it)) }
        is String -> JSONObject.quote(v)
        null, JSONObject.NULL -> "null"
        else -> v.toString()
    }

    private fun applyCommon(store: Store, r: JSONObject): Boolean {
        r.optString("tmdb_key").takeIf { it.isNotBlank() }?.let { store.tmdbKey = it }
        r.optString("language").takeIf { it.isNotBlank() }?.let { store.language = it }
        r.optJSONArray("home_layout")?.let { if (it.length() > 0) store.putString("home_layout", it.toString()) }
        val old = store.sources()
        val byKey = old.associateBy { srcKey(it.host, it.share, it.path) }
        val list = ArrayList<SmbSource>()
        val a = r.optJSONArray("sources") ?: JSONArray()
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val host = o.optString("host"); val share = o.optString("share")
            if (host.isBlank() || share.isBlank()) continue
            val path = o.optString("path")
            val cur = byKey[srcKey(host, share, path)]
            list += (cur ?: SmbSource(o.optString("id").ifBlank { UUID.randomUUID().toString().replace("-", "").take(10) },
                "", host, share)).copy(name = o.optString("name").ifBlank { "$host/$share" }, host = host, share = share,
                path = path, user = o.optString("username"), password = o.optString("password"),
                domain = o.optString("domain"), serverName = o.optString("server_name").ifBlank { cur?.serverName ?: "" })
        }
        val changed = old.map { srcKey(it.host, it.share, it.path) }.toSet() != list.map { srcKey(it.host, it.share, it.path) }.toSet()
        if (changed || list != old) {
            val keep = list.map { it.id }.toSet()
            old.filter { it.id !in keep && list.none { n -> srcKey(n.host, n.share, n.path) == srcKey(it.host, it.share, it.path) } }
                .forEach { store.removeSource(it.id) }
            list.forEach { store.saveSource(it) }
        }
        return changed
    }

    private fun backupAndroid(store: Store) {
        val o = JSONObject()
        store.prefs.all.forEach { (k, v) ->
            if (k in NOT_BACKED || v == null) return@forEach
            when (v) {
                is Boolean, is Int, is Long, is Float, is String -> o.put(k, JSONObject().put("t", v::class.simpleName).put("v", v))
                else -> {}
            }
        }
        val h = digest(o)
        if (h != store.getString("android_hash") && Nas.writeJson("settings/android.json", o)) store.putString("android_hash", h)
    }

    private fun restoreAndroid(store: Store) {
        val o = Nas.readJson("settings/android.json") ?: return
        val ed = store.prefs.edit()
        o.keys().forEach { k ->
            if (k in NOT_BACKED) return@forEach
            val e = o.optJSONObject(k) ?: return@forEach
            when (e.optString("t")) {
                "Boolean" -> ed.putBoolean(k, e.optBoolean("v"))
                "Int" -> ed.putInt(k, e.optInt("v"))
                "Long" -> ed.putLong(k, e.optLong("v"))
                "Float" -> ed.putFloat(k, e.optDouble("v").toFloat())
                "String" -> ed.putString(k, e.optString("v"))
            }
        }
        ed.apply()
    }

    /** → (převzato?, změnily se zdroje?) */
    private fun syncSettings(store: Store): Pair<Boolean, Boolean> {
        val remote = Nas.readJson("settings/common.json")
        var local = commonLocal(store)
        var h = digest(local)
        val last = store.getString("common_hash")
        val lastT = store.getString("common_t")?.toDoubleOrNull() ?: 0.0
        var took = false
        var srcChanged = false
        val fresh = last == null
        val rh = remote?.optString("hash").orEmpty()
        val remoteDigest = remote?.let { r -> digest(JSONObject().put("tmdb_key", r.optString("tmdb_key"))
            .put("language", r.optString("language")).put("home_layout", r.optJSONArray("home_layout") ?: JSONArray())
            .put("sources", r.optJSONArray("sources") ?: JSONArray())) }
        if (remote != null && rh.isNotEmpty() && remoteDigest != h && (fresh || (h == last && remote.optDouble("t", 0.0) > lastT))) {
            val mine = store.sources()
            srcChanged = applyCommon(store, remote)
            if (fresh) {
                mine.filter { m -> store.sources().none { srcKey(it.host, it.share, it.path) == srcKey(m.host, m.share, m.path) } }
                    .forEach { store.saveSource(it) }                          // nic místního neztratit
                if (mine.isEmpty()) restoreAndroid(store)                    // opravdu čistá instalace
            }
            took = true
            local = commonLocal(store); h = digest(local)
            if (h != remoteDigest) {
                val t = System.currentTimeMillis() / 1000.0
                Nas.writeJson("settings/common.json", JSONObject(local.toString()).put("t", t).put("hash", h))
                store.putString("common_t", t.toString())
            } else store.putString("common_t", remote.optDouble("t", 0.0).toString())
            store.putString("common_hash", h)
        } else if (h != last || remote == null) {
            val t = System.currentTimeMillis() / 1000.0
            if (Nas.writeJson("settings/common.json", JSONObject(local.toString()).put("t", t).put("hash", h))) {
                store.putString("common_hash", h); store.putString("common_t", t.toString())
            }
        }
        backupAndroid(store)
        return took to srcChanged
    }

    private fun keyOf(store: Store, m: MediaFile): String? = when {
        m.kind == "movie" && m.tmdbId != null -> "movie:${m.tmdbId}"
        m.kind == "episode" && m.season != null && m.episode != null ->
            store.show(m.showKey)?.tmdbId?.let { "tv:$it:${m.season}:${m.episode}" }
        else -> null
    }

    private fun syncMatches(store: Store): List<Pair<String, Int>> {
        val me = NasSync.deviceId(store)
        val srcs = store.sources().associateBy { it.id }
        val remote = Nas.readAllMatches(me)
        val jobs = LinkedHashSet<Pair<String, Int>>()
        for (m in store.allMedia()) {
            val s = srcs[m.sourceId] ?: continue
            val f = Nas.sharePath(s, m.relPath)
            val e = remote[f] ?: continue
            if (e.k == keyOf(store, m)) continue
            if (!((e.manual && m.matchState != "manual") || m.matchState == "failed" || m.matchState == "new")) continue
            val p = e.k.split(':')
            try {
                if (p[0] == "movie") {
                    store.assignMovie(listOf(m.id), p[1].toInt())
                    if (!e.manual) store.update(m.id) { it.copy(matchState = "matched") }
                    jobs += "movie" to p[1].toInt()
                } else if (p[0] == "tv" && p.size == 4) {
                    store.assignShow(listOf(m.id), p[1].toInt(), m.titleGuess.ifBlank { m.fileName })
                    store.update(m.id) { it.copy(season = p[2].toInt(), episode = p[3].toInt(),
                        matchState = if (e.manual) "manual" else "matched") }
                    jobs += "tv" to p[1].toInt()
                }
            } catch (_: Exception) {}
        }
        if (jobs.isNotEmpty()) store.save()
        val items = JSONArray()
        store.allMedia().mapNotNull { m ->
            val s = srcs[m.sourceId] ?: return@mapNotNull null
            val k = keyOf(store, m) ?: return@mapNotNull null
            if (m.matchState != "matched" && m.matchState != "manual") return@mapNotNull null
            Triple(Nas.sharePath(s, m.relPath), k, m.matchState == "manual")
        }.distinctBy { it.first }.sortedBy { it.first }.forEach { (f, k, man) ->
            items.put(JSONObject().put("f", f).put("k", k).put("m", if (man) 1 else 0).put("t", 0))
        }
        val h = Nas.sha1(items.toString())
        if (h != store.getString("matches_hash") &&
            Nas.writeJson("matches/$me.json", JSONObject().put("v", 1).put("updated", System.currentTimeMillis() / 1000.0).put("items", items)))
            store.putString("matches_hash", h)
        return jobs.toList()
    }

    fun syncAll(store: Store): Result? {
        Nas.configure(store)
        if (!Nas.enabled) return null
        val (took, src) = syncSettings(store)
        val jobs = syncMatches(store)
        return Result(took, src, jobs)
    }
}
