package cz.marek.kinosal

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Checkbox
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SortByAlpha
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.ViewHeadline
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Apps
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.produceState
import androidx.compose.material3.pulltorefresh.PullToRefreshBox

/** Android TV / Google TV (ovládání dálkovým ovladačem). */
fun isTv(ctx: android.content.Context): Boolean =
    (ctx.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_TYPE_MASK) ==
        android.content.res.Configuration.UI_MODE_TYPE_TELEVISION ||
        ctx.packageManager.hasSystemFeature("android.software.leanback")

@Composable
fun isTv(): Boolean = isTv(LocalContext.current)

/** Tablet / TV na šířku → knihovna vlevo a detail s videem vpravo. Telefon (i naležato) má jedno okno. */
@Composable
fun isWide(): Boolean {
    val c = LocalConfiguration.current
    val big = c.smallestScreenWidthDp >= 600 || isTv()
    return big && c.screenWidthDp >= 720 && c.screenWidthDp > c.screenHeightDp * 0.9f
}

/** Zvýraznění prvku vybraného dálkovým ovladačem / klávesnicí (na TV jinak není vidět, kde je výběr). */
fun Modifier.focusHighlight(): Modifier = composed {
    var f by remember { mutableStateOf(false) }
    this.onFocusChanged { f = it.isFocused || it.hasFocus }
        .then(if (f) Modifier.background(Accent.copy(alpha = 0.16f), RoundedCornerShape(8.dp))
            .border(BorderStroke(2.dp, Accent), RoundedCornerShape(8.dp)) else Modifier)
}

/** Minimální šířka plakátu v mřížce (TV a tablet větší). */
@Composable
fun posterMin(): androidx.compose.ui.unit.Dp {
    val c = LocalConfiguration.current
    return when {
        isTv() -> 150.dp
        c.smallestScreenWidthDp >= 600 -> 132.dp
        else -> 112.dp
    }
}

/** Video nahoře: přes celou šířku, ale nejvýš [maxFrac] výšky obrazovky (na tabletu/TV a telefonu naležato
 *  by jinak video zabralo celou obrazovku a na informace nezbylo místo). */
@Composable
fun TopPlayer(vm: AppVM, maxFrac: Float) {
    val c = LocalConfiguration.current
    val a = topAspect(vm)
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth().background(Color.Black)) {
        val maxH = (c.screenHeightDp * maxFrac).dp
        var w = maxWidth
        var h = w / a
        if (h > maxH) { h = maxH; w = h * a }
        Box(Modifier.fillMaxWidth().height(h), contentAlignment = Alignment.Center) {
            PlayerHost(vm, full = false, modifier = Modifier.width(w).height(h))
        }
    }
}

