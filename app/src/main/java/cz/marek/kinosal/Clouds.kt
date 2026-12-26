package cz.marek.kinosal

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.util.Base64
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Účet v cloudu (stejné účty používá PC verze, kinosal/cloud.py). */
data class CloudAcc(val id: String, val type: String, val user: String, val base: String) {
    val name: String get() = if (type == "pcloud") "pCloud" else "OneDrive"
}

open class CloudError(msg: String) : IOException(msg)
class CloudMissing(msg: String = "V cloudu to není") : CloudError(msg)
class CloudAuth(service: String) : CloudError("Přihlášení k $service vypršelo – přihlaste se znovu v Nastavení")

/**
 * pCloud a OneDrive přímo přes jejich API, vše ve složce Kinosal (OneDrive: ve vlastní složce aplikace).
 * Cesty jsou relativní k této složce. Volat mimo hlavní vlákno.
 */
object Clouds {
    // registrace Marka Chromého, veřejní klienti bez tajného klíče – stejné jako PC verze a AudioForge
    private const val PCLOUD_ID = "FP1Y84oXQ18"
    private const val PCLOUD_PORT = 53682          // návratová adresa je u registrace napevno
    private const val ONE_ID = "e42f2a6e-a6ac-4eb8-8a51-2e8083291ecc"
    // ladicí sestavení: test v emulátoru místo Microsoftu použije simulaci (adresa v nastavení „od_test“)
    private val test: String? get() = if (BuildConfig.DEBUG) prefs.getString("od_test", null) else null
    private val AUTHORITY get() = test ?: "https://login.microsoftonline.com/common/oauth2/v2.0"
    private val GRAPH get() = test ?: "https://graph.microsoft.com/v1.0"
    private val APPROOT get() = "$GRAPH/me/drive/special/approot"
    private const val SCOPES_OLD = "Files.Read Files.ReadWrite.AppFolder offline_access"    // přihlášení do verze 2.6.2
    private const val SCOPES = "Files.Read Files.ReadWrite Files.ReadWrite.AppFolder offline_access"   // zápis i do vybrané složky
    private const val WHERE = "umisteni-kinosal.json"      // ve složce aplikace na OneDrivu: kde je složka Kinosálu
    private const val ROOT = "Kinosal"
    private const val PC_DEFAULT = "Databáze/Kinosál"
    private val JSON = "application/json".toMediaType()
    private val BIN = "application/octet-stream".toMediaType()

    data class Entry(val name: String, val isDir: Boolean, val size: Long)

