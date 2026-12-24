package cz.marek.kinosal

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.launch

// ======================================================================= Zdroje a nastavení (jako SourcesDialog v TV Watch)
@Composable
fun SettingsSheet(vm: AppVM, onDismiss: () -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var editSource by remember { mutableStateOf<SmbSource?>(null) }
    var newSource by remember { mutableStateOf(false) }
    var key by remember { mutableStateOf(vm.store.tmdbKey) }
    var keyStatus by remember { mutableStateOf("") }
    var autoplay by remember { mutableStateOf(vm.store.autoplayNext) }
    var autoDisc by remember { mutableStateOf(vm.store.autoDiscover) }
    var netSheet by remember { mutableStateOf(false) }
    var minSize by remember { mutableStateOf(vm.store.minSizeMb.toString()) }
    val v = vm.version
    val sources = remember(v, editSource, newSource) { vm.store.sources() }

    ModalBottomSheet(onDismissRequest = {
        if (key.trim() != vm.store.tmdbKey) vm.setTmdbKey(key)
        minSize.toIntOrNull()?.let { vm.store.minSizeMb = it }
        onDismiss()
    }, sheetState = state) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 32.dp)) {
            Text("Zdroje a nastavení", fontSize = 20.sp, fontWeight = FontWeight.Bold)

            Sect("Knihovna")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.scan() }, enabled = !vm.scanning) { Text("Aktualizovat knihovnu") }
                OutlinedButton(onClick = { vm.scan(force = true) }, enabled = !vm.scanning) { Text("Znovu stáhnout metadata") }
            }
            if (vm.scanStatus.isNotBlank()) Text(vm.scanStatus, fontSize = 11.sp, color = Dim)

            Sect("Samba zdroje")
            if (sources.isEmpty()) Text("Zatím žádný zdroj.", color = Dim)
            sources.forEach { s ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(s.name, fontWeight = FontWeight.Medium)
                        Text(s.display(), fontSize = 11.sp, color = Dim)
                    }
                    IconButton(onClick = { editSource = s }) { Icon(Icons.Default.Edit, "Upravit", tint = Dim) }
                    IconButton(onClick = { vm.removeSource(s.id) }) { Icon(Icons.Default.Delete, "Odebrat", tint = Bad) }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { netSheet = true }) { Text("🔍 Vyhledat v síti") }
                OutlinedButton(onClick = { newSource = true }) { Text("＋ Přidat ručně") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Hledat servery automaticky při spuštění (když nejsou zdroje)", modifier = Modifier.weight(1f), fontSize = 13.sp)
                Switch(checked = autoDisc, onCheckedChange = { autoDisc = it; vm.store.autoDiscover = it })
            }

            Sect("TMDB (plakáty, popisy, herci)")
            OutlinedTextField(value = key, onValueChange = { key = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                label = { Text("Klíč API (v3) nebo token (v4)") })
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = {
                    keyStatus = "Ověřuji…"
                    scope.launch {
                        keyStatus = try {
                            if (vm.verifyKey(key)) "✓ Klíč funguje" else "✗ Klíč nefunguje"
                        } catch (e: Exception) {
                            "✗ ${e.message}"
                        }
                    }
                }) { Text("Ověřit") }
                TextButton(onClick = { vm.setTmdbKey(key); keyStatus = "Uloženo" }) { Text("Uložit") }
                Text(keyStatus, fontSize = 12.sp, color = if (keyStatus.startsWith("✗")) Bad else Dim)
            }
            Text("Klíč je zdarma: účet na themoviedb.org → Nastavení → API → vytvořit klíč.", fontSize = 11.sp, color = Dim)
            Text("Jazyk metadat", fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("Čeština" to "cs-CZ", "Slovenština" to "sk-SK", "Angličtina" to "en-US").forEach { (n, c) ->
                    FilterChip(selected = vm.store.language == c, onClick = { vm.setLanguage(c) }, label = { Text(n) })
                }
            }

            Sect("Vzhled")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                (PALETTES.map { it.label to it.key } + ("Podle systému" to "system")).forEach { (n, c) ->
                    FilterChip(selected = vm.themeMode == c, onClick = { vm.setTheme(c) }, label = { Text(n) })
                }
            }
            Text("Zobrazení knihovny", fontSize = 13.sp, color = Dim)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                VIEW_MODES.forEach { (k, n) ->
                    FilterChip(selected = vm.viewMode == k, onClick = { vm.setView(k) }, label = { Text(n) })
                }
            }

            Sect("Přehrávání")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Automaticky přehrát další díl", modifier = Modifier.weight(1f))
                Switch(checked = autoplay, onCheckedChange = { autoplay = it; vm.store.autoplayNext = it })
            }
            var countdown by remember { mutableIntStateOf(vm.store.nextCountdown) }
            Text("Odpočet před dalším dílem", fontSize = 13.sp, color = Dim)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0 to "Hned", 5 to "5 s", 10 to "10 s", 15 to "15 s").forEach { (v, n) ->
                    FilterChip(selected = countdown == v, onClick = { countdown = v; vm.store.nextCountdown = v }, label = { Text(n) })
                }
            }
            var buffer by remember { mutableIntStateOf(vm.store.bufferSec) }
            Text("Vyrovnávací paměť (delší = méně sekání na slabé Wi-Fi, kratší = rychlejší start)", fontSize = 13.sp, color = Dim)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(1, 3, 5, 10).forEach { v ->
                    FilterChip(selected = buffer == v, onClick = { buffer = v; vm.store.bufferSec = v }, label = { Text("$v s") })
                }
            }

            Sect("Databáze sledování na NASu (společná s PC)")
            var sync by remember { mutableStateOf(vm.store.syncProgress) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Sdílet pokračování a zhlédnuté s PC verzí a dalšími zařízeními", modifier = Modifier.weight(1f))
                Switch(checked = sync, onCheckedChange = { sync = it; vm.store.syncProgress = it })
            }
            val shares = vm.store.sources().distinctBy { it.host.lowercase() to it.share.lowercase() }
            var tgt by remember { mutableStateOf(NasSync.target(vm.store)) }
            if (shares.size > 1) {
                Text("Kde je databáze (na PC musí být stejné sdílení):", fontSize = 13.sp, color = Dim)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    shares.forEach { s ->
                        FilterChip(selected = tgt?.host == s.host && tgt?.share == s.share,
                            onClick = { vm.store.putString("sync_target", s.id); tgt = NasSync.target(vm.store) },
                            label = { Text("${s.host}/${s.share}") })
                    }
                }
            }
            Text("Databáze: ${NasSync.label(tgt)}", fontSize = 12.sp, color = Dim)
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { vm.syncNow(manual = true) }) { Text("Sladit teď") }
                vm.syncStatus?.let { Text(it, fontSize = 12.sp, color = Dim) }
            }

            Sect("Stažené do telefonu")
            var dlSize by remember { mutableStateOf(Downloads.totalSize()) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Zabírají %.1f GB · volno %.1f GB".format(dlSize / 1e9, Downloads.freeSpace() / 1e9),
                    modifier = Modifier.weight(1f), fontSize = 13.sp)
                TextButton(onClick = { Downloads.deleteAll(); dlSize = 0; vm.bump() }) { Text("Smazat vše") }
            }
            OutlinedTextField(value = minSize, onValueChange = { minSize = it.filter { c -> c.isDigit() }.take(5) },
                singleLine = true, label = { Text("Ignorovat soubory menší než (MB)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.width(260.dp))
            Text("Obraz v obraze: při odchodu z aplikace během přehrávání se video přesune do malého okna.",
                fontSize = 11.sp, color = Dim, modifier = Modifier.padding(top = 6.dp))

            Sect("O aplikaci")
            val uri = androidx.compose.ui.platform.LocalUriHandler.current
            Text("Kinosál ${BuildConfig.VERSION_NAME} pro Android", fontWeight = FontWeight.Bold)
            Text("Přehrávač filmů a seriálů ze Samba serveru. Autor: Marek Chromý · licence GPL-2.0",
                fontSize = 12.sp, color = Dim)
            Text("Údaje o filmech, seriálech a hercích poskytuje The Movie Database (TMDB). " +
                "Tato aplikace používá TMDB API, ale není schválena ani certifikována společností TMDB.",
                fontSize = 12.sp, color = Dim, modifier = Modifier.padding(top = 6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { try { uri.openUri("https://www.themoviedb.org") } catch (_: Exception) {} }) { Text("themoviedb.org") }
                TextButton(onClick = { try { uri.openUri("https://github.com/krovak1/kinosal-android") } catch (_: Exception) {} }) { Text("GitHub") }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
    editSource?.let { s -> SourceDialog(vm, s, onDismiss = { editSource = null }) }
    if (newSource) SourceDialog(vm, null, onDismiss = { newSource = false })
    if (netSheet) NetworkSheet(vm, onDismiss = { netSheet = false },
        onPickedMany = { vm.addFoundSources(it); netSheet = false }) { picked ->
        vm.addFoundSource(picked)
        netSheet = false
    }
}

// ======================================================================= Samba zdroj
@Composable
fun SourceDialog(vm: AppVM, src: SmbSource?, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(src?.name ?: "") }
    var path by remember { mutableStateOf("") }
    var host by remember { mutableStateOf(src?.host ?: "") }
    var share by remember { mutableStateOf(src?.share ?: "") }
    var folder by remember { mutableStateOf(src?.path ?: "") }
    var user by remember { mutableStateOf(src?.user ?: "") }
    var pass by remember { mutableStateOf(src?.password ?: "") }
    var domain by remember { mutableStateOf(src?.domain ?: "") }
    var mac by remember { mutableStateOf(src?.mac ?: "") }
    var serverName by remember { mutableStateOf(src?.serverName ?: "") }
    var status by remember { mutableStateOf("") }
    var searchNet by remember { mutableStateOf(false) }

    fun parsePath(t: String) {
        var x = t.trim().removePrefix("smb://").replace('\\', '/').trim('/')
        if ('@' in x.substringBefore('/')) {
            val cred = x.substringBefore('/').substringBeforeLast('@')
            x = x.substringAfter('@')
            user = cred.substringBefore(':')
            if (':' in cred) pass = cred.substringAfter(':')
        }
        val parts = x.split('/').filter { it.isNotEmpty() }
        if (parts.isNotEmpty()) host = parts[0]
        if (parts.size > 1) share = parts[1]
        folder = parts.drop(2).joinToString("/")
    }

    fun build() = SmbSource(src?.id ?: "", name.trim().ifBlank { "$host/$share" }, host.trim(), share.trim(),
        folder.trim(), user.trim(), pass, domain.trim(), serverName = serverName, mac = mac.trim())

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (src == null) "Přidat Samba zdroj" else "Upravit zdroj") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Button(onClick = { searchNet = true }, modifier = Modifier.fillMaxWidth()) { Text("🔍  Vyhledat v síti") }
                Text("nebo vyplňte ručně:", fontSize = 11.sp, color = Dim, modifier = Modifier.padding(top = 6.dp))
                OutlinedTextField(name, { name = it }, label = { Text("Název (např. NAS – Filmy)") }, singleLine = true)
                OutlinedTextField(path, { path = it; parsePath(it) }, label = { Text("Cesta: smb://server/sdileni/slozka") }, singleLine = true)
                OutlinedTextField(host, { host = it }, label = { Text("Server (IP nebo název)") }, singleLine = true)
                OutlinedTextField(share, { share = it }, label = { Text("Sdílení") }, singleLine = true)
                OutlinedTextField(folder, { folder = it }, label = { Text("Složka (nepovinné)") }, singleLine = true)
                OutlinedTextField(user, { user = it }, label = { Text("Uživatel (prázdné = host)") }, singleLine = true)
                OutlinedTextField(pass, { pass = it }, label = { Text("Heslo") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                OutlinedTextField(domain, { domain = it }, label = { Text("Doména (většinou nepovinné)") }, singleLine = true)
                OutlinedTextField(mac, { mac = it }, label = { Text("MAC pro probuzení NAS (nepovinné)") },
                    placeholder = { Text("např. 00:11:32:AB:CD:EF") }, singleLine = true)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = {
                        status = "Připojuji…"
                        scope.launch { status = vm.testSource(build()) }
                    }, enabled = host.isNotBlank() && share.isNotBlank()) { Text("Otestovat připojení") }
                }
                if (status.isNotBlank()) Text(status, fontSize = 12.sp, color = if (status.startsWith("✗")) Bad else if (status.startsWith("✓")) Ok else Dim)
            }
        },
        confirmButton = {
            Button(onClick = { vm.saveSource(build()); onDismiss() }, enabled = host.isNotBlank() && share.isNotBlank()) { Text("Uložit") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Zrušit") } },
    )
    if (searchNet) {
        NetworkSheet(vm, onDismiss = { searchNet = false },
            onPickedMany = { list -> vm.addFoundSources(list); searchNet = false; onDismiss() }) { picked ->
            name = picked.name; host = picked.host; share = picked.share; folder = picked.path
            user = picked.user; pass = picked.password; domain = picked.domain; serverName = picked.serverName
            status = ""
            searchNet = false
        }
    }
}

