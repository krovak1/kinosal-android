package cz.marek.kinosal

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val TYPES = listOf("pcloud" to "pCloud", "onedrive" to "OneDrive")

/** Okno „Přes cloud“: výběr účtu, průběh nahrávání, přehrání. Zobrazuje se nad vším. */
@Composable
fun AwayDialogs(vm: AppVM) {
    val av = vm.away
    NotifyPermission(av)
    av.pickFolder?.let { FolderPicker(av, it) }
    av.askData?.let { a ->
        AlertDialog(
            onDismissRequest = { av.askData = null },
            title = { Text("Data Kinosálu") },
            text = { Text("Ukládat do stejné složky (${Clouds.folderLabel(a)}) i databázi, metadata a nastavení? Budou se slaďovat i mimo domov.") },
            confirmButton = { Button(onClick = { av.askData = null; vm.chooseSyncLocation(DbIo.source(a)) }) { Text("Ano") } },
            dismissButton = { TextButton(onClick = { av.askData = null }) { Text("Ne") } },
        )
    }
    val u = av.ui ?: return
    AlertDialog(
        onDismissRequest = { av.close() },
        title = { Text(u.title, fontSize = 19.sp, maxLines = 3, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (u.phase) {
                    "login" -> {
                        Text(if (u.prepare) "Video se dá předem uložit do cloudu a pak přehrát i mimo domov."
                            else "Domácí server odsud není vidět. Mimo domov umí Kinosál přehrávat přes pCloud nebo OneDrive.")
                        Text("Přihlaste se ke stejnému účtu, jaký má počítač doma v roli Server.", fontSize = 13.sp, color = Dim)
                        LoginError(av)
                        if (av.loggingIn != null) LoginWait(av)
                        else TYPES.forEach { (t, n) ->
                            OutlinedButton(onClick = { av.login(t) }, Modifier.fillMaxWidth()) { Text("☁  Přihlásit k $n") }
                        }
                    }
                    "check" -> { Text("Zjišťuji, jestli už video v cloudu je…"); LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    "choose" -> {
                        if (u.error.isNotEmpty()) Text(u.error, color = Bad)
                        Text((if (u.prepare) "" else "Domácí server odsud není vidět. ") +
                            "Počítač doma video nahraje do cloudu a odtud se přehraje. Chvíli to trvá, podle rychlosti připojení doma.")
                        av.accounts.forEach { a ->
                            Button(onClick = { av.request(a) }, Modifier.fillMaxWidth()) {
                                Text("☁  Nahrát do ${if (a.type == "pcloud") "pCloudu" else "OneDrivu"}")
                            }
                        }
                    }
                    "wait" -> {
                        val st = u.st
                        val quiet = st == null && System.currentTimeMillis() - u.since > Away.QUIET_MS
                        Text(when {
                            quiet -> "Server doma zatím neodpovídá. Je zapnutý, běží na něm Kinosál v roli Server a je přihlášený ke stejnému účtu? Požadavek na něj počká."
                            st == null -> "Požadavek odeslán, čekám na server doma…"
                            else -> st.text()
                        })
                        if (st != null && st.state != "waiting") LinearProgressIndicator(progress = { st.progress }, modifier = Modifier.fillMaxWidth())
                        else LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("Okno můžete zavřít. Až bude video připravené, telefon vás upozorní.", fontSize = 13.sp, color = Dim)
                        TextButton(onClick = { av.cancel() }) { Text("Zrušit nahrávání") }
                    }
                    "ready" -> {
                        Text("Připraveno k přehrání.")
                        TextButton(onClick = { av.cancel() }) { Text("Smazat z cloudu") }
                    }
                    "error" -> Text("Ke cloudu se teď nedá připojit. ${u.error}", color = Bad)
                }
                if (!u.prepare && u.phase in setOf("login", "choose", "error"))
                    TextButton(onClick = { av.direct() }) { Text("Zkusit přímo ze sítě") }
            }
        },
        confirmButton = {
            if (u.phase == "ready") Button(onClick = { av.play() }) { Text("▶  Přehrát") }
            else TextButton(onClick = { av.close() }) { Text("Zavřít") }
        },
        dismissButton = { if (u.phase == "ready") TextButton(onClick = { av.close() }) { Text("Zavřít") } },
    )
}

@Composable
private fun NotifyPermission(av: AwayVM) {
    if (android.os.Build.VERSION.SDK_INT < 33) return
    val ask = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(av.wantNotify) {
        if (av.wantNotify) {
            av.wantNotify = false
            try { ask.launch(android.Manifest.permission.POST_NOTIFICATIONS) } catch (_: Exception) {}
        }
    }
}

@Composable
private fun LoginError(av: AwayVM) { av.loginError?.let { Text(it, color = Bad, fontSize = 14.sp) } }

@Composable
private fun LoginWait(av: AwayVM) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SmallProgress()
        Text("Dokončete přihlášení v prohlížeči…", Modifier.weight(1f))
        TextButton(onClick = { av.cancelLogin() }) { Text("Zrušit") }
    }
}