    val http: OkHttpClient = OkHttpClient.Builder().connectTimeout(12, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
        .addInterceptor { c ->
            c.proceed(c.request().newBuilder().header("User-Agent",
                "Kinosal/${BuildConfig.VERSION_NAME} (Android; https://github.com/krovak1/kinosal-android)").build())
        }.build()

    // vlastní soubor: přihlášení se nezálohuje na NAS ani do zálohy Androidu (res/xml/zaloha*.xml)
    private lateinit var prefs: SharedPreferences
    private val access = ConcurrentHashMap<String, Pair<String, Long>>()

    fun init(ctx: Context) {
        if (!::prefs.isInitialized) prefs = ctx.applicationContext.getSharedPreferences("kinosal_cloud", Context.MODE_PRIVATE)
    }

    // ---------------------------------------------------------------- účty
    fun all(): List<CloudAcc> = try {
        val a = JSONArray(prefs.getString("accounts", "[]"))
        (0 until a.length()).map { a.getJSONObject(it) }
            .map { CloudAcc(it.getString("id"), it.getString("type"), it.optString("user"), it.optString("base")) }
    } catch (_: Exception) { emptyList() }

    fun get(id: String) = all().firstOrNull { it.id == id }
    fun ofType(type: String) = all().firstOrNull { it.type == type }

    private fun save(acc: CloudAcc, secret: String) {
        val list = all().filter { it.type != acc.type } + acc
        store(list)
        prefs.edit().putString("secret_${acc.id}", secret).apply()
    }

    fun remove(id: String) {
        store(all().filter { it.id != id })
        prefs.edit().remove("secret_$id").remove("folder_$id").remove("wide_$id").apply()
        access.remove(id)
    }

    private fun store(list: List<CloudAcc>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("id", it.id).put("type", it.type).put("user", it.user).put("base", it.base)) }
        prefs.edit().putString("accounts", a.toString()).apply()
    }

    private fun secret(a: CloudAcc) = prefs.getString("secret_${a.id}", null) ?: throw CloudAuth(a.name)

    // ---------------------------------------------------------------- přihlášení v prohlížeči
    private const val B64 = Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP
    private fun random(n: Int) = Base64.encodeToString(ByteArray(n).also { SecureRandom().nextBytes(it) }, B64)
    /** Nové přihlášení k téže službě si nechá id, takže umístění databáze platí dál. */
    private fun newId(type: String) = ofType(type)?.id ?: (type.first() + random(6).filter { it.isLetterOrDigit() }.lowercase())

    /** Počká na odpověď z prohlížeče na adrese localhost v tomto telefonu. [port] 0 = libovolný volný. */
    private fun listen(port: Int, service: String, cancelled: () -> Boolean, start: (String) -> Unit): Uri {
        val srv = try { ServerSocket(port, 5, InetAddress.getByName("127.0.0.1")) }
            catch (e: IOException) { throw CloudError("Přihlášení teď nejde spustit, port $port používá jiná aplikace.") }
        srv.use {
            srv.soTimeout = 500
            val back = "http://localhost:${srv.localPort}"
            start(back)
            val end = System.currentTimeMillis() + 900_000
            var late = false                       // po probuzení uspané aplikace ještě vyřídit čekající spojení
            while (!cancelled()) {
                if (System.currentTimeMillis() > end) { if (late) break else late = true }
                val s = try { srv.accept() } catch (_: SocketTimeoutException) { continue }
                s.use {
                    it.soTimeout = 5000
                    val line = runCatching { it.getInputStream().bufferedReader().readLine() }.getOrNull().orEmpty()
                    val u = Uri.parse(back + line.split(' ').getOrElse(1) { "/ne" })
                    val ok = u.getQueryParameter("code") != null || u.getQueryParameter("access_token") != null
                    val done = ok || u.getQueryParameter("error") != null
                    // pCloud vrací přihlášení za znakem #, který prohlížeč serveru neposílá; stránka ho předá sama
                    val hash = !done && u.path == "/"
                    val text = if (ok) "Hotovo, $service je připojený." else if (hash) "Dokončuji přihlášení…" else "Přihlášení se nepovedlo."
                    val html = "<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width'><title>Kinosál</title>" +
                        "<body style='font:18px sans-serif;background:#0d1014;color:#e8ebf0;display:grid;place-items:center;height:90vh;text-align:center'>" +
                        "<div><h2>$text</h2><p><a style='color:#2dd4bf' href='kinosal://zpet'>Zpět do Kinosálu</a></div>" +
                        if (hash) "<script>if(location.hash.length>1)location.replace('/cb?'+location.hash.substring(1))</script>" else ""
                    val body = (if (done || hash) html else "").toByteArray()
                    runCatching {
                        it.getOutputStream().apply {
                            write(("HTTP/1.1 ${if (done || hash) "200 OK" else "404 Not Found"}\r\nContent-Type: text/html; charset=utf-8\r\n" +
                                "Content-Length: ${body.size}\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n\r\n").toByteArray())
                            write(body)
                            flush()
                        }
                    }
                    if (done) return u
                }
            }
        }
        throw CloudError(if (cancelled()) "" else "Přihlášení vypršelo, zkuste to znovu.")
    }

    /** Po návratu z prohlížeče může být aplikace ještě bez sítě (na pozadí) → zkoušet, dokud se nepřipojí. */
    private fun <T> online(cancelled: () -> Boolean, fn: () -> T): T {
        val end = System.currentTimeMillis() + 180_000
        while (true) {
            try { return fn() } catch (e: CloudError) { throw e } catch (e: IOException) {
                android.util.Log.i("Kinosal", "přihlášení čeká na síť: ${e.message}")
                if (cancelled() || System.currentTimeMillis() > end) throw e
                Thread.sleep(1500)
            }
        }
    }

    private fun check(q: Uri, state: String) {
        if (q.getQueryParameter("state") != state) throw CloudError("Neplatná odpověď přihlášení")
        if (q.getQueryParameter("error") != null) throw CloudError(q.getQueryParameter("error_description") ?: "Přihlášení se nepovedlo")
    }

    fun login(type: String, open: (String) -> Unit, cancelled: () -> Boolean): CloudAcc =
        if (type == "pcloud") loginPcloud(open, cancelled) else loginOne(open, cancelled)

    private fun loginPcloud(open: (String) -> Unit, cancelled: () -> Boolean): CloudAcc {
        val state = random(16)
        val q = listen(PCLOUD_PORT, "pCloud", cancelled) { back ->
            open(Uri.parse("https://my.pcloud.com/oauth2/authorize").buildUpon().appendQueryParameter("client_id", PCLOUD_ID)
                .appendQueryParameter("response_type", "token").appendQueryParameter("redirect_uri", "$back/")
                .appendQueryParameter("state", state).build().toString())
        }
        check(q, state)
        val token = q.getQueryParameter("access_token") ?: throw CloudError("pCloud nevrátil přihlášení")
        // účet je buď v Evropě, nebo v USA; token se nesmí poslat nikam jinam
        val host = q.getQueryParameter("hostname")?.takeIf { it == "api.pcloud.com" || it == "eapi.pcloud.com" }
            ?: if (q.getQueryParameter("locationid") == "2") "eapi.pcloud.com" else "api.pcloud.com"
        val a = CloudAcc(newId("pcloud"), "pcloud", "", "https://$host")
        val who = online(cancelled) { pcloud(a, token, "userinfo") }.optString("email")
        return a.copy(user = who).also {
            save(it, token)
            prefs.edit().remove("folder_${a.id}").apply()
            // složka už může být přesunutá jinam než do výchozí
            runCatching { scan(it, token) }.getOrNull()?.let { p -> setFolder(a, p) }
        }
    }

    private fun loginOne(open: (String) -> Unit, cancelled: () -> Boolean): CloudAcc {
        val verifier = random(48)
        val state = random(16)
        val hash = Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()), B64)
        var back = ""
        val q = listen(0, "OneDrive", cancelled) {
            back = it
            open(Uri.parse("$AUTHORITY/authorize").buildUpon().appendQueryParameter("client_id", ONE_ID)
                .appendQueryParameter("response_type", "code").appendQueryParameter("redirect_uri", back)
                .appendQueryParameter("response_mode", "query").appendQueryParameter("scope", SCOPES)
                .appendQueryParameter("state", state).appendQueryParameter("code_challenge", hash)
                .appendQueryParameter("code_challenge_method", "S256").appendQueryParameter("prompt", "select_account").build().toString())
        }
        check(q, state)
        val t = online(cancelled) { token(mapOf("client_id" to ONE_ID, "grant_type" to "authorization_code",
            "code" to q.getQueryParameter("code").orEmpty(), "redirect_uri" to back, "code_verifier" to verifier, "scope" to SCOPES)) }
        val a = CloudAcc(newId("onedrive"), "onedrive", "", "")
        save(a, t.getString("refresh_token"))
        prefs.edit().putBoolean("wide_${a.id}", true).remove("folder_${a.id}").apply()
        keep(a, t)
        runCatching { scan(a, "") }.getOrNull()?.let { setFolder(a, it) }
        val who = runCatching {
            graph(a, "$GRAPH/me/drive?\$select=owner").getJSONObject("owner").getJSONObject("user").optString("displayName")
        }.getOrDefault("")
        return a.copy(user = who).also { save(it, prefs.getString("secret_${a.id}", null)!!) }
    }

    // ---------------------------------------------------------------- společné
    private fun enc(rel: String) = Uri.encode(rel.trim('/'), "/")
    private fun full(a: CloudAcc, rel: String) = listOf(folder(a).ifEmpty { ROOT }, rel.trim('/')).filter { it.isNotEmpty() }.joinToString("/")

    // --- Složka Kinosálu je v každém cloudu jedna na všechno (databáze, metadata, videa na cestu) a dá se vybrat.
    // Ostatní zařízení si ji po přesunu najdou sama: na pCloudu podle podsložky „na-cestu“, na OneDrivu podle souboru
    // ve složce aplikace. OneDrive: "" = ve složce aplikace, jinak cesta od kořene.
    fun folder(a: CloudAcc): String = prefs.getString("folder_${a.id}", null) ?: if (a.type == "pcloud") ROOT else ""
    fun folderLabel(a: CloudAcc) = folder(a).ifEmpty { "Aplikace › … › $ROOT" }

    /** OneDrive přihlášený starší verzí smí zapisovat jen do složky aplikace; pro vybranou složku je potřeba nové přihlášení. */
    fun needsLogin(a: CloudAcc) = a.type == "onedrive" && !prefs.getBoolean("wide_${a.id}", false)
    @Volatile private var scanned = 0L

    private fun exists(a: CloudAcc): Boolean = try {
        if (a.type == "onedrive") graph(a, item(a, "")) else
        pcloud(a, secret(a), "listfolder", "path" to "/" + folder(a), "nofiles" to "1"); true
    } catch (_: CloudMissing) { false }

    private fun scan(a: CloudAcc, token: String): String? {
        if (a.type == "onedrive") return try {
            val u = graph(a, "$APPROOT:/$WHERE:").getString("@microsoft.graph.downloadUrl")
            http.newCall(Request.Builder().url(u).build()).execute().use { JSONObject(it.body!!.string()).optString("folder").ifEmpty { null } }
        } catch (_: CloudMissing) { null }
        val hits = ArrayList<String>()
        fun walk(o: JSONObject, at: String) {
            val v = o.optJSONArray("contents") ?: return
            for (i in 0 until v.length()) {
                val c = v.getJSONObject(i)
                if (!c.optBoolean("isfolder")) continue
                val n = c.getString("name")
                if (n == "na-cestu" && at.isNotEmpty()) hits += at
                walk(c, if (at.isEmpty()) n else "$at/$n")
            }
        }
        fun tree(path: String, all: Boolean): JSONObject =
            if (all) pcloud(a, token, "listfolder", "path" to path, "recursive" to "1", "nofiles" to "1").getJSONObject("metadata")
            else pcloud(a, token, "listfolder", "path" to path, "nofiles" to "1").getJSONObject("metadata")
        try { walk(tree("/", true), "") } catch (e: CloudAuth) { throw e } catch (_: CloudError) {
            // celý kořen naráz pCloud někdy odmítne → po složkách
            val v = tree("/", false).optJSONArray("contents") ?: JSONArray()
            for (i in 0 until v.length()) v.getJSONObject(i).takeIf { it.optBoolean("isfolder") }?.getString("name")
                ?.let { walk(tree("/$it", true), it) }
        }
        return hits.sortedWith(compareBy({ it == ROOT }, { it.count { c -> c == '/' } }, { it })).firstOrNull()
    }

    /** Složka na svém místě není → najít ji jinde; true = nalezena, operaci zopakovat. */
    private fun moved(a: CloudAcc, force: Boolean = false): Boolean {
        if (exists(a)) return false
        val now = System.currentTimeMillis()
        if (!force && now - scanned < 300_000) return false
        scanned = now
        val p = scan(a, secret(a)) ?: return false
        if (p == folder(a)) return false
        setFolder(a, p)
        return true
    }

    private fun setFolder(a: CloudAcc, p: String) = prefs.edit().putString("folder_${a.id}", p).apply()

    /** Má už Kinosál v tomhle cloudu svou složku? (najde i přesunutou) */
    fun setUp(a: CloudAcc): Boolean = exists(a) || moved(a, force = true)

    private fun abs(path: String) = enc(path).let { if (it.isEmpty()) "$GRAPH/me/drive/root" else "$GRAPH/me/drive/root:/$it:" }

    /** Obsah složky zadané od kořene cloudu. */
    private fun ls(a: CloudAcc, path: String): List<Entry> {
        if (a.type == "onedrive") return children(a, abs(path))
        val v = pcloud(a, secret(a), "listfolder", "path" to "/" + path.trim('/')).getJSONObject("metadata").optJSONArray("contents") ?: JSONArray()
        return (0 until v.length()).map { v.getJSONObject(it) }.map { Entry(it.getString("name"), it.optBoolean("isfolder"), it.optLong("size")) }
    }

    /** Podsložky pro výběr složky. */
    fun folders(a: CloudAcc, path: String): List<String> = ls(a, path).filter { it.isDir }.map { it.name }.sortedBy { it.lowercase() }

    private fun mk(a: CloudAcc, path: String) {
        if (a.type == "pcloud") pcloud(a, secret(a), "createfolderifnotexists", "path" to "/$path")
        else child(a, abs(path.substringBeforeLast('/', "")), path.substringAfterLast('/'))
    }

    /** OneDrive: založí podsložku, existující nevadí. */
    private fun child(a: CloudAcc, parentUrl: String, name: String) {
        val body = JSONObject().put("name", name).put("folder", JSONObject()).put("@microsoft.graph.conflictBehavior", "fail")
        try { graphCall(a) { it.url("$parentUrl/children").post(body.toString().toRequestBody(JSON)) }.close() }
        catch (e: CloudError) { if (e.message?.contains("409") != true) throw e }        // 409 = už existuje
    }

    private fun children(a: CloudAcc, itemUrl: String): List<Entry> {
        val out = ArrayList<Entry>()
        var url = "$itemUrl/children?\$top=200&\$select=name,size,folder"
        while (url.isNotEmpty()) {
            val o = graph(a, url)
            val v = o.getJSONArray("value")
            for (i in 0 until v.length()) v.getJSONObject(i).let { out += Entry(it.getString("name"), it.has("folder"), it.optLong("size")) }
            url = o.optString("@odata.nextLink")
        }
        return out
    }

    private fun plain(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").lowercase()

    /** Vybraná složka → kam se Kinosál uloží: do vybrané „Kinosál“, jinak do nové složky v ní. */
    fun target(path: String): String = path.trim('/').let {
        if (plain(it.substringAfterLast('/')) == "kinosal") it else "$it/Kinosál".trim('/')
    }

    /** Přesune složku Kinosálu i s obsahem (v cloudu jen přejmenování); ostatní zařízení si ji najdou sama. */
    fun moveRoot(a: CloudAcc, path: String) {
        if (needsLogin(a)) throw CloudError("OneDrive potřebuje nové přihlášení, aby Kinosál směl zapisovat do vybrané složky.")
        val here = setUp(a)
        val new = path.trim('/')
        val old = folder(a)
        if (new.equals(old, ignoreCase = true) && here) return
        if (here && old.isNotEmpty() && "$new/".startsWith("$old/")) throw CloudError("Složku nejde přesunout do ní samotné.")
        val names = try { ls(a, new).map { it.name } } catch (_: CloudMissing) { null }
        if (names != null && "na-cestu" in names) throw CloudError("Ve složce $new už Kinosál jednou je.")
        if (!names.isNullOrEmpty()) throw CloudError("Složka $new není prázdná, vyberte jinou.")
        var up = ""
        for (part in new.split('/').dropLast(1)) { up = "$up/$part".trim('/'); mk(a, up) }
        if (here) {
            if (a.type == "pcloud") {
                if (names != null) pcloud(a, secret(a), "deletefolder", "path" to "/$new")
                pcloud(a, secret(a), "renamefolder", "path" to "/$old", "topath" to "/$new")
            } else {
                if (names != null) graphCall(a) { it.url(abs(new)).delete() }.close()
                val id = graph(a, item(a, "")).getString("id")
                val body = JSONObject().put("name", new.substringAfterLast('/'))
                    .put("parentReference", JSONObject().put("id", graph(a, abs(new.substringBeforeLast('/', ""))).getString("id")))
                graphCall(a) { it.url("$GRAPH/me/drive/items/$id").patch(body.toString().toRequestBody(JSON)) }.close()
            }
        } else mk(a, new)
        mk(a, "$new/na-cestu")
        if (a.type == "onedrive")
            graphCall(a) { it.url("$APPROOT:/$WHERE:/content").put(JSONObject().put("folder", new).toString().toRequestBody(JSON)) }.close()
        setFolder(a, new)
    }

    private fun <T> rooted(a: CloudAcc, fn: () -> T): T =
        try { fn() } catch (e: CloudMissing) { if (moved(a)) fn() else throw e }

    fun list(a: CloudAcc, rel: String): List<Entry> = rooted(a) { listOnce(a, rel) }

    private fun listOnce(a: CloudAcc, rel: String): List<Entry> {
        if (a.type == "pcloud") {
            val v = pcloud(a, secret(a), "listfolder", "path" to "/" + full(a, rel)).getJSONObject("metadata").optJSONArray("contents") ?: JSONArray()
            return (0 until v.length()).map { v.getJSONObject(it) }.map { Entry(it.getString("name"), it.optBoolean("isfolder"), it.optLong("size")) }
        }
        return children(a, item(a, rel))
    }

    /** Přímá adresa souboru: platí omezenou dobu, u pCloudu jen pro síť, ze které byla vyžádaná. */
    fun link(a: CloudAcc, rel: String): String = rooted(a) { linkOnce(a, rel) }

    private fun linkOnce(a: CloudAcc, rel: String): String =
        if (a.type == "pcloud") pcloud(a, secret(a), "getfilelink", "path" to "/" + full(a, rel)).let {
            a.base.substringBefore("://") + "://" + it.getJSONArray("hosts").getString(0) + it.getString("path")
        } else graph(a, item(a, rel)).optString("@microsoft.graph.downloadUrl").ifEmpty { throw CloudMissing() }

    fun read(a: CloudAcc, rel: String): ByteArray =
        http.newCall(Request.Builder().url(link(a, rel)).build()).execute().use {
            if (!it.isSuccessful) throw CloudError("${a.name} odpověděl chybou ${it.code}")
            it.body!!.bytes()
        }

    fun write(a: CloudAcc, rel: String, data: ByteArray) {
        // složku mohlo mezitím přesunout jiné zařízení; OneDrive by ji zápisem na starém místě potichu založil znovu
        if (a.type == "onedrive" && !exists(a) && !moved(a, force = true)) mkdirs(a, rel.substringBeforeLast('/', ""))
        try {
            put(a, rel, data)
        } catch (_: CloudMissing) {              // složka ještě není
            mkdirs(a, rel.substringBeforeLast('/', ""))
            put(a, rel, data)
        }
    }

    private fun put(a: CloudAcc, rel: String, data: ByteArray) {
        if (a.type == "pcloud") {
            val name = rel.substringAfterLast('/')
            val form = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("file", name, data.toRequestBody(BIN)).build()
            // parametry v adrese (stejně jako PC verze): pCloud je potřebuje znát dřív, než začne číst obsah
            val u = Uri.parse("${a.base}/uploadfile").buildUpon().appendQueryParameter("path", "/" + full(a, rel.substringBeforeLast('/', "")))
                .appendQueryParameter("filename", name).appendQueryParameter("nopartial", "1")
                .appendQueryParameter("access_token", secret(a)).build().toString()
            http.newCall(Request.Builder().url(u).post(form).build()).execute().use { result(a, JSONObject(it.body!!.string())) }
        } else {
            graphCall(a) { it.url(item(a, rel) + "/content").put(data.toRequestBody(BIN)) }.close()
        }
    }

    fun mkdirs(a: CloudAcc, rel: String) {
        if (!exists(a) && !moved(a, force = true) && rel.trim('/') != "na-cestu") {
            // Kinosál v tomhle pCloudu ještě není → výchozí složka (dá se vybrat jiná)
            if (a.type == "pcloud" && !prefs.contains("folder_${a.id}")) setFolder(a, PC_DEFAULT)
            mkdirs(a, "na-cestu")
        }
        var at = ""
        for (part in full(a, rel).split('/').filter { it.isNotEmpty() }) {
            if (a.type == "pcloud") pcloud(a, secret(a), "createfolderifnotexists", "path" to "/$at/$part".replace("//", "/"))
            else (if (folder(a).isEmpty()) APPROOT else "$GRAPH/me/drive/root").let { top -> child(a, if (at.isEmpty()) top else "$top:/${enc(at)}:", part) }
            at = "$at/$part".trim('/')
        }
    }

    /** Volné místo v bajtech. */
    fun free(a: CloudAcc): Long =
        if (a.type == "pcloud") pcloud(a, secret(a), "userinfo").let { it.optLong("quota") - it.optLong("usedquota") }
        else graph(a, "$GRAPH/me/drive?\$select=quota").getJSONObject("quota").let { it.optLong("total") - it.optLong("used") }

    fun delete(a: CloudAcc, rel: String, dir: Boolean = false) {
        try {
            if (a.type == "pcloud") rooted(a) { pcloud(a, secret(a), if (dir) "deletefolderrecursive" else "deletefile", "path" to "/" + full(a, rel)) }
            else rooted(a) { graphCall(a) { it.url(item(a, rel).removeSuffix(":")).delete() } }.close()
        } catch (_: CloudMissing) {}
    }

    // ---------------------------------------------------------------- pCloud
    private fun result(a: CloudAcc, o: JSONObject): JSONObject? = when (val r = o.optInt("result", -1)) {
        0 -> o
        1000, 2000, 2094, 2095 -> throw CloudAuth(a.name)
        2002, 2005, 2009 -> throw CloudMissing()
        2008 -> throw CloudError("V pCloudu není místo")
        4000, 5000, 5001 -> null
        else -> throw CloudError("pCloud odpověděl chybou $r")
    }

    private fun pcloud(a: CloudAcc, token: String, method: String, vararg q: Pair<String, String>): JSONObject {
        for (n in 0..3) {
            val b = FormBody.Builder().add("access_token", token)
            q.forEach { (k, v) -> b.add(k, v) }
            val o = http.newCall(Request.Builder().url("${a.base}/$method").post(b.build()).build()).execute().use {
                if (!it.isSuccessful) throw CloudError("pCloud odpověděl chybou ${it.code}")
                JSONObject(it.body!!.string())
            }
            result(a, o)?.let { return it }
            if (n < 3) Thread.sleep(1500L shl n)
        }
        throw CloudError("pCloud je přetížený")
    }

    // ---------------------------------------------------------------- OneDrive
    private fun item(a: CloudAcc, rel: String) = if (folder(a).isEmpty()) "$APPROOT:/${enc(full(a, rel))}:" else abs(full(a, rel))

    private fun token(form: Map<String, String>): JSONObject {
        val b = FormBody.Builder()
        form.forEach { (k, v) -> b.add(k, v) }
        http.newCall(Request.Builder().url("$AUTHORITY/token").post(b.build()).build()).execute().use { x ->
            val o = runCatching { JSONObject(x.body!!.string()) }.getOrDefault(JSONObject())
            if (x.isSuccessful) return o
            android.util.Log.w("Kinosal", "OneDrive ${x.code}: ${o.optString("error")} ${o.optString("error_description").take(200)}")
            if (form["grant_type"] == "refresh_token" && o.optString("error") in setOf("invalid_grant", "interaction_required")) throw CloudAuth("OneDrive")
            throw CloudError(o.optString("error_description").lineSequence().first().ifEmpty { "Microsoft odpověděl chybou ${x.code}" })
        }
    }

    private fun keep(a: CloudAcc, t: JSONObject) {
        t.optString("refresh_token").takeIf { it.isNotEmpty() }?.let { prefs.edit().putString("secret_${a.id}", it).apply() }
        access[a.id] = t.getString("access_token") to System.currentTimeMillis() + (t.optLong("expires_in", 3600) - 120) * 1000
    }

    @Synchronized
    private fun bearer(a: CloudAcc): String {
        access[a.id]?.let { if (System.currentTimeMillis() < it.second) return it.first }
        keep(a, token(mapOf("client_id" to ONE_ID, "grant_type" to "refresh_token", "refresh_token" to secret(a),
            "scope" to if (needsLogin(a)) SCOPES_OLD else SCOPES)))
        return access.getValue(a.id).first
    }

    private fun graphCall(a: CloudAcc, build: (Request.Builder) -> Request.Builder): Response {
        for (n in 0..3) {
            val x = http.newCall(build(Request.Builder()).header("Authorization", "Bearer " + bearer(a)).build()).execute()
            if (x.isSuccessful) return x
            val code = x.code
            val after = x.header("Retry-After")?.toLongOrNull() ?: 2L
            x.close()
            when {
                code == 401 && n == 0 -> access.remove(a.id)
                (code == 429 || code == 503) && n < 3 -> Thread.sleep(minOf(20L, after) * 1000)
                code == 403 && needsLogin(a) && folder(a).isNotEmpty() ->
                    throw CloudError("Složka Kinosálu je teď na OneDrivu v „${folder(a)}“. V Nastavení se k OneDrivu přihlaste znovu.")
                code == 401 || code == 403 -> throw CloudAuth(a.name)
                code == 404 -> throw CloudMissing()
                code == 507 -> throw CloudError("Na OneDrivu není místo")
                else -> throw CloudError("OneDrive odpověděl chybou $code")
            }
        }
        throw CloudError("OneDrive je přetížený")
    }

    private fun graph(a: CloudAcc, url: String): JSONObject = graphCall(a) { it.url(url) }.use { JSONObject(it.body!!.string()) }
}