// ======================================================================= Řazení a filtry (jako FilterSheet v TV Watch)
@Composable
fun FilterSheet(vm: AppVM, onDismiss: () -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val v = vm.version
    val shows = vm.tab == 2
    val genres = remember(v, vm.tab) {
        (if (shows) vm.lib.shows() else vm.lib.movies()).flatMap { it.genres }.distinct().sorted()
    }
    val sortIdx = if (shows) vm.sortShows else vm.sortMovies
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 32.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (shows) "Seriály – řazení a filtry" else "Filmy – řazení a filtry", fontSize = 20.sp,
                    fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = { vm.saveFilter(0); vm.filterGenre = null; vm.saveSort(vm.tab, 0) }) { Text("Vynulovat") }
            }
            if (vm.tab == 0) Text("Řazení a filtry platí pro záložky Filmy a Seriály.", color = Dim, fontSize = 12.sp)
            Sect("Zobrazení")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                VIEW_MODES.forEach { (k, n) ->
                    FilterChip(selected = vm.viewMode == k, onClick = { vm.setView(k) }, label = { Text(n) })
                }
            }
            Sect("Řazení")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Library.SORTS.forEachIndexed { i, t ->
                    FilterChip(selected = sortIdx == i, onClick = { vm.saveSort(vm.tab, i) }, label = { Text(t.first) })
                }
            }
            Sect("Stav")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Library.FILTERS.forEachIndexed { i, t ->
                    FilterChip(selected = vm.filterState == i, onClick = { vm.saveFilter(i) }, label = { Text(t) })
                }
            }
            if (genres.isNotEmpty()) {
                Sect("Žánr")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = vm.filterGenre == null, onClick = { vm.filterGenre = null }, label = { Text("Všechny") })
                    genres.forEach { g ->
                        FilterChip(selected = vm.filterGenre == g, onClick = { vm.filterGenre = g }, label = { Text(g) })
                    }
                }
            }
        }
    }
}

