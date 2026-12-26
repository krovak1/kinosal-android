package cz.marek.kinosal

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Přehrávání mimo domov: přihlášení ke cloudům, okno s průběhem a přehled videí v cloudu. */
class AwayVM(private val vm: AppVM, private val scope: () -> CoroutineScope) {
    /** [phase]: login = žádný účet, check, choose, wait, ready, error. */
    data class Ui(val media: MediaFile, val title: String, val startMs: Long?, val prepare: Boolean, val phase: String,
                  val acc: CloudAcc? = null, val rid: String? = null, val st: AwayStatus? = null, val error: String = "",
                  val since: Long = System.currentTimeMillis())

    var ui by mutableStateOf<Ui?>(null)
        private set
    var accounts by mutableStateOf(Clouds.all())
        private set
    /** Zvýší se po změně složky, aby se překreslil její popisek. */
    var folderRev by mutableStateOf(0)
        private set
    /** Žádost o povolení oznámení (vyřizuje obrazovka). */
    var wantNotify by mutableStateOf(false)
    private var job: Job? = null
    private val ctx get() = vm.getApplication<android.app.Application>()

    private fun title(m: MediaFile) = vm.lib.mediaTitle(m).let { (a, b) -> if (b.isBlank()) a else "$a – $b" }

    fun show(m: MediaFile, startMs: Long?, prepare: Boolean) {
        job?.cancel()
        val base = Ui(m, title(m), startMs, prepare, "check")
        if (accounts.isEmpty()) { ui = base.copy(phase = "login"); return }
        ui = base
        val src = vm.store.source(m.sourceId) ?: return
        val r = Away.ref(src, m.relPath)
        job = scope().launch {
            var err: Exception? = null
            var hit: Triple<CloudAcc, String, AwayStatus?>? = null
            withContext(Dispatchers.IO) {
                for (a in accounts) try {
                    val f = Away.find(a, r) ?: continue
                    if (f.second?.state == "error") continue
                    if (hit?.third == null) hit = Triple(a, f.first, f.second)
                    if (f.second?.state == "ready") { hit = Triple(a, f.first, f.second); break }
                } catch (e: Exception) { err = e }
            }
            val h = hit
            when {
                h?.third?.state == "ready" -> {
                    if (prepare) ui = base.copy(phase = "ready", acc = h.first, rid = h.second, st = h.third)
                    else { ui = null; vm.playCloud(m, startMs, h.first, h.third!!) }
                }
                h != null && h.second.startsWith("z") && h.third == null -> request(h.first)
                h != null -> follow(base.copy(phase = "wait", acc = h.first, rid = h.second, st = h.third))
                err != null -> ui = base.copy(phase = "error", error = vm.describeCloud(err!!))
                else -> {
                    val a = withContext(Dispatchers.IO) { pick() }
                    if (a != null) request(a) else ui = base.copy(phase = "choose")
                }
            }
        }
    }

    /** „Výchozí cloud“: ask | pcloud | onedrive | space (kde je víc místa). */
    var defaultCloud: String
        get() = vm.store.getString("away_cloud") ?: "ask"
        set(v) = vm.store.putString("away_cloud", v)

    /** Účet podle volby „Výchozí cloud“, null = zeptat se. */
    private fun pick(): CloudAcc? {
        val l = accounts
        return when (val m = defaultCloud) {
            "ask" -> null
            "space" -> if (l.size < 2) l.firstOrNull() else
                l.mapNotNull { a -> try { a to Clouds.free(a) } catch (_: Exception) { null } }.maxByOrNull { it.second }?.first
            else -> l.firstOrNull { it.type == m }
        }
    }