/**
 * Úložiště databáze Kinosálu: složka na NASu, nebo cloud. Cloud se zapisuje jako zdroj s „hostem“ cloud:<účet>,
 * takže NasSync i Nas pracují s oběma stejně.
 */
object DbIo {
    fun acc(t: SmbSource): CloudAcc? = t.host.takeIf { it.startsWith("cloud:") }?.let {
        Clouds.get(it.removePrefix("cloud:")) ?: throw CloudError("Účet s databází už není přihlášený")
    }

    fun isCloud(t: SmbSource?) = t?.host?.startsWith("cloud:") == true
    fun source(a: CloudAcc) = SmbSource("sync", a.name, "cloud:${a.id}", "cloud")
    private fun p(t: SmbSource, rel: String) = listOf(t.path.trim('/'), rel.trim('/')).filter { it.isNotEmpty() }.joinToString("/")

    fun missing(e: Throwable) = e is CloudMissing || (e.message ?: "").let {
        it.contains("NOT_FOUND", true) || it.contains("0xc0000034", true) || it.contains("0xc000003a", true)
    }

    /** Výpadek spojení (ne chybějící soubor). */
    fun offline(e: Throwable) = !missing(e) && (e is IOException && e !is CloudError || e is CloudAuth || SmbPool.isConnectionError(e))