@Composable
fun App(vm: AppVM) {
    var showSettings by remember { mutableStateOf(false) }
    var showFilter by remember { mutableStateOf(false) }
    var addSource by remember { mutableStateOf(false) }

    BackHandler(enabled = vm.playerMode == "full" || vm.stack.isNotEmpty() || (vm.tab == 3 && vm.browseSourceId != null)) { vm.back() }

    val crash = vm.crashText
    if (crash != null) {
        CrashScreen(vm, crash)
        return
    }

    // první spuštění: kde na NASu má být databáze sledování (stejná složka na všech zařízeních)
    var askDb by remember(vm.version) { mutableStateOf(vm.askSyncLocation) }
    var pickDb by remember { mutableStateOf(false) }
    if (askDb) AlertDialog(
        onDismissRequest = { vm.syncAsked(); askDb = false },
        title = { Text("Databáze sledování") },
        text = {
            Text("Kam ukládat, kde jste skončili a co máte zhlédnuté? Může to být složka na NASu, pCloud nebo OneDrive. " +
                "Na všech zařízeních (PC, telefon, tablet) pak vyberte totéž a můžete pokračovat tam, kde jste přestali jinde.\n\n" +
                "Lze změnit kdykoli v Nastavení.")
        },
        confirmButton = { Button(onClick = { askDb = false; pickDb = true }) { Text("Vybrat") } },
        dismissButton = { TextButton(onClick = { vm.syncAsked(); askDb = false }) { Text("Teď ne") } },
    )
    if (pickDb) DbPicker(vm, onDismiss = { vm.syncAsked(); pickDb = false })
    AwayDialogs(vm)

    Surface(Modifier.fillMaxSize().background(bgBrush()), color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground) {
        Box(Modifier.fillMaxSize()) {
            val playerOn = vm.playerMode != "hidden" && vm.current != null
            if (vm.inPip || (playerOn && vm.playerMode == "full")) {
                // celá obrazovka / PiP: jen video
                PlayerHost(vm, full = true, modifier = Modifier.fillMaxSize())
            } else {
                Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                    val top = vm.stack.lastOrNull()
                    val cfg = LocalConfiguration.current
                    if (isWide() && (top != null || playerOn)) {
                        // tablet / TV: knihovna vlevo (užší), vpravo video nahoře a pod ním detail
                        val left = (cfg.screenWidthDp * 0.34f).coerceIn(320f, 460f).dp
                        Row(Modifier.fillMaxSize()) {
                            MainPane(vm, Modifier.width(left).fillMaxHeight(),
                                onSettings = { showSettings = true }, onFilter = { showFilter = true },
                                onAddSource = { addSource = true })
                            VerticalDivider(color = Surface2)
                            Column(Modifier.weight(1f).fillMaxHeight()) {
                                if (playerOn) TopPlayer(vm, maxFrac = 0.58f)
                                Box(Modifier.weight(1f).fillMaxWidth()) {
                                    if (top == null) WidePlaceholder() else ScreenContent(vm, top)
                                }
                            }
                        }
                    } else if (isWide()) {
                        // tablet / TV bez otevřeného detailu: knihovna přes celou šířku (víc plakátů vedle sebe)
                        MainPane(vm, Modifier.fillMaxSize(), onSettings = { showSettings = true },
                            onFilter = { showFilter = true }, onAddSource = { addSource = true })
                    } else {
                        // telefon: video nahoře přes celou šířku (naležato nejvýš 60 % výšky), pod ním informace
                        Column(Modifier.fillMaxSize()) {
                            if (playerOn) TopPlayer(vm, maxFrac = if (cfg.screenWidthDp > cfg.screenHeightDp) 0.6f else 0.45f)
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                if (top == null) {
                                    MainPane(vm, Modifier.fillMaxSize(), onSettings = { showSettings = true },
                                        onFilter = { showFilter = true }, onAddSource = { addSource = true })
                                } else {
                                    ScreenContent(vm, top)
                                }
                            }
                        }
                    }
                }
            }

            val msg = vm.message
            if (msg != null && !vm.inPip) {
                LaunchedEffect(msg) {
                    delay(5000)
                    if (vm.message == msg) vm.message = null
                }
                Snackbar(
                    modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp).safeDrawingPadding(),
                    action = { TextButton(onClick = { vm.message = null }) { Text("OK") } },
                ) { Text(msg) }
            }
        }
    }

    if (showSettings) SettingsSheet(vm, onDismiss = { showSettings = false })
    if (showFilter) FilterSheet(vm, onDismiss = { showFilter = false })
    if (addSource) SourceDialog(vm, null, onDismiss = { addSource = false })
    ItemMenuHost(vm)
}

@Composable
private fun WidePlaceholder() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Default.Movie, null, tint = Dim, modifier = Modifier.size(64.dp))
            Spacer(Modifier.height(8.dp))
            Text("Vyberte film nebo seriál", color = Dim)
        }
    }
}

@Composable
fun ScreenContent(vm: AppVM, s: Screen) {
    when (s) {
        is Screen.Movie -> MovieDetail(vm, s.mediaId)
        is Screen.Series -> SeriesDetail(vm, s.showKey)
        is Screen.Person -> PersonScreen(vm, s)
    }
}