/** Kam ukládat databázi: NAS, pCloud, nebo OneDrive (jako v AudioForge). */
@Composable
fun DbPicker(vm: AppVM, onDismiss: () -> Unit, onPicked: () -> Unit = {}) {
    var nas by remember { mutableStateOf(false) }
    val av = vm.away
    if (nas) {
        NetworkSheet(vm, onDismiss = onDismiss, pickFolder = true) { s -> vm.chooseSyncLocation(s); onPicked(); onDismiss() }
        return
    }
    // okno zůstává otevřené kvůli průběhu přihlášení; nad ním se pak ukáže výběr složky
    fun cloud(type: String) = av.choose(type) { a -> vm.chooseSyncLocation(DbIo.source(a)); onPicked(); onDismiss() }
    if (av.pickFolder != null) return
    AlertDialog(
        onDismissRequest = { av.cancelLogin(); onDismiss() },
        title = { Text("Kam ukládat data Kinosálu?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Rozkoukané, zhlédnuté, rozpoznané filmy a nastavení. V pCloudu nebo na OneDrivu jsou ve stejné složce i videa na " +
                    "cestu a všechno funguje i mimo domov. Na všech zařízeních (PC, telefon, tablet) vyberte totéž.", fontSize = 14.sp)
                LoginError(av)
                if (av.loggingIn != null) LoginWait(av) else {
                    TYPES.forEach { (t, n) ->
                        val a = av.accounts.firstOrNull { it.type == t }
                        OutlinedButton(onClick = { cloud(t) }, enabled = !av.folderBusy, modifier = Modifier.fillMaxWidth()) {
                            Text("☁  $n" + if (a != null && a.user.isNotEmpty()) " (${a.user})" else "", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    OutlinedButton(onClick = { nas = true }, Modifier.fillMaxWidth()) { Text("🖧  Složka na NASu (jen databáze)") }
                }
            }
        },
        confirmButton = { TextButton(onClick = { av.cancelLogin(); onDismiss() }) { Text("Zrušit") } },
    )
}

/** Nastavení → Mimo domov. */
@Composable
fun AwaySettings(vm: AppVM) {
    val av = vm.away
    Sect("Mimo domov (pCloud / OneDrive)")
    Text("Když telefon doma na wifi vidí server, hraje se přímo. Jinak počítač doma nahraje vybrané video do cloudu a odtud se přehraje. " +
        "Přihlaste se ke stejnému účtu jako na počítači.", fontSize = 12.sp, color = Dim)
    LoginError(av)
    if (av.loggingIn != null) LoginWait(av)
    TYPES.forEach { (t, n) ->
        val a = av.accounts.firstOrNull { it.type == t }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(n, fontWeight = FontWeight.Bold)
                Text(a?.user?.ifEmpty { "přihlášeno" } ?: "nepřihlášeno", fontSize = 12.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            // účet s daty Kinosálu se neodhlašuje, jen se k němu dá znovu přihlásit
            val data = a != null && NasSync.target(vm.store)?.host == "cloud:${a.id}"
            TextButton(onClick = { if (a != null && !data) av.logout(a) else av.login(t) }, enabled = av.loggingIn == null) {
                Text(if (data) "Přihlásit znovu" else if (a != null) "Odhlásit" else "Přihlásit")
            }
        }
        if (a != null) {
            val folder = remember(av.folderRev, a) { Clouds.folderLabel(a) }
            Text("Složka: $folder", fontSize = 13.sp, color = Dim)
        }
    }
    if (av.accounts.isEmpty()) return
    var def by remember(av.folderRev) { mutableStateOf(av.defaultCloud) }
    Text("Výchozí cloud (video se začne nahrávat hned, bez potvrzování)", modifier = Modifier.padding(top = 6.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("ask" to "Vždy se zeptat", "pcloud" to "pCloud", "onedrive" to "OneDrive", "space" to "Kde je víc místa").forEach { (k, n) ->
            FilterChip(selected = def == k, onClick = { def = k; av.defaultCloud = k }, label = { Text(n) })
        }
    }
    var pre by remember { mutableStateOf(vm.store.prefs.getBoolean("away_prefetch", true)) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("U seriálů chystat rovnou i další díl", Modifier.weight(1f))
        Switch(checked = pre, onCheckedChange = { pre = it; vm.store.prefs.edit().putBoolean("away_prefetch", it).apply() })
    }
    LaunchedEffect(av.accounts) { av.loadItems() }
    var askAll by remember { mutableStateOf(false) }
    FlowRow(verticalArrangement = Arrangement.Center) {
        Text("V cloudu", fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 14.dp, end = 12.dp))
        TextButton(onClick = { av.loadItems() }) { Text("Obnovit") }
        if (av.items.isNotEmpty()) TextButton(onClick = { askAll = true }) { Text("Smazat vše") }
    }
    if (av.itemsInfo.isNotEmpty()) Text(av.itemsInfo, fontSize = 13.sp, color = Dim)
    av.items.toList().forEach { p ->
        val (a, s) = p
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(s.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(listOf(s.text(), if (s.size > 0) fmtSize(s.size) else "", a.name).filter { it.isNotEmpty() }.joinToString(" · "),
                    fontSize = 12.sp, color = Dim)
            }
            TextButton(onClick = { av.deleteItems(listOf(p)) }) { Text("Smazat") }
        }
    }
    Text("Videa z cloudu maže server sám po 14 dnech (dá se změnit na počítači).", fontSize = 12.sp, color = Dim)
    if (askAll) AlertDialog(
        onDismissRequest = { askAll = false },
        title = { Text("Smazat vše z cloudu?") },
        text = { Text("Smažou se jen videa, která do cloudu nahrál Kinosál. Originály doma zůstanou.") },
        confirmButton = { Button(onClick = { askAll = false; av.deleteItems(av.items.toList()) }) { Text("Smazat vše") } },
        dismissButton = { TextButton(onClick = { askAll = false }) { Text("Zrušit") } },
    )
}

/** Výběr složky v pCloudu nebo na OneDrivu klikáním (jako v AudioForge). */
@Composable
private fun FolderPicker(av: AwayVM, p: AwayVM.Pick) {
    val a = p.acc
    var path by remember(p) { mutableStateOf(p.current) }
    var names by remember { mutableStateOf<List<String>?>(null) }
    var err by remember { mutableStateOf("") }
    var fresh by remember { mutableStateOf(setOf<String>()) }
    var newName by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(path) {
        names = null
        err = ""
        if (path in fresh) { names = emptyList(); return@LaunchedEffect }       // vznikne až při použití
        try { names = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Clouds.folders(a, path) } }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { names = emptyList(); err = e.message.orEmpty() }
    }
    androidx.activity.compose.BackHandler(path.isNotEmpty()) { path = path.substringBeforeLast('/', "") }
    AlertDialog(
        onDismissRequest = { if (!av.folderBusy) av.closeFolder() },
        title = { Text("Kam ukládat data Kinosálu?", fontSize = 19.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(a.name + " / " + path.replace("/", " / "), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxWidth().heightIn(max = 280.dp)) {
                    if (path.isNotEmpty()) item { FolderRow("↑  O složku výš") { path = path.substringBeforeLast('/', "") } }
                    val l = names
                    if (l == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    else items(l.size) { i -> FolderRow("📁  ${l[i]}") { path = "$path/${l[i]}".trim('/') } }
                }
                if (err.isNotEmpty()) Text(err, color = Bad, fontSize = 13.sp)
                TextButton(onClick = { newName = "" }) { Text("Nová složka") }
                Text(if (path.isNotEmpty() && path == p.current) "Tady data Kinosálu jsou: $path"
                    else "Databáze i videa na cestu se uloží do: ${Clouds.target(path)}", fontSize = 13.sp, color = Dim)
                if (av.folderError.isNotEmpty()) Text(av.folderError, color = Bad, fontSize = 13.sp)
                if (av.folderBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton = { Button(onClick = { av.setFolder(p, path) }, enabled = !av.folderBusy) { Text("Vybrat tuto složku") } },
        dismissButton = { TextButton(onClick = { av.closeFolder() }, enabled = !av.folderBusy) { Text("Zrušit") } },
    )
    newName?.let { n ->
        AlertDialog(
            onDismissRequest = { newName = null },
            title = { Text("Nová složka") },
            text = { androidx.compose.material3.OutlinedTextField(n, { newName = it }, singleLine = true, label = { Text("Název") }) },
            confirmButton = {
                Button(onClick = {
                    val c = n.replace('/', ' ').replace('\\', ' ').trim(' ', '.')
                    newName = null
                    if (c.isNotEmpty()) {
                        val n2 = "$path/$c".trim('/')
                        if (names?.contains(c) != true) fresh = fresh + n2
                        path = n2
                    }
                }) { Text("Vytvořit") }
            },
            dismissButton = { TextButton(onClick = { newName = null }) { Text("Zrušit") } },
        )
    }
}

@Composable
private fun FolderRow(text: String, onClick: () -> Unit) {
    Text(text, Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
}