    fun list(t: SmbSource, rel: String): List<SmbPool.Entry> {
        val a = acc(t) ?: return SmbPool.list(t, rel)
        return Clouds.list(a, p(t, rel)).map { SmbPool.Entry(it.name, it.isDir, it.size, 0) }
    }

    fun read(t: SmbSource, rel: String): ByteArray {
        val a = acc(t) ?: return SmbPool.openRead(t, rel).use { f -> f.inputStream.readBytes() }
        return Clouds.read(a, p(t, rel))
    }

    fun write(t: SmbSource, rel: String, data: ByteArray) {
        val a = acc(t)
        if (a != null) { Clouds.write(a, p(t, rel), data); return }
        SmbPool.share(t).openFile(SmbPool.fullPath(t, rel),
            java.util.EnumSet.of(com.hierynomus.msdtyp.AccessMask.GENERIC_WRITE, com.hierynomus.msdtyp.AccessMask.GENERIC_READ), null,
            com.hierynomus.mssmb2.SMB2ShareAccess.ALL, com.hierynomus.mssmb2.SMB2CreateDisposition.FILE_OVERWRITE_IF, null).use { f ->
            f.outputStream.use { it.write(data) }
        }
    }

    fun mkdirs(t: SmbSource, rel: String) {
        val a = acc(t)
        if (a != null) { Clouds.mkdirs(a, p(t, rel)); return }
        val sh = SmbPool.share(t)
        var cur = ""
        for (part in SmbPool.fullPath(t, rel).split('\\').filter { it.isNotEmpty() }) {
            cur = if (cur.isEmpty()) part else "$cur\\$part"
            try { if (!sh.folderExists(cur)) sh.mkdir(cur) } catch (_: Exception) {}
        }
    }
}