// ======================================================================= hlavní panel (jako ChannelPane v TV Watch)
@Composable
fun MainPane(
    vm: AppVM,
    modifier: Modifier,
    onSettings: () -> Unit,
    onFilter: () -> Unit,
    onAddSource: () -> Unit,
) {
    Column(modifier) {
        // horní lišta jako TV Watch 4.0: hledání se rozbalí z ikony, vedle zobrazení, filtry, motiv, nastavení
        var searchOpen by remember { mutableStateOf(vm.query.isNotEmpty()) }
        var viewMenu by remember { mutableStateOf(false) }
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 4.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (searchOpen) {
                val fr = remember { androidx.compose.ui.focus.FocusRequester() }
                LaunchedEffect(Unit) { runCatching { fr.requestFocus() } }
                CompactSearch(vm.query, { vm.query = it }, Modifier.weight(1f).focusRequester(fr))
                IconButton(onClick = { vm.query = ""; searchOpen = false }) { Icon(Icons.Default.Close, "Zavřít hledání", tint = Dim) }
            } else {
                // název jen když je místo (na úzkém telefonu by z něj zbylo „K“)
                if (LocalConfiguration.current.screenWidthDp >= 420 || isWide()) {
                    Text("Kinosál", fontWeight = FontWeight.Bold, fontSize = 19.sp, maxLines = 1, overflow = TextOverflow.Clip,
                        modifier = Modifier.weight(1f).padding(start = 6.dp))
                } else Spacer(Modifier.weight(1f))
                IconButton(onClick = { searchOpen = true }) { Icon(Icons.Default.Search, "Hledat", tint = Dim) }
                Box {
                    IconButton(onClick = { viewMenu = true }) {
                        Icon(when (vm.viewMode) {
                            "small" -> Icons.Default.Apps
                            "list" -> Icons.AutoMirrored.Filled.ViewList
                            "compact" -> Icons.Default.ViewHeadline
                            else -> Icons.Default.GridView
                        }, "Zobrazení", tint = Dim)
                    }
                    DropdownMenu(expanded = viewMenu, onDismissRequest = { viewMenu = false }) {
                        VIEW_MODES.forEach { (k, n) ->
                            DropdownMenuItem(text = { Text(n, fontWeight = if (vm.viewMode == k) FontWeight.Bold else FontWeight.Normal) },
                                onClick = { vm.setView(k); viewMenu = false },
                                leadingIcon = {
                                    Icon(when (k) {
                                        "small" -> Icons.Default.Apps
                                        "list" -> Icons.AutoMirrored.Filled.ViewList
                                        "compact" -> Icons.Default.ViewHeadline
                                        else -> Icons.Default.GridView
                                    }, null, tint = if (vm.viewMode == k) Accent else Dim)
                                })
                        }
                    }
                }
                val active = (if (vm.filterState > 0) 1 else 0) + (if (vm.filterGenre != null) 1 else 0)
                IconButton(onClick = onFilter) {
                    BadgedBox(badge = { if (active > 0) Badge { Text("$active") } }) {
                        Icon(Icons.Default.FilterList, "Řazení a filtry", tint = if (active > 0) Accent else Dim)
                    }
                }
                IconButton(onClick = { if (vm.scanning) vm.cancelScan() else vm.scan() }) {
                    if (vm.scanning) Icon(Icons.Default.Stop, "Zastavit", tint = Accent)
                    else Icon(Icons.Default.Refresh, "Aktualizovat knihovnu", tint = Dim)
                }
                IconButton(onClick = { vm.setTheme(nextTheme(vm.themeMode)) }) { Icon(Icons.Default.Palette, "Motiv", tint = Dim) }
                IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, "Nastavení", tint = Dim) }
            }
        }
        TabRow(selectedTabIndex = vm.tab, containerColor = Color.Transparent) {
            listOf("Domů", "Filmy", "Seriály", "Složky").forEachIndexed { i, t ->
                Tab(selected = vm.tab == i, onClick = { vm.tab = i }, text = { Text(t) })
            }
        }
        if (vm.scanning) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (vm.scanStatus.isNotBlank()) {
            Text(vm.scanStatus, fontSize = 11.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp))
        }
        val v = vm.version   // čtení = přepočet při změně knihovny
        Box(Modifier.weight(1f)) {
            when {
                vm.query.isNotBlank() -> {
                    val q = vm.query
                    val items by produceState<List<PosterItem>?>(null, v, q) {
                        value = withContext(Dispatchers.Default) { Library.filter(vm.lib.movies() + vm.lib.shows(), 0, null, q) }
                    }
                    PosterGrid(vm, items, empty = "Nic nenalezeno.")
                }
                vm.tab == 0 -> HomeTab(vm, onAddSource = onAddSource, onSettings = onSettings)
                vm.tab == 3 -> FolderTab(vm)
                else -> {
                    val shows = vm.tab == 2
                    val sortIdx = if (shows) vm.sortShows else vm.sortMovies
                    val fState = vm.filterState
                    val fGenre = vm.filterGenre
                    val fCol = if (shows) 0 else vm.filterCollection?.first ?: 0
                    val items by produceState<List<PosterItem>?>(null, v, vm.tab, sortIdx, fState, fGenre, fCol) {
                        value = withContext(Dispatchers.Default) {
                            val all = if (shows) vm.lib.shows() else vm.lib.movies()
                            val (_, key, desc) = Library.SORTS[sortIdx.coerceIn(0, Library.SORTS.size - 1)]
                            val f = Library.filter(all, fState, fGenre, "", fCol)
                            if (fCol > 0) f else Library.sort(f, key, desc)      // kolekce podle roku
                        }
                    }
                    Column {
                        val col = vm.filterCollection
                        if (col != null && !shows) {
                            Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("Kolekce: ${col.second}", color = Accent, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                                TextButton(onClick = { vm.filterCollection = null }) { Text("Zrušit") }
                            }
                        }
                        val g = vm.filterGenre
                        if (g != null) {
                            Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("Žánr: $g", color = Accent, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                                TextButton(onClick = { vm.filterGenre = null }) { Text("Zrušit") }
                            }
                        }
                        PosterGrid(vm, items, empty = if (vm.store.sources().isEmpty()) "Přidejte Samba zdroj v Nastavení." else "Zatím tu nic není.")
                    }
                }
            }
        }
    }
}

