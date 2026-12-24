package cz.marek.kinosal

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderShared
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/** Štítek zdroje nálezu (jako štítek kvality v TV Watch). */
@Composable
fun SourceTag(text: String) {
    Text(text, fontSize = 10.sp, color = Accent, modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(Surface2)
        .padding(horizontal = 5.dp, vertical = 1.dp))
}

@Composable
fun ServerRow(s: FoundServer, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Default.Computer, null, tint = Accent, modifier = Modifier.size(32.dp))
        Column(Modifier.padding(start = 12.dp).weight(1f)) {
            Text(s.title, fontWeight = FontWeight.Medium)
            Text(listOf(s.ip, s.workgroup).filter { it.isNotBlank() && it != s.title }.joinToString(" · "), fontSize = 12.sp, color = Dim)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { s.sources.sorted().forEach { SourceTag(it) } }
    }
}

/**
 * Průvodce „Servery v síti“: seznam nalezených serverů → přihlášení → sdílení → složka.
 * [startWith] = rovnou přihlášení k vybranému serveru (karta „Přidat“ na Domů).
 */
@Composable
fun NetworkSheet(vm: AppVM, startWith: FoundServer? = null, onDismiss: () -> Unit, onPickedMany: ((List<SmbSource>) -> Unit)? = null,
                 pickFolder: Boolean = false, onPicked: (SmbSource) -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val servers by vm.discovery.servers.collectAsState()
    val running by vm.discovery.running.collectAsState()
    val status by vm.discovery.status.collectAsState()

    var server by remember { mutableStateOf(startWith) }
    var step by remember { mutableStateOf(if (startWith != null) "login" else "list") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var domain by remember { mutableStateOf("") }
    var guest by remember { mutableStateOf(false) }
    var rememberCred by remember { mutableStateOf(true) }
    var shares by remember { mutableStateOf<List<String>>(emptyList()) }
    var share by remember { mutableStateOf("") }
    var path by remember { mutableStateOf("") }
    var folders by remember { mutableStateOf<List<String>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var manualShare by remember { mutableStateOf("") }
    // označené složky (sdílení/cesta) – lze vybrat víc najednou, i z různých úrovní a sdílení
    val checked = remember { androidx.compose.runtime.mutableStateListOf<Pair<String, String>>() }

    LaunchedEffect(Unit) {
        if (startWith == null && !running && servers.isEmpty()) vm.discover()
    }

    fun chooseServer(s: FoundServer) {
        server = s
        val c = vm.store.cred(s.title)
        user = c?.user ?: ""
        pass = c?.password ?: ""
        domain = c?.domain ?: ""
        guest = c?.guest ?: false
        error = ""
        step = "login"
    }
    LaunchedEffect(startWith) { startWith?.let { chooseServer(it) } }

    fun loadFolders() {
        val s = server ?: return
        busy = true
        error = ""
        scope.launch {
            try {
                folders = vm.listFolders(s.ip, share, path, if (guest) "" else user, if (guest) "" else pass, domain)
            } catch (e: Exception) {
                folders = emptyList<String>()
                error = "Složky nelze načíst: ${e.message ?: e.javaClass.simpleName}"
            }
            busy = false
        }
    }

    fun login() {
        val s = server ?: return
        if (rememberCred) vm.store.saveCred(s.title, Store.Cred(user, pass, domain, guest))
        busy = true
        error = ""
        scope.launch {
            try {
                shares = vm.listShares(s.ip, if (guest) "" else user, if (guest) "" else pass, domain)
                step = "shares"
                if (shares.isEmpty()) error = "Server nevrátil žádné sdílení – zadejte název ručně."
            } catch (e: Exception) {
                error = "Sdílení nelze vypsat: ${e.message ?: e.javaClass.simpleName}\nZkontrolujte jméno a heslo, nebo zadejte název sdílení ručně."
                shares = emptyList<String>()
                step = "shares"
            }
            busy = false
        }
    }

    fun openShare(name: String) {
        share = name
        path = ""
        step = "folder"
        loadFolders()
    }

    fun mk(sh: String, p: String): SmbSource {
        val s = server!!
        val label = s.title + "/" + sh + if (p.isNotEmpty()) "/" + p.substringAfterLast('/') else ""
        return SmbSource("", label, s.ip, sh, p, if (guest) "" else user.trim(), if (guest) "" else pass,
            domain.trim(), serverName = s.name)
    }

    fun addChecked() {
        if (server == null || checked.isEmpty()) return
        val list = checked.map { (sh, p) -> mk(sh, p) }
        if (onPickedMany != null) onPickedMany(list) else list.forEach(onPicked)
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 28.dp)) {
            when (step) {
                // ---------------------------------------------------- seznam serverů
                "list" -> {
                    Text("Servery v síti", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    if (running) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 6.dp))
                    Text(status, fontSize = 11.sp, color = Dim)
                    LazyColumn(Modifier.heightIn(max = 420.dp)) {
                        items(servers, key = { it.ip }) { s -> ServerRow(s) { chooseServer(s) } }
                    }
                    if (!running && servers.isEmpty()) {
                        Text("Tip: telefon musí být ve stejné Wi-Fi jako server. Na Androidu 16+ povolte aplikaci přístup k místní síti.",
                            fontSize = 12.sp, color = Dim, modifier = Modifier.padding(vertical = 8.dp))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                        OutlinedButton(onClick = { vm.discover() }, enabled = !running) { Text("Hledat znovu") }
                        TextButton(onClick = onDismiss) { Text("Zadat ručně") }
                    }
                }
                // ---------------------------------------------------- přihlášení
                "login" -> {
                    val s = server
                    TextButton(onClick = { step = "list" }) { Text("‹ Servery v síti") }
                    Text(s?.title ?: "", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text(s?.ip ?: "", fontSize = 12.sp, color = Dim)
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                        Text("Host (bez hesla)", modifier = Modifier.weight(1f))
                        Switch(checked = guest, onCheckedChange = { guest = it })
                    }
                    if (!guest) {
                        OutlinedTextField(user, { user = it }, label = { Text("Uživatel") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(pass, { pass = it }, label = { Text("Heslo") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                        OutlinedTextField(domain, { domain = it }, label = { Text("Doména (nepovinné)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Zapamatovat přihlášení", modifier = Modifier.weight(1f))
                        Switch(checked = rememberCred, onCheckedChange = { rememberCred = it })
                    }
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 6.dp))
                    Button(onClick = { login() }, enabled = !busy && (guest || user.isNotBlank()), modifier = Modifier.padding(top = 8.dp)) {
                        Text("Pokračovat")
                    }
                }
                // ---------------------------------------------------- sdílení
                "shares" -> {
                    TextButton(onClick = { step = "login" }) { Text("‹ Přihlášení") }
                    Text("Sdílení na ${server?.title}", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    if (error.isNotBlank()) Text(error, fontSize = 12.sp, color = Bad, modifier = Modifier.padding(vertical = 4.dp))
                    LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        items(shares) { sh ->
                            val key = sh to ""
                            Row(Modifier.fillMaxWidth().clickable { openShare(sh) }.padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                if (!pickFolder) androidx.compose.material3.Checkbox(checked = key in checked, onCheckedChange = { on ->
                                    if (on) { if (key !in checked) checked.add(key) } else checked.remove(key)
                                })
                                Icon(Icons.Default.FolderShared, null, tint = Accent)
                                Text(sh, modifier = Modifier.padding(start = 12.dp).weight(1f), fontWeight = FontWeight.Medium)
                                Icon(Icons.Default.ChevronRight, "Otevřít", tint = Dim)
                            }
                        }
                    }
                    if (checked.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                            Button(onClick = { addChecked() }, enabled = !busy) { Text("Přidat označené (${checked.size})") }
                            TextButton(onClick = { checked.clear() }) { Text("Zrušit výběr") }
                        }
                    }
                    Text("Název sdílení ručně", fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(manualShare, { manualShare = it.trim('/', '\\', ' ') }, singleLine = true,
                            modifier = Modifier.weight(1f), placeholder = { Text("např. video") })
                        Spacer(Modifier.width(8.dp))
                        Button(onClick = { openShare(manualShare) }, enabled = manualShare.isNotBlank()) { Text("Otevřít") }
                    }
                }
                // ---------------------------------------------------- výběr složky
                else -> {
                    TextButton(onClick = { step = "shares" }) { Text("‹ Sdílení") }
                    Text(if (pickFolder) "Složka pro databázi sledování" else "Vyberte složky s videi", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text(if (pickFolder) "Otevřete složku, kde bude databáze (na PC a dalších zařízeních vyberte stejnou), a potvrďte."
                        else "Zaškrtnutím označíte víc složek najednou, klepnutím na název složku otevřete.",
                        fontSize = 12.sp, color = Dim)
                    Text("smb://${server?.title}/$share" + if (path.isNotEmpty()) "/$path" else "", fontSize = 12.sp, color = Dim)
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 6.dp))
                    if (error.isNotBlank()) Text(error, fontSize = 12.sp, color = Bad)
                    LazyColumn(Modifier.heightIn(max = 340.dp)) {
                        if (path.isNotEmpty()) {
                            item {
                                Row(Modifier.fillMaxWidth().clickable { path = path.substringBeforeLast('/', ""); loadFolders() }
                                    .padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Folder, null, tint = Dim)
                                    Text("‹ Nahoru", modifier = Modifier.padding(start = 12.dp), color = Dim)
                                }
                            }
                        }
                        items(folders) { f ->
                            val full = if (path.isEmpty()) f else "$path/$f"
                            val key = share to full
                            Row(Modifier.fillMaxWidth().clickable { path = full; loadFolders() }
                                .padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (!pickFolder) androidx.compose.material3.Checkbox(checked = key in checked, onCheckedChange = { on ->
                                    if (on) { if (key !in checked) checked.add(key) } else checked.remove(key)
                                })
                                Icon(Icons.Default.Folder, null, tint = Accent)
                                Text(f, modifier = Modifier.padding(start = 12.dp).weight(1f))
                                Icon(Icons.Default.ChevronRight, "Otevřít", tint = Dim)
                            }
                        }
                        if (!busy && folders.isEmpty() && error.isBlank()) item { Text("(žádné podsložky)", color = Dim, fontSize = 12.sp) }
                    }
                    if (checked.isNotEmpty()) {
                        Text("Označeno: " + checked.joinToString(", ") { (sh, p) -> if (p.isEmpty()) sh else p.substringAfterLast('/') },
                            fontSize = 12.sp, color = Dim, maxLines = 2, modifier = Modifier.padding(top = 6.dp))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 10.dp)) {
                        if (checked.isNotEmpty()) {
                            Button(onClick = { addChecked() }, enabled = !busy) { Text("Přidat označené (${checked.size})") }
                            TextButton(onClick = { checked.clear() }) { Text("Zrušit výběr") }
                        } else {
                            Button(onClick = {
                                if (server == null) return@Button
                                onPicked(mk(share, path))
                            }, enabled = !busy && error.isBlank()) {
                                Text(if (pickFolder) (if (path.isEmpty()) "Použít celé sdílení" else "Použít tuto složku")
                                    else if (path.isEmpty()) "Vybrat celé sdílení" else "Vybrat tuto složku")
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Karty nalezených serverů na prázdné obrazovce Domů. */
@Composable
fun DiscoveredCards(vm: AppVM, onAdd: (FoundServer) -> Unit) {
    val servers by vm.discovery.servers.collectAsState()
    val running by vm.discovery.running.collectAsState()
    val status by vm.discovery.status.collectAsState()
    LaunchedEffect(Unit) {
        if (vm.store.autoDiscover && !running && servers.isEmpty()) vm.discover()
    }
    Column(Modifier.fillMaxWidth().padding(top = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Servery v síti", fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            TextButton(onClick = { vm.discover() }, enabled = !running) { Text(if (running) "Hledám…" else "Hledat znovu") }
        }
        if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (status.isNotBlank()) Text(status, fontSize = 11.sp, color = Dim)
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            servers.forEach { s ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.width(220.dp)) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Computer, null, tint = Accent)
                            Column(Modifier.padding(start = 8.dp)) {
                                Text(s.title, fontWeight = FontWeight.Medium, maxLines = 1)
                                Text(s.ip, fontSize = 11.sp, color = Dim)
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(vertical = 6.dp)) {
                            s.sources.sorted().forEach { SourceTag(it) }
                        }
                        Button(onClick = { onAdd(s) }, modifier = Modifier.fillMaxWidth()) { Text("Přidat") }
                    }
                }
            }
        }
    }
}