// ======================================================================= Opravit shodu / Najít v databázi
@Composable
fun FixMatchDialog(
    vm: AppVM,
    initialQuery: String,
    initialYear: Int?,
    initialKind: String,
    onDismiss: () -> Unit,
    onPick: (kind: String, id: Int, title: String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var q by remember { mutableStateOf(initialQuery) }
    var year by remember { mutableStateOf(initialYear?.toString() ?: "") }
    var kind by remember { mutableStateOf(initialKind) }
    var results by remember { mutableStateOf<List<Tmdb.SearchHit>>(emptyList()) }
    var stars by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var status by remember { mutableStateOf("") }

    fun go() {
        if (q.isBlank()) return
        if (vm.store.tmdbKey.isBlank()) {
            status = "Nejdřív nastavte TMDB klíč (Nastavení)."
            return
        }
        status = "Hledám…"
        scope.launch {
            try {
                val (res, st) = vm.smartSearch(q.trim(), year.toIntOrNull(), kind)
                results = res
                stars = st
                status = if (results.isEmpty()) "Nic nenalezeno – zkuste jiný (i anglický nebo slovenský) název."
                else "Nalezeno: ${results.size}" + if (st.isNotEmpty()) " · ★ = nejpravděpodobnější" else ""
            } catch (e: Exception) {
                status = "Chyba: ${e.message}"
            }
        }
    }
    LaunchedEffect(Unit) { if (q.isNotBlank() && vm.store.tmdbKey.isNotBlank()) go() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Najít v databázi") },
        text = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(q, { q = it }, singleLine = true, modifier = Modifier.weight(1f), label = { Text("Název") })
                    OutlinedTextField(year, { year = it.filter { c -> c.isDigit() }.take(4) }, singleLine = true,
                        modifier = Modifier.width(84.dp).padding(start = 6.dp), label = { Text("Rok") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(selected = kind == "movie", onClick = { kind = "movie" }, label = { Text("Film") })
                    FilterChip(selected = kind == "tv", onClick = { kind = "tv" }, label = { Text("Seriál") })
                    Button(onClick = { go() }) { Text("Hledat") }
                }
                if (status.isNotBlank()) Text(status, fontSize = 12.sp, color = Dim)
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(results, key = { "${it.kind}${it.id}" }) { r ->
                        Row(Modifier.fillMaxWidth().clickable { onPick(r.kind, r.id, r.title) }.padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(46.dp, 69.dp).clip(RoundedCornerShape(6.dp)).background(Surface2)) {
                                if (r.posterPath != null) AsyncImage(Tmdb.img(r.posterPath, "w92"), null,
                                    contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                            }
                            Column(Modifier.padding(start = 10.dp)) {
                                Text((if (r.id in stars) "★ " else "") + (if (r.year.isNotBlank()) "${r.title} (${r.year})" else r.title),
                                    fontWeight = FontWeight.Medium)
                                if (r.original.isNotBlank() && r.original != r.title) Text(r.original, fontSize = 12.sp, color = Dim)
                                if (r.overview.isNotBlank()) Text(r.overview, fontSize = 11.sp, color = Dim, maxLines = 2)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Zrušit") } },
    )
}

// ======================================================================= ruční úprava metadat
sealed class EditTarget {
    data class MovieT(val mediaId: Long) : EditTarget()
    data class ShowT(val showKey: String) : EditTarget()
}

@Composable
fun EditMetaDialog(vm: AppVM, target: EditTarget, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    // základ = TMDB (bez úprav), aktuální = s úpravami
    val (initKey, initBase, kind) = remember(target) {
        when (target) {
            is EditTarget.MovieT -> {
                val m = vm.store.media(target.mediaId)
                val base = m?.let { vm.lib.movieBase(it) } ?: Meta("movie", 0, m?.let { vm.lib.fileTitle(it) } ?: "", year = m?.yearGuess?.toString() ?: "")
                Triple(m?.let { vm.lib.movieKey(it) } ?: "", base, "movie")
            }
            is EditTarget.ShowT -> {
                val s = vm.store.show(target.showKey)
                val base = s?.let { vm.lib.showBase(it) } ?: Meta("tv", 0, s?.title ?: "")
                Triple(vm.lib.showOverrideKey(target.showKey), base, "tv")
            }
        }
    }
    var base by remember { mutableStateOf(initBase) }
    val cur = remember { base.withOverride(vm.store.override(initKey)) }
    var title by remember { mutableStateOf(cur.title) }
    var orig by remember { mutableStateOf(cur.originalTitle) }
    var year by remember { mutableStateOf(cur.year) }
    var genres by remember { mutableStateOf(cur.genres.joinToString(", ")) }
    var vote by remember { mutableStateOf(if (cur.vote > 0) "%.1f".format(cur.vote).replace(',', '.') else "") }
    var tagline by remember { mutableStateOf(cur.tagline) }
    var overview by remember { mutableStateOf(cur.overview) }
    var rematch by remember { mutableStateOf<Triple<String, Int, String>?>(null) }
    var findOpen by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }

    fun fill(m: Meta) {
        title = m.title; orig = m.originalTitle; year = m.year; genres = m.genres.joinToString(", ")
        vote = if (m.vote > 0) "%.1f".format(m.vote).replace(',', '.') else ""; tagline = m.tagline; overview = m.overview
    }

    fun buildOverride(): Override {
        val g = genres.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val vv = vote.replace(',', '.').toDoubleOrNull() ?: 0.0
        return Override(
            title = title.trim().takeIf { it != base.title },
            originalTitle = orig.trim().takeIf { it != base.originalTitle },
            year = year.trim().takeIf { it != base.year },
            genres = g.takeIf { it != base.genres },
            vote = vv.takeIf { kotlin.math.abs(it - base.vote) > 0.049 },
            tagline = tagline.trim().takeIf { it != base.tagline },
            overview = overview.trim().takeIf { it != base.overview },
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (kind == "tv") "Upravit seriál" else "Upravit film") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Button(onClick = { findOpen = true }) { Text("🔍  Najít v databázi…") }
                if (status.isNotBlank()) Text(status, fontSize = 12.sp, color = if (status.startsWith("✓")) Ok else Dim)
                OutlinedTextField(title, { title = it }, label = { Text("Název") }, singleLine = true)
                OutlinedTextField(orig, { orig = it }, label = { Text("Původní název") }, singleLine = true)
                Row {
                    OutlinedTextField(year, { year = it.filter { c -> c.isDigit() }.take(4) }, label = { Text("Rok") }, singleLine = true,
                        modifier = Modifier.width(100.dp), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    OutlinedTextField(vote, { vote = it.filter { c -> c.isDigit() || c == '.' || c == ',' }.take(4) }, label = { Text("Hodnocení") },
                        singleLine = true, modifier = Modifier.width(120.dp).padding(start = 8.dp),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                }
                OutlinedTextField(genres, { genres = it }, label = { Text("Žánry (oddělené čárkou)") }, singleLine = true)
                OutlinedTextField(tagline, { tagline = it }, label = { Text("Slogan") }, singleLine = true)
                OutlinedTextField(overview, { overview = it }, label = { Text("Popis") }, minLines = 4)
                Text(if (kind == "tv") "Úpravy platí pro celý seriál (všechny díly) a přežijí nové stažení metadat."
                else "Úpravy mají přednost před TMDB a přežijí nové stažení metadat.", fontSize = 11.sp, color = Dim)
            }
        },
        confirmButton = {
            Button(onClick = {
                val o = buildOverride()
                val r = rematch
                if (r != null) {
                    val ids = when (target) {
                        is EditTarget.MovieT -> vm.idsForMovie(target.mediaId)
                        is EditTarget.ShowT -> vm.idsForShow(target.showKey)
                    }
                    vm.store.setOverride(initKey, null)
                    vm.applyMatch(ids, r.first, r.second, r.third, fromScreen = vm.stack.isNotEmpty())
                    val newKey = if (r.first == "movie") "movie:${r.second}" else vm.lib.showOverrideKey("tmdb:${r.second}")
                    vm.saveOverride(newKey, o)
                } else {
                    vm.saveOverride(initKey, o)
                }
                onDismiss()
            }) { Text("Uložit") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { vm.saveOverride(initKey, null); onDismiss() }) { Text("Vrátit na TMDB") }
                TextButton(onClick = onDismiss) { Text("Zrušit") }
            }
        },
    )
    if (findOpen) {
        FixMatchDialog(vm, title.ifBlank { orig }, year.toIntOrNull(), kind, onDismiss = { findOpen = false }) { k, id, t ->
            findOpen = false
            status = "Načítám údaje…"
            scope.launch {
                try {
                    val m = vm.fetchMeta(k, id)
                    if (m != null) {
                        base = m
                        fill(m)
                        rematch = Triple(k, id, t)
                        status = "✓ ${m.title} (${m.year}) – po uložení se titul přepojí"
                    } else status = "Nic nenalezeno"
                } catch (e: Exception) {
                    status = "Chyba: ${e.message}"
                }
            }
        }
    }
}

// ======================================================================= úprava jednoho dílu
@Composable
fun EditEpisodeDialog(vm: AppVM, show: Show, e: MediaFile, onDismiss: () -> Unit) {
    val base = remember { vm.lib.episodeBase(show, e) }
    val cur = remember { vm.lib.episodeInfo(show, e) }
    var season by remember { mutableStateOf((e.season ?: 0).toString()) }
    var episode by remember { mutableStateOf((e.episode ?: 0).toString()) }
    var name by remember { mutableStateOf(cur.name) }
    var overview by remember { mutableStateOf(cur.overview) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Upravit díl") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(e.relPath, fontSize = 11.sp, color = Dim)
                Row {
                    OutlinedTextField(season, { season = it.filter { c -> c.isDigit() }.take(3) }, label = { Text("Řada") },
                        singleLine = true, modifier = Modifier.width(100.dp), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    OutlinedTextField(episode, { episode = it.filter { c -> c.isDigit() }.take(4) }, label = { Text("Díl") },
                        singleLine = true, modifier = Modifier.width(100.dp).padding(start = 8.dp),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
                OutlinedTextField(name, { name = it }, label = { Text("Název dílu") }, singleLine = true)
                OutlinedTextField(overview, { overview = it }, label = { Text("Popis") }, minLines = 3)
                Text("Číslo řady a dílu určuje, které údaje z TMDB se k dílu načtou.", fontSize = 11.sp, color = Dim)
            }
        },
        confirmButton = {
            Button(onClick = {
                val o = Override(
                    episodeName = name.trim().takeIf { it.isNotEmpty() && it != (base?.name ?: "") },
                    episodeOverview = overview.trim().takeIf { it.isNotEmpty() && it != (base?.overview ?: "") },
                )
                vm.editEpisode(e.id, season.toIntOrNull() ?: 0, episode.toIntOrNull() ?: 0, o)
                onDismiss()
            }) { Text("Uložit") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Zrušit") } },
    )
}

@Composable
fun Gap() = Box(Modifier.padding(4.dp))


// ======================================================================= návrhy shod
@Composable
fun SuggestDialog(vm: AppVM, onDismiss: () -> Unit) {
    val pending = remember { vm.pendingSuggestions() }
    val choice = remember { mutableStateMapOf<Long, Int>() }
    val checked = remember {
        mutableStateMapOf<Long, Boolean>().apply { pending.forEach { put(it.media.id, it.options.first().sim >= 0.62) } }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Návrhy shod") },
        text = {
            Column {
                Text("Nejpravděpodobnější tituly pro nerozpoznané soubory. Zaškrtnuté se přiřadí, ťuknutím na titul vyberete jinou možnost.",
                    fontSize = 12.sp, color = Dim)
                if (pending.isEmpty()) Text("Žádné návrhy – vzniknou při dalším skenování knihovny.",
                    modifier = Modifier.padding(top = 12.dp))
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(pending, key = { it.media.id }) { p ->
                        var open by remember { mutableStateOf(false) }
                        val sel = p.options[choice[p.media.id] ?: 0]
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked[p.media.id] == true, { checked[p.media.id] = it })
                            Column(Modifier.weight(1f)) {
                                Text(p.name, fontSize = 12.sp, color = Dim, maxLines = 1)
                                Box {
                                    Text("${sel.label}  ·  ${(sel.sim * 100).toInt()} %", fontWeight = FontWeight.Medium,
                                        modifier = Modifier.clickable { open = true }.padding(vertical = 2.dp))
                                    DropdownMenu(open, { open = false }) {
                                        p.options.forEachIndexed { i, o ->
                                            DropdownMenuItem(text = { Text("${o.label}  ·  ${(o.sim * 100).toInt()} %") }, onClick = {
                                                choice[p.media.id] = i
                                                checked[p.media.id] = true
                                                open = false
                                            })
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            val n = checked.count { it.value }
            Button(enabled = n > 0, onClick = {
                vm.applySuggestions(pending.filter { checked[it.media.id] == true }
                    .map { it.media to it.options[choice[it.media.id] ?: 0] })
                onDismiss()
            }) { Text("Použít ($n)") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Zavřít") } },
    )
}