// ======================================================================= Domů
@Composable
fun HomeTab(vm: AppVM, onAddSource: () -> Unit, onSettings: () -> Unit) {
    val v = vm.version
    val lay = vm.homeLayout
    val home by produceState<Pair<Boolean, List<HomeLayout.Row>>?>(null, v, lay) {
        value = withContext(Dispatchers.Default) {
            val empty = vm.store.allMedia().none { it.kind == "movie" || it.kind == "episode" }
            empty to HomeLayout.build(vm.lib, lay)
        }
    }
    val h = home
    if (h == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    if (h.first) {
        Welcome(vm, onAddSource, onSettings)
        return
    }
    var edit by remember { mutableStateOf(false) }
    var sugg by remember { mutableStateOf(false) }
    PullToRefreshBox(isRefreshing = vm.scanning, onRefresh = { vm.scan() }, modifier = Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
            for (row in h.second) {
                item(key = "${row.id}|${row.title}") {
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        Shelf(vm, row.title, row.items, play = row.play, onTitleLong = { menu = true })
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem(text = { Text("Posunout nahoru") }, onClick = { vm.moveHomeSection(row.id, -1); menu = false })
                            DropdownMenuItem(text = { Text("Posunout dolů") }, onClick = { vm.moveHomeSection(row.id, 1); menu = false })
                            DropdownMenuItem(text = { Text("Skrýt řadu") }, onClick = { vm.hideHomeSection(row.id); menu = false })
                            DropdownMenuItem(text = { Text("Upravit Domů…") }, onClick = { edit = true; menu = false })
                        }
                    }
                    if (row.id == "unmatched") {
                        TextButton(onClick = { sugg = true }, modifier = Modifier.padding(horizontal = 8.dp)) {
                            Text("✨  Návrhy shod pro nerozpoznané", color = Accent)
                        }
                    }
                }
            }
            item(key = "edit") {
                Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.Center) {
                    OutlinedButton(onClick = { edit = true }) { Text("✎  Upravit Domů") }
                }
                if (h.second.isEmpty()) Text("Všechny řady jsou skryté nebo prázdné – zapněte je v „Upravit Domů“.",
                    color = Dim, modifier = Modifier.padding(horizontal = 16.dp))
            }
        }
    }
    if (edit) HomeEditDialog(vm) { edit = false }
    if (sugg) SuggestDialog(vm) { sugg = false }
}