    /** Poslat požadavek na server. */
    fun request(a: CloudAcc) {
        val u = ui ?: return
        val src = vm.store.source(u.media.sourceId) ?: return
        job?.cancel()
        ui = u.copy(phase = "check", acc = a, error = "")
        job = scope().launch {
            try {
                val (rid, st) = withContext(Dispatchers.IO) { Away.ensure(a, Away.ref(src, u.media.relPath), u.title) }
                wantNotify = true
                AwayWorker.start(ctx, a, rid, u.media.id, u.title)
                follow(u.copy(phase = "wait", acc = a, rid = rid, st = st, since = System.currentTimeMillis()))
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { ui = u.copy(phase = "choose", error = vm.describeCloud(e)) }
        }
    }

    private suspend fun follow(start: Ui) {
        ui = start
        AwayWorker.visible = start.rid
        while (true) {
            val u = ui?.takeIf { it.rid == start.rid } ?: return
            val st = u.st
            if (st?.state == "ready") { ui = u.copy(phase = "ready"); return }
            if (st?.state == "error") { ui = u.copy(phase = "choose", error = st.text()); return }
            delay(3000)
            val n = withContext(Dispatchers.IO) { try { Away.status(u.acc!!, u.rid!!) } catch (_: Exception) { st } }
            ui = ui?.takeIf { it.rid == start.rid }?.copy(st = n ?: st) ?: return
        }
    }

    fun play() {
        val u = ui ?: return
        close()
        vm.playCloud(u.media, u.startMs, u.acc ?: return, u.st ?: return)
    }

    fun direct() {
        val u = ui ?: return
        close()
        vm.playNow(u.media.id, u.startMs)
    }

    /** Zavřít okno; nahrávání běží dál a hlídá ho oznámení. */
    fun close() {
        job?.cancel()
        AwayWorker.visible = null
        ui = null
    }

    fun cancel() {
        val u = ui ?: return
        close()
        val a = u.acc ?: return
        val rid = u.rid ?: return
        AwayWorker.stop(ctx, rid)
        scope().launch(Dispatchers.IO) { try { Away.delete(a, rid) } catch (_: Exception) {} }
    }

    /** Při sledování seriálu z cloudu si server začne chystat další díl hned. */
    fun prefetch(m: MediaFile, a: CloudAcc) {
        if (!vm.store.prefs.getBoolean("away_prefetch", true)) return
        val n = vm.store.nextEpisode(m.id) ?: return
        val src = vm.store.source(n.sourceId) ?: return
        if (Downloads.file(vm.store, n.sourceId, n.relPath) != null) return
        scope().launch(Dispatchers.IO) {
            try { Away.ensure(a, Away.ref(src, n.relPath), title(n), auto = true) }
            catch (e: Exception) { android.util.Log.i("Kinosal", "další díl: ${e.message}") }
        }
    }

    // ---------------------------------------------------------------- přihlášení
    var loggingIn by mutableStateOf<String?>(null)
        private set
    /** Důvod nezdaru zůstane vidět v okně (krátká hláška by zmizela, než se uživatel vrátí z prohlížeče). */
    var loginError by mutableStateOf<String?>(null)
        private set
    private var loginJob: Job? = null
    @Volatile private var loginCancel = false

    /** [ask] = i když už složka Kinosálu v cloudu je, ukázat výběr (uživatel ji chce změnit). */
    fun login(type: String, ask: Boolean = false, done: ((CloudAcc) -> Unit)? = null) {
        if (loggingIn != null) return
        loggingIn = type
        loginCancel = false
        loginError = null
        LoginService.start(ctx)
        loginJob = scope().launch {
            try {
                val a = withContext(Dispatchers.IO) {
                    Clouds.login(type, { url ->
                        if (BuildConfig.DEBUG) android.util.Log.i("KinosalLogin", url)
                        ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                    }, { loginCancel })
                }
                accounts = Clouds.all()
                vm.message = "${a.name} připojen" + if (a.user.isNotEmpty()) ": ${a.user}" else ""
                val after = { if (done != null) done(a) else offerData(a) }
                val ready = withContext(Dispatchers.IO) { runCatching { Clouds.setUp(a) }.getOrDefault(true) }
                folderRev++
                // Kinosál tu ještě není: nejdřív vybrat složku, pak teprve pokračovat
                if (ready && !ask) after() else pickFolder = Pick(a, if (ready) Clouds.folder(a) else "", after)
                ui?.takeIf { it.phase == "login" }?.let { show(it.media, it.startMs, it.prepare) }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: android.content.ActivityNotFoundException) { vm.message = "V zařízení není prohlížeč pro přihlášení." }
            catch (e: Exception) { if (!e.message.isNullOrEmpty()) loginError = "Přihlášení se nepovedlo: ${vm.describeCloud(e)}" }
            finally { loggingIn = null; LoginService.stop(ctx) }
        }
    }

    // ---------------------------------------------------------------- složka v cloudu
    /** Otevřený výběr složky: [current] = kde data Kinosálu teď jsou ("" = ještě nikde), [done] = co po výběru. */
    class Pick(val acc: CloudAcc, val current: String, val done: () -> Unit)
    var pickFolder by mutableStateOf<Pick?>(null)
        private set
    var folderError by mutableStateOf("")
        private set
    var folderBusy by mutableStateOf(false)
        private set
    /** Nabídka ukládat do právě připojeného cloudu i databázi. */
    var askData by mutableStateOf<CloudAcc?>(null)

    private fun offerData(a: CloudAcc) { if (!DbIo.isCloud(NasSync.target(vm.store))) askData = a }

    fun useAsDefault(a: CloudAcc) { defaultCloud = a.type; folderRev++ }

    /** Jedna volba na všechno: cloud → (přihlášení) → složka pro databázi, metadata i videa na cestu. */
    fun choose(type: String, done: (CloudAcc) -> Unit) {
        val a = accounts.firstOrNull { it.type == type }
        if (a == null || Clouds.needsLogin(a)) { login(type, ask = a != null, done = done); return }
        folderBusy = true
        scope().launch {
            val ready = withContext(Dispatchers.IO) { runCatching { Clouds.setUp(a) } }
            folderBusy = false
            ready.onSuccess { pickFolder = Pick(a, if (it) Clouds.folder(a) else "") { done(a) } }
                .onFailure { loginError = vm.describeCloud(it) }
        }
    }

    fun closeFolder() {
        pickFolder = null
        folderError = ""
    }

    fun setFolder(p: Pick, path: String) {
        val a = p.acc
        if (p.current.isNotEmpty() && path == p.current) { closeFolder(); p.done(); return }
        folderBusy = true
        folderError = ""
        scope().launch {
            try {
                withContext(Dispatchers.IO) {
                    if (Clouds.setUp(a) && Away.items(a).any { it.state in setOf("uploading", "transcoding", "waiting") })
                        throw CloudError("Právě se nahrává video. Složku změňte, až bude hotové.")
                    Clouds.moveRoot(a, Clouds.target(path))
                }
                folderRev++
                closeFolder()
                p.done()
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { folderError = vm.describeCloud(e) }
            finally { folderBusy = false }
        }
    }

    fun cancelLogin() { loginCancel = true }

    fun logout(a: CloudAcc) {
        if (NasSync.target(vm.store)?.host == "cloud:${a.id}") {
            vm.message = "Na tomto účtu jsou data Kinosálu, nejdřív je přesuňte jinam."
            return
        }
        Clouds.remove(a.id)
        accounts = Clouds.all()
        items.clear()
    }

    // ---------------------------------------------------------------- co je v cloudu
    val items = mutableStateListOf<Pair<CloudAcc, AwayStatus>>()
    var itemsInfo by mutableStateOf("")
        private set

    fun loadItems() {
        if (accounts.isEmpty()) return
        itemsInfo = "Načítám…"
        scope().launch {
            val (l, e) = withContext(Dispatchers.IO) {
                var err = ""
                accounts.flatMap { a ->
                    try { Away.items(a).map { a to it } } catch (e: Exception) { err = "⚠ ${a.name}: ${vm.describeCloud(e)}"; emptyList() }
                } to err
            }
            folderRev++                     // složku mohlo mezitím přesunout jiné zařízení
            items.clear()
            items.addAll(l)
            itemsInfo = e.ifEmpty { if (l.isEmpty()) "Nic tu není." else "" }
        }
    }

    fun deleteItems(list: List<Pair<CloudAcc, AwayStatus>>) {
        itemsInfo = "Mažu…"
        scope().launch {
            withContext(Dispatchers.IO) {
                list.forEach { (a, s) -> AwayWorker.stop(ctx, s.id); try { Away.delete(a, s.id) } catch (_: Exception) {} }
            }
            loadItems()
        }
    }
}