/** Upravit Domů: zapnout/vypnout řady, pořadí šipkami, řady podle žánru, výchozí. */
@Composable
fun HomeEditDialog(vm: AppVM, onDismiss: () -> Unit) {
    var lay by remember { mutableStateOf(vm.homeLayout) }
    val genres by produceState(emptyList<String>()) {
        value = withContext(Dispatchers.Default) {
            (vm.lib.movies() + vm.lib.shows()).flatMap { it.genres }.groupingBy { it }.eachCount()
                .entries.sortedByDescending { it.value }.map { it.key }
        }
    }
    var genreMenu by remember { mutableStateOf(false) }
    fun move(i: Int, d: Int) {
        val j = i + d
        if (j !in lay.indices) return
        val l = lay.toMutableList(); val t = l[i]; l[i] = l[j]; l[j] = t; lay = l
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Upravit Domů") },
        text = {
            Column {
                Text("Zaškrtnuté řady se zobrazí na Domů, pořadí změníte šipkami. Řadu jde skrýt i dlouhým stiskem jejího názvu.",
                    fontSize = 12.sp, color = Dim)
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    itemsIndexed(lay, key = { _, s -> s.id }) { i, s ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(s.on, { c -> lay = lay.map { if (it.id == s.id) it.copy(on = c) else it } })
                            Text(HomeLayout.name(s.id), modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            IconButton(onClick = { move(i, -1) }, enabled = i > 0) { Icon(Icons.Default.KeyboardArrowUp, "Nahoru") }
                            IconButton(onClick = { move(i, 1) }, enabled = i < lay.size - 1) { Icon(Icons.Default.KeyboardArrowDown, "Dolů") }
                            if (s.id.startsWith("genre:")) IconButton(onClick = { lay = lay.filter { it.id != s.id } }) {
                                Icon(Icons.Default.Close, "Odebrat")
                            }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box {
                        OutlinedButton(onClick = { genreMenu = true }, enabled = genres.isNotEmpty()) { Text("＋ Řada podle žánru") }
                        DropdownMenu(genreMenu, { genreMenu = false }) {
                            genres.filter { g -> lay.none { it.id == "genre:$g" } }.forEach { g ->
                                DropdownMenuItem(text = { Text(g) }, onClick = {
                                    lay = lay + HomeLayout.Sec("genre:$g", true)
                                    genreMenu = false
                                })
                            }
                        }
                    }
                    TextButton(onClick = { lay = HomeLayout.defaults() }) { Text("Výchozí") }
                }
            }
        },
        confirmButton = { Button(onClick = { vm.saveHomeLayout(lay); onDismiss() }) { Text("Uložit") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Zrušit") } },
    )
}

@Composable
private fun Welcome(vm: AppVM, onAddSource: () -> Unit, onSettings: () -> Unit) {
    var addFrom by remember { mutableStateOf<FoundServer?>(null) }
    val noSources = vm.store.sources().isEmpty()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.Center) {
        Text("Vítejte v Kinosálu", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(12.dp))
        if (vm.store.sources().isEmpty()) {
            Text("1. Přidejte sdílenou složku na Samba serveru (NAS, Windows sdílení…).", color = Dim)
        }
        if (vm.store.tmdbKey.isBlank()) {
            Text("2. Pro plakáty, popisy a herce vložte bezplatný klíč z themoviedb.org (Nastavení → TMDB).", color = Dim)
        }
        if (vm.store.sources().isNotEmpty() && vm.store.tmdbKey.isNotBlank()) {
            Text("Knihovna je zatím prázdná – aktualizujte ji tlačítkem ⟳.", color = Dim)
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onAddSource) { Text("Přidat Samba zdroj") }
            TextButton(onClick = onSettings) { Text("Nastavení") }
        }
        var restore by remember { mutableStateOf(false) }
        OutlinedButton(onClick = { restore = true }) { Text("⟲  Obnovit z databáze (NAS, cloud)") }
        Text("Máte Kinosál na PC nebo jiném zařízení? Vyberte, kde má databázi – převezme se nastavení, " +
            "zdroje, rozpoznané filmy, metadata, obrázky i rozkoukané.", fontSize = 12.sp, color = Dim)
        if (restore) DbPicker(vm, onDismiss = { restore = false })
        // automaticky nalezené servery jako karty „Přidat“
        if (noSources) DiscoveredCards(vm) { addFrom = it }
    }
    addFrom?.let { srv ->
        NetworkSheet(vm, startWith = srv, onDismiss = { addFrom = null },
            onPickedMany = { vm.addFoundSources(it); addFrom = null }) { picked ->
            vm.addFoundSource(picked)
            addFrom = null
        }
    }
}

@Composable
fun Shelf(vm: AppVM, title: String, items: List<PosterItem>, play: Boolean = false, onTitleLong: (() -> Unit)? = null) {
    val click: (PosterItem) -> Unit = { if (play) it.mediaId?.let { id -> vm.play(id, it.position) } else openItem(vm, it) }
    val mode = vm.viewMode
    Column(Modifier.padding(top = 12.dp)) {
        Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold,
            modifier = (if (onTitleLong != null) Modifier.combinedClickable(onClick = {}, onLongClick = onTitleLong) else Modifier)
                .padding(horizontal = 12.dp, vertical = 4.dp))
        when (mode) {
            "list", "compact" -> {
                // seznam: prvních pár položek pod sebou, zbytek po rozbalení
                var all by remember(title) { mutableStateOf(false) }
                val limit = if (mode == "list") 5 else 8
                val shown = if (all) items else items.take(limit)
                Column(Modifier.padding(horizontal = 6.dp)) {
                    shown.forEach { it ->
                        if (mode == "list") ListRowItem(it, onClick = { click(it) }, onLong = { vm.contextItem = it })
                        else CompactRowItem(it, onClick = { click(it) }, onLong = { vm.contextItem = it })
                    }
                    if (items.size > limit) {
                        TextButton(onClick = { all = !all }, modifier = Modifier.padding(start = 4.dp)) {
                            Text(if (all) "Méně" else "Zobrazit vše (${items.size})", color = Accent)
                        }
                    }
                }
            }
            else -> {
                val small = mode == "small"
                val w = if (small) posterMin() * 0.72f else posterMin() + 4.dp
                LazyRow(contentPadding = PaddingValues(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(if (small) 8.dp else 10.dp)) {
                    items(items, key = { it.key }) { it ->
                        PosterCard(it, Modifier.width(w), onClick = { click(it) }, onLong = { vm.contextItem = it }, small = small)
                    }
                }
            }
        }
    }
}

fun openItem(vm: AppVM, it: PosterItem) {
    when (it.type) {
        "movie" -> it.mediaId?.let { id -> vm.open(Screen.Movie(id)) }
        "show" -> it.showKey?.let { k -> vm.open(Screen.Series(k)) }
        "resume" -> it.mediaId?.let { id -> vm.play(id, it.position) }
        "collection" -> vm.showCollection(it.collectionId, it.title)
    }
}


// ======================================================================= mřížka plakátů
@Composable
fun PosterGrid(vm: AppVM, items: List<PosterItem>?, empty: String) {
    if (items == null) {                     // seznam se počítá na pozadí
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    PullToRefreshBox(isRefreshing = vm.scanning, onRefresh = { vm.scan() }, modifier = Modifier.fillMaxSize()) {
        if (items.isEmpty()) {
            // i prázdný stav musí jít posunout, jinak by tažení dolů nefungovalo
            LazyColumn(Modifier.fillMaxSize()) {
                item {
                    Box(Modifier.fillParentMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                        Text(empty, color = Dim, textAlign = TextAlign.Center)
                    }
                }
            }
            return@PullToRefreshBox
        }
        val mode = vm.viewMode
        when (mode) {
            "list", "compact" -> LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 96.dp),
            ) {
                items(items, key = { it.key }) { it ->
                    if (mode == "list") ListRowItem(it, onClick = { openItem(vm, it) }, onLong = { vm.contextItem = it })
                    else CompactRowItem(it, onClick = { openItem(vm, it) }, onLong = { vm.contextItem = it })
                }
            }
            else -> {
                val min = if (mode == "small") posterMin() * 0.7f else posterMin()
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(min),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 96.dp),
                    horizontalArrangement = Arrangement.spacedBy(if (mode == "small") 8.dp else 10.dp),
                    verticalArrangement = Arrangement.spacedBy(if (mode == "small") 8.dp else 12.dp),
                ) {
                    items(items, key = { it.key }) { it ->
                        PosterCard(it, Modifier.fillMaxWidth(), onClick = { openItem(vm, it) }, onLong = { vm.contextItem = it },
                            small = mode == "small")
                    }
                }
            }
        }
    }
}

/** Režimy zobrazení knihovny (Nastavení i Řazení a filtry). */
val VIEW_MODES = listOf("grid" to "Velké plakáty", "small" to "Malé plakáty", "list" to "Seznam", "compact" to "Kompaktní seznam")

private fun infoLine(item: PosterItem): String = buildList {
    if (item.year > 0) add(item.year.toString())
    if (item.vote > 0) add("★ %.1f".format(item.vote).replace('.', ','))
    if (item.runtime > 0) add(if (item.runtime >= 60) "${item.runtime / 60} h ${item.runtime % 60} min" else "${item.runtime} min")
}.joinToString(" · ").ifBlank { item.subtitle }

/** Řádek seznamu: malý plakát, název, rok · hodnocení · délka, žánry, průběh (jako řádek kanálu v TV Watch 4.0). */
@Composable
fun ListRowItem(item: PosterItem, onClick: () -> Unit, onLong: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp).clip(RoundedCornerShape(14.dp))
            .focusHighlight().combinedClickable(onClick = onClick, onLongClick = onLong)
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(54.dp, 81.dp).clip(RoundedCornerShape(10.dp)).background(Surface2)) {
            if (item.image != null) AsyncImage(Tmdb.img(item.image, "w154"), null, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize())
            else Text(item.title.take(2).uppercase(), color = Dim, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.Center))
            if (item.watched) {
                Box(Modifier.align(Alignment.TopEnd).padding(3.dp).size(16.dp).clip(CircleShape).background(Accent),
                    contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Check, "Zhlédnuto", tint = Color.White, modifier = Modifier.size(11.dp))
                }
            }
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(item.title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(infoLine(item), fontSize = 12.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (item.genres.isNotEmpty()) {
                Text(item.genres.take(3).joinToString(" · "), fontSize = 12.sp, color = Dim, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
            if (item.progress > 0f && item.progress < 1f) {
                Box(Modifier.padding(top = 6.dp).fillMaxWidth(0.6f).height(3.dp).clip(RoundedCornerShape(2.dp)).background(Surface2)) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(item.progress).background(Accent))
                }
            }
        }
        if (item.badge.isNotEmpty()) {
            Text(item.badge, fontSize = 11.sp, color = Color.White, fontWeight = FontWeight.Bold,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Accent).padding(horizontal = 7.dp, vertical = 2.dp))
        }
    }
}

/** Kompaktní řádek: jen text (hodí se pro velké knihovny a rychlé hledání očima). */
@Composable
fun CompactRowItem(item: PosterItem, onClick: () -> Unit, onLong: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 1.dp).clip(RoundedCornerShape(10.dp))
            .focusHighlight().combinedClickable(onClick = onClick, onLongClick = onLong)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(
            when { item.watched -> Accent; item.progress > 0f -> Accent.copy(alpha = 0.45f); else -> Surface2 }))
        Text(item.title, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = 10.dp))
        if (item.badge.isNotEmpty()) Text(item.badge + "  ", fontSize = 12.sp, color = Accent, fontWeight = FontWeight.Bold)
        if (item.year > 0) Text(item.year.toString(), fontSize = 12.sp, color = Dim)
        if (item.vote > 0) Text("  ★ %.1f".format(item.vote).replace('.', ','), fontSize = 12.sp, color = Dim)
    }
}

fun LazyGridScope.posterItems(vm: AppVM, items: List<PosterItem>) = viewItems(vm, items) { openItem(vm, it) }

/** Položky mřížky podle zvoleného zobrazení (seznamy zaberou celý řádek). */
fun LazyGridScope.viewItems(vm: AppVM, items: List<PosterItem>, onClick: (PosterItem) -> Unit) {
    val mode = vm.viewMode
    if (mode == "list" || mode == "compact") {
        items(items, key = { it.key }, span = { GridItemSpan(maxLineSpan) }) { it ->
            if (mode == "list") ListRowItem(it, onClick = { onClick(it) }, onLong = { if (it.type != "tmdb") vm.contextItem = it })
            else CompactRowItem(it, onClick = { onClick(it) }, onLong = { if (it.type != "tmdb") vm.contextItem = it })
        }
    } else {
        items(items, key = { it.key }) { it ->
            PosterCard(it, Modifier.fillMaxWidth(), onClick = { onClick(it) }, onLong = { if (it.type != "tmdb") vm.contextItem = it },
                small = mode == "small")
        }
    }
}

/** Šířka sloupce mřížky podle zobrazení. */
@Composable
fun gridMin(vm: AppVM): androidx.compose.ui.unit.Dp = if (vm.viewMode == "small") posterMin() * 0.7f else posterMin() - 8.dp

fun LazyGridScope.header(content: @Composable () -> Unit) {
    item(span = { GridItemSpan(maxLineSpan) }) { content() }
}

@Composable
fun PosterCard(item: PosterItem, modifier: Modifier, onClick: () -> Unit, onLong: () -> Unit = {}, small: Boolean = false) {
    val src = remember { MutableInteractionSource() }
    val focused by src.collectIsFocusedAsState()
    Column(modifier.combinedClickable(interactionSource = src, indication = null, onClick = onClick, onLongClick = onLong)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(12.dp)).background(Surface2)
                .then(if (focused) Modifier.border(BorderStroke(3.dp, Accent), RoundedCornerShape(12.dp)) else Modifier),
        ) {
            if (item.image != null) {
                AsyncImage(model = Tmdb.img(item.image, "w342"), contentDescription = item.title,
                    contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Text(item.title, color = Dim, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, fontSize = 13.sp,
                    modifier = Modifier.align(Alignment.Center).padding(8.dp))
            }
            if (item.progress > 0f && item.progress < 1f) {
                Box(Modifier.align(Alignment.BottomCenter).padding(8.dp).fillMaxWidth().height(4.dp)
                    .clip(RoundedCornerShape(2.dp)).background(Color(0xAA000000))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(item.progress).background(Accent))
                }
            }
            if (item.watched) {
                Box(Modifier.align(Alignment.TopEnd).padding(6.dp).size(22.dp).clip(CircleShape).background(Accent),
                    contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Check, "Zhlédnuto", tint = Color.White, modifier = Modifier.size(16.dp))
                }
            }
            if (item.badge.isNotEmpty()) {
                Text(item.badge, fontSize = 11.sp, color = Color.White, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.TopStart).padding(6.dp).clip(RoundedCornerShape(4.dp))
                        .background(Color(0xB3000000)).padding(horizontal = 6.dp, vertical = 1.dp))
            }
        }
        Text(item.title, fontWeight = FontWeight.Medium, fontSize = if (small) 11.sp else 13.sp, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
        if (item.subtitle.isNotBlank() && !small) {
            Text(item.subtitle, fontSize = 11.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

// ======================================================================= menu po dlouhém stisku (jako v TV Watch)
@Composable
fun ItemMenuHost(vm: AppVM) {
    val it = vm.contextItem ?: return
    var fix by remember { mutableStateOf(false) }
    var edit by remember { mutableStateOf(false) }
    val ids = remember(it) {
        when {
            it.type == "show" && it.showKey != null -> vm.idsForShow(it.showKey)
            it.mediaId != null && it.type == "movie" -> vm.idsForMovie(it.mediaId)
            it.mediaId != null -> listOf(it.mediaId)
            else -> emptyList()
        }
    }
    if (fix) {
        FixMatchDialog(vm, it.title, it.year.takeIf { y -> y > 0 }, if (it.type == "show") "tv" else "movie",
            onDismiss = { fix = false; vm.contextItem = null }) { kind, id, title ->
            vm.applyMatch(ids, kind, id, title, fromScreen = false)
            fix = false
            vm.contextItem = null
        }
        return
    }
    if (edit) {
        val target = if (it.type == "show") EditTarget.ShowT(it.showKey!!) else EditTarget.MovieT(it.mediaId!!)
        EditMetaDialog(vm, target, onDismiss = { edit = false; vm.contextItem = null })
        return
    }
    AlertDialog(
        onDismissRequest = { vm.contextItem = null },
        title = { Text(it.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                if (it.mediaId != null && it.type != "show") {
                    MenuRow("▶  Přehrát") { vm.contextItem = null; vm.play(it.mediaId, it.position.takeIf { p -> p > 0 }) }
                    if (vm.away.accounts.isNotEmpty()) MenuRow("☁  Připravit v cloudu") {
                        vm.contextItem = null; vm.store.media(it.mediaId)?.let { m -> vm.away.show(m, null, prepare = true) }
                    }
                }
                if (it.type == "movie" || it.type == "show") {
                    MenuRow("Zobrazit detail") { vm.contextItem = null; openItem(vm, it) }
                }
                MenuRow("✓  Označit jako zhlédnuté") { vm.setWatched(ids, true); vm.contextItem = null }
                MenuRow("○  Označit jako nezhlédnuté") { vm.setWatched(ids, false); vm.contextItem = null }
                if (it.type == "movie" || it.type == "show") {
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    MenuRow("✎  Upravit metadata…") { edit = true }
                    MenuRow("Opravit shodu…") { fix = true }
                }
            }
        },
        confirmButton = { TextButton(onClick = { vm.contextItem = null }) { Text("Zavřít") } },
    )
}

@Composable
fun MenuRow(text: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Text(text, modifier = Modifier.fillMaxWidth())
    }
}

/** Sekce v panelech (Sect z TV Watch). */
@Composable
fun Sect(text: String) {
    Text(text, color = Accent, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
}

@Composable
fun SmallProgress() {
    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
}

@Composable
fun ListPoster(item: PosterItem, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 1.dp).clip(RoundedCornerShape(14.dp))
        .focusHighlight().combinedClickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(46.dp, 69.dp).clip(RoundedCornerShape(6.dp)).background(Surface2)) {
            if (item.image != null) AsyncImage(Tmdb.img(item.image, "w92"), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        Column(Modifier.padding(start = 10.dp)) {
            Text(item.title, fontWeight = FontWeight.Medium)
            Text(item.subtitle, fontSize = 12.sp, color = Dim)
        }
    }
}

@Composable
fun CenterText(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(text, color = Dim) }
}

@Composable
fun SimpleList(items: List<PosterItem>, onClick: (PosterItem) -> Unit) {
    LazyColumn { items(items, key = { it.key }) { ListPoster(it) { onClick(it) } } }
}

/** Kompaktní vyhledávací pole (40 dp) – standardní OutlinedTextField je na telefonu zbytečně vysoký. */
@Composable
fun CompactSearch(value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    androidx.compose.foundation.text.BasicTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        textStyle = androidx.compose.ui.text.TextStyle(color = scheme.onSurface, fontSize = 14.sp),
        cursorBrush = androidx.compose.ui.graphics.SolidColor(Accent),
        modifier = modifier.height(40.dp),
        decorationBox = { inner ->
            Row(
                Modifier.fillMaxSize().clip(RoundedCornerShape(20.dp)).background(Surface2).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.Search, null, tint = Dim, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Box(Modifier.weight(1f)) {
                    if (value.isEmpty()) Text("Hledat…", color = Dim, fontSize = 14.sp, maxLines = 1)
                    inner()
                }
                if (value.isNotEmpty()) {
                    Icon(Icons.Default.Close, "Smazat", tint = Dim,
                        modifier = Modifier.size(18.dp).clickable { onChange("") })
                }
            }
        },
    )
}


/** Okno nahoře má tvar videa (širokoúhlý film = nižší okno bez černých pruhů). */
fun topAspect(vm: AppVM): Float {
    val a = vm.videoAspect
    return if (a.isNaN() || a <= 0f) 16f / 9f else a.coerceIn(4f / 3f, 2.4f)
}
