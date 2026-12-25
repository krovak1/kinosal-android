package cz.marek.kinosal

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage

// ======================================================================= společná hlavička
@Composable
fun DetailHero(vm: AppVM, info: Meta, fallbackTitle: String, extra: List<String>) {
    val wide = isWide()
    val compact = vm.playerMode == "top"          // pod videem nahoře šetřit místem
    Box(Modifier.fillMaxWidth().height(if (compact) 180.dp else if (wide) 300.dp else 250.dp)) {
        if (info.backdropPath != null) {
            AsyncImage(Tmdb.img(info.backdropPath, "w780"), null, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().alpha(0.5f))
        }
        val bg = MaterialTheme.colorScheme.background
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(bg.copy(alpha = 0.2f), bg))))
        IconButton(onClick = { vm.back() }, modifier = Modifier.padding(4.dp).align(Alignment.TopStart)) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zpět")
        }
        Row(Modifier.align(Alignment.BottomStart).padding(16.dp), verticalAlignment = Alignment.Bottom) {
            Box(Modifier.size(if (compact) 80.dp else if (wide) 130.dp else 104.dp, if (compact) 120.dp else if (wide) 195.dp else 156.dp)
                .clip(RoundedCornerShape(10.dp)).background(Surface2)) {
                if (info.posterPath != null) {
                    AsyncImage(Tmdb.img(info.posterPath, "w342"), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                } else {
                    Text(info.title.ifBlank { fallbackTitle }, color = Dim, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
                        modifier = Modifier.align(Alignment.Center).padding(6.dp), fontSize = 12.sp)
                }
            }
            Column(Modifier.padding(start = 14.dp)) {
                Text(info.title.ifBlank { fallbackTitle }, fontSize = 22.sp, fontWeight = FontWeight.Bold, lineHeight = 26.sp)
                if (info.originalTitle.isNotBlank() && info.originalTitle != info.title) {
                    Text(info.originalTitle, color = Dim, fontSize = 13.sp)
                }
                val parts = listOf(info.year) + extra + listOf(info.certification, if (info.vote > 0) "★ %.1f".format(info.vote) else "")
                Text(parts.filter { it.isNotBlank() }.joinToString("  ·  "), fontSize = 13.sp, color = MaterialTheme.colorScheme.onBackground)
            }
        }
    }
}

@Composable
fun GenreChips(vm: AppVM, info: Meta) {
    if (info.genres.isEmpty()) return
    FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        info.genres.forEach { g ->
            AssistChip(onClick = { vm.showGenre(g, info.kind) }, label = { Text(g) })
        }
    }
}

@Composable
fun PeopleLine(vm: AppVM, label: String, people: List<PersonRef>) {
    if (people.isEmpty()) return
    FlowRow(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalArrangement = Arrangement.Center) {
        Text("$label: ", color = Dim, fontSize = 13.sp)
        people.forEachIndexed { i, p ->
            Text(p.name + if (i < people.size - 1) ", " else "", color = Accent, fontSize = 13.sp,
                modifier = Modifier.clickable { vm.open(Screen.Person(p.id, p.name, null)) })
        }
    }
}

@Composable
fun CastRow(vm: AppVM, cast: List<CastMember>) {
    if (cast.isEmpty()) return
    Text("Herci", fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 6.dp))
    LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        items(cast) { c ->
            Column(Modifier.width(84.dp).focusHighlight().clickable { vm.open(Screen.Person(c.id, c.name, c.profilePath)) },
                horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(72.dp).clip(CircleShape).background(Surface2), contentAlignment = Alignment.Center) {
                    if (c.profilePath != null) {
                        AsyncImage(Tmdb.img(c.profilePath, "w185"), c.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    } else {
                        Text(c.name.split(" ").take(2).joinToString("") { it.take(1) }, color = Dim, fontWeight = FontWeight.Bold)
                    }
                }
                Text(c.name, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                Text(c.character, fontSize = 11.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            }
        }
    }
}

// ======================================================================= film
@Composable
fun MovieDetail(vm: AppVM, mediaId: Long) {
    val v = vm.version
    val m = remember(v, mediaId) { vm.store.media(mediaId) }
    if (m == null) {
        CenterText("Soubor už v knihovně není.")
        return
    }
    val info = remember(v, mediaId) { vm.lib.movieInfo(m) }
    val files = remember(v, mediaId) { vm.idsForMovie(mediaId).mapNotNull { vm.store.media(it) }.sortedByDescending { it.size } }
    var sel by remember(mediaId) { mutableStateOf(files.firstOrNull()?.id ?: mediaId) }
    val prog = remember(v, sel) { vm.store.progress(sel) }
    var fix by remember { mutableStateOf(false) }
    var edit by remember { mutableStateOf(false) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 110.dp)) {
        item { DetailHero(vm, info, vm.lib.fileTitle(m), listOf(fmtRuntime(info.runtime))) }
        item {
            FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val pos = if (prog != null && prog.inProgress) prog.position else 0L
                if (vm.current?.id == sel) {
                    Button(onClick = { vm.expand() }) { Icon(Icons.Default.PlayArrow, null); Text("Hraje – celá obrazovka") }
                } else {
                    Button(onClick = { vm.play(sel, pos) }) {
                        Icon(Icons.Default.PlayArrow, null)
                        Text(if (pos > 0) "Pokračovat od ${fmtTime(pos)}" else "Přehrát")
                    }
                    if (pos > 0) OutlinedButton(onClick = { vm.play(sel, 0) }) { Icon(Icons.Default.Replay, null); Text("Od začátku") }
                }
                val watched = prog?.watched == true
                OutlinedButton(onClick = { vm.setWatched(files.map { it.id }, !watched) }) {
                    Text(if (watched) "✓ Zhlédnuto" else "○ Zhlédnuto")
                }
                OutlinedButton(onClick = { edit = true }) { Icon(Icons.Default.Edit, null); Text("Upravit") }
                OutlinedButton(onClick = { fix = true }) { Text("Opravit shodu") }
                store_m(vm, sel)?.let { f -> DownloadButton(vm, f); CloudButton(vm, f) }
                IconButton(onClick = { vm.refreshMeta(Screen.Movie(mediaId)) }) { Icon(Icons.Default.Refresh, "Znovu stáhnout metadata", tint = Dim) }
            }
        }
        item {
            if (info.tagline.isNotBlank()) {
                Text(info.tagline, color = Dim, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            }
            Text(info.overview.ifBlank { if (m.tmdbId == null) "Bez metadat – použijte „Opravit shodu“ nebo nastavte TMDB klíč." else "Popis není k dispozici." },
                fontSize = 15.sp, lineHeight = 21.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            GenreChips(vm, info)
            PeopleLine(vm, "Režie", info.directors)
        }
        item { CastRow(vm, info.cast) }
        item {
            Column(Modifier.padding(16.dp)) {
                if (files.size > 1) Text("Verze (klepnutím vyberte):", color = Dim, fontSize = 12.sp)
                files.forEach { f ->
                    Text((if (f.id == sel && files.size > 1) "▶ " else "📁 ") + "${f.relPath} · ${fmtSize(f.size)}",
                        fontSize = 12.sp, color = if (f.id == sel) MaterialTheme.colorScheme.onBackground else Dim,
                        modifier = Modifier.clickable { sel = f.id }.padding(vertical = 3.dp))
                }
            }
        }
    }
    if (fix) {
        FixMatchDialog(vm, m.titleGuess.ifBlank { info.title }, m.yearGuess, "movie", onDismiss = { fix = false }) { kind, id, title ->
            vm.applyMatch(files.map { it.id }, kind, id, title, fromScreen = true)
            fix = false
        }
    }
    if (edit) EditMetaDialog(vm, EditTarget.MovieT(mediaId), onDismiss = { edit = false })
}

// ======================================================================= seriál
@Composable
fun SeriesDetail(vm: AppVM, showKey: String) {
    val v = vm.version
    val show = remember(v, showKey) { vm.store.show(showKey) }
    if (show == null) {
        CenterText("Seriál už v knihovně není.")
        return
    }
    val info = remember(v, showKey) { vm.lib.showInfo(show) }
    val eps = remember(v, showKey) { vm.store.episodes(showKey) }
    val prog = remember(v, showKey) { vm.store.allProgress() }
    val seasons = remember(eps) { eps.map { it.season ?: 0 }.distinct().sorted() }
    val next = remember(eps, prog) {
        eps.firstOrNull { prog[it.id]?.inProgress == true }
            ?: eps.getOrNull(eps.indexOfLast { prog[it.id]?.watched == true } + 1)
            ?: eps.firstOrNull()
    }
    var seasonIdx by remember(showKey) { mutableIntStateOf(maxOf(0, seasons.indexOf(next?.season ?: 0))) }
    if (seasonIdx >= seasons.size) seasonIdx = 0
    var menuFor by remember { mutableStateOf<MediaFile?>(null) }
    var fixIds by remember { mutableStateOf<List<Long>?>(null) }
    var editShow by remember { mutableStateOf(false) }
    var editEp by remember { mutableStateOf<MediaFile?>(null) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 110.dp)) {
        item { DetailHero(vm, info, show.title, listOf(info.networks.take(2).joinToString(", "))) }
        item {
            FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val playingHere = vm.current?.takeIf { c -> eps.any { it.id == c.id } }
                if (playingHere != null) {
                    Button(onClick = { vm.expand() }) {
                        Icon(Icons.Default.PlayArrow, null)
                        Text("Hraje ${episodeCode(playingHere)} – celá obrazovka")
                    }
                } else if (next != null) {
                    val p = prog[next.id]
                    val pos = if (p != null && p.inProgress) p.position else 0L
                    Button(onClick = { vm.play(next.id, pos) }) {
                        Icon(Icons.Default.PlayArrow, null)
                        Text((if (pos > 0) "Pokračovat " else "Přehrát ") + episodeCode(next))
                    }
                    CloudButton(vm, next)
                }
                val allW = eps.isNotEmpty() && eps.all { prog[it.id]?.watched == true }
                OutlinedButton(onClick = { vm.setWatched(eps.map { it.id }, !allW) }) { Text(if (allW) "✓ Vše zhlédnuto" else "○ Vše zhlédnuto") }
                OutlinedButton(onClick = { editShow = true }) { Icon(Icons.Default.Edit, null); Text("Upravit") }
                OutlinedButton(onClick = { fixIds = eps.map { it.id } }) { Text("Opravit shodu") }
                IconButton(onClick = { vm.refreshMeta(Screen.Series(showKey)) }) { Icon(Icons.Default.Refresh, "Znovu stáhnout metadata", tint = Dim) }
            }
        }
        item {
            Text(info.overview.ifBlank { "Popis není k dispozici." }, fontSize = 15.sp, lineHeight = 21.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            GenreChips(vm, info)
            PeopleLine(vm, "Tvůrci", info.directors)
        }
        if (seasons.isNotEmpty()) {
            item {
                ScrollableTabRow(selectedTabIndex = seasonIdx, edgePadding = 12.dp, containerColor = Color.Transparent) {
                    seasons.forEachIndexed { i, s ->
                        val n = eps.count { (it.season ?: 0) == s }
                        Tab(selected = i == seasonIdx, onClick = { seasonIdx = i },
                            text = { Text(if (s == 0) "Speciály ($n)" else "$s. řada ($n)") })
                    }
                }
            }
        }
        val cur = seasons.getOrNull(seasonIdx) ?: 0
        items(eps.filter { (it.season ?: 0) == cur }, key = { it.id }) { e ->
            EpisodeRow(vm, show, e, prog[e.id], info, onClick = {
                val p = prog[e.id]
                vm.play(e.id, if (p != null && p.inProgress) p.position else 0L)
            }, onLong = { menuFor = e })
        }
        item { CastRow(vm, info.cast) }
    }

    menuFor?.let { e ->
        val em = vm.lib.episodeInfo(show, e)
        val watched = prog[e.id]?.watched == true
        AlertDialog(
            onDismissRequest = { menuFor = null },
            title = { Text(listOf(episodeCode(e), em.name).filter { it.isNotBlank() }.joinToString(" – ")) },
            text = {
                Column {
                    MenuRow("▶  Přehrát") { menuFor = null; vm.play(e.id) }
                    MenuRow("↺  Přehrát od začátku") { menuFor = null; vm.play(e.id, 0) }
                    MenuRow(if (watched) "○  Označit jako nezhlédnuté" else "✓  Označit jako zhlédnuté") {
                        vm.setWatched(listOf(e.id), !watched); menuFor = null
                    }
                    MenuRow("✎  Upravit díl…") { editEp = e; menuFor = null }
                    val dl = vm.downloading[e.id]
                    when {
                        dl != null -> MenuRow("✕  Zrušit stahování (${(dl * 100).toInt()} %)") { vm.cancelDownload(e); menuFor = null }
                        vm.isDownloaded(e) -> MenuRow("🗑  Smazat stažený díl z telefonu") { vm.deleteDownload(e); menuFor = null }
                        else -> MenuRow("⬇  Stáhnout do telefonu") { vm.download(e); menuFor = null }
                    }
                    if (vm.away.accounts.isNotEmpty()) MenuRow("☁  Připravit v cloudu") { menuFor = null; vm.away.show(e, null, prepare = true) }
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    Sect("Celý seriál")
                    MenuRow("✎  Upravit metadata seriálu…") { editShow = true; menuFor = null }
                    MenuRow("Opravit shodu seriálu…") { fixIds = eps.map { it.id }; menuFor = null }
                    MenuRow("✓  Označit celý seriál jako zhlédnutý") { vm.setWatched(eps.map { it.id }, true); menuFor = null }
                    MenuRow("Přesunout jen tento díl do jiného seriálu…") { fixIds = listOf(e.id); menuFor = null }
                }
            },
            confirmButton = { TextButton(onClick = { menuFor = null }) { Text("Zavřít") } },
        )
    }
    fixIds?.let { ids ->
        FixMatchDialog(vm, show.title, null, "tv", onDismiss = { fixIds = null }) { kind, id, title ->
            val whole = ids.size == eps.size
            vm.applyMatch(ids, kind, id, title, fromScreen = whole)
            fixIds = null
        }
    }
    if (editShow) EditMetaDialog(vm, EditTarget.ShowT(showKey), onDismiss = { editShow = false })
    editEp?.let { e -> EditEpisodeDialog(vm, show, e, onDismiss = { editEp = null }) }
}

@Composable
fun EpisodeRow(vm: AppVM, show: Show, e: MediaFile, p: Progress?, info: Meta, onClick: () -> Unit, onLong: () -> Unit) {
    val em = vm.lib.episodeInfo(show, e)
    val nowPlaying = vm.current?.id == e.id
    Row(Modifier.fillMaxWidth()
        .background(if (nowPlaying) Accent.copy(alpha = 0.14f) else Color.Transparent)
        .focusHighlight().combinedClickable(onClick = onClick, onLongClick = onLong).padding(horizontal = 12.dp, vertical = 8.dp)) {
        Box(Modifier.size(150.dp, 84.dp).clip(RoundedCornerShape(8.dp)).background(Surface2)) {
            val img = em.stillPath ?: info.backdropPath
            if (img != null) AsyncImage(Tmdb.img(img, "w300"), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            else Text(episodeCode(e), color = Dim, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.Center))
            val f = p?.fraction ?: 0f
            if (f > 0f && f < 1f) {
                Box(Modifier.align(Alignment.BottomCenter).padding(6.dp).fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color(0xAA000000))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(f).background(Accent))
                }
            }
            if (p?.watched == true) {
                Text("✓", color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.TopEnd).padding(5.dp)
                    .clip(CircleShape).background(Accent).padding(horizontal = 6.dp))
            }
        }
        Column(Modifier.padding(start = 12.dp).weight(1f)) {
            val num = e.episode
            val name = em.name.ifBlank { vm.lib.episodeFileTitle(e) }
            Text((if (nowPlaying) "▶ " else "") + (if (num != null) "$num. $name" else name),
                fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (nowPlaying) Accent else MaterialTheme.colorScheme.onBackground)
            val sub = listOf(episodeCode(e), if (em.airDate.isNotBlank()) fmtDate(em.airDate) else "",
                if (em.runtime > 0) "${em.runtime} min" else "").filter { it.isNotBlank() }.joinToString(" · ")
            Text(sub, fontSize = 12.sp, color = Dim)
            Text(em.overview, fontSize = 12.sp, color = Dim, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

// ======================================================================= osoba (herec / režisér)
private val PERSON_SORTS = listOf(
    Triple("Rok – nejnovější", "year", true),
    Triple("Rok – nejstarší", "year", false),
    Triple("Název A–Z", "title", false),
    Triple("Hodnocení", "vote", true),
    Triple("Oblíbenost", "popularity", true),
)

@Composable
fun PersonScreen(vm: AppVM, s: Screen.Person) {
    val v = vm.version
    var person by remember(s) { mutableStateOf<PersonMeta?>(null) }
    var status by remember(s) { mutableStateOf("") }
    var bioFull by remember(s) { mutableStateOf(false) }
    var sortIdx by remember { mutableIntStateOf(vm.store.getInt("sort_person", 0).coerceIn(0, PERSON_SORTS.size - 1)) }
    var sortMenu by remember { mutableStateOf(false) }
    val uri = LocalUriHandler.current

    LaunchedEffect(s) {
        if (vm.store.tmdbKey.isBlank()) {
            status = "Životopis a další tvorba se zobrazí po nastavení TMDB klíče."
        } else {
            status = "Načítám…"
            try {
                person = vm.loadPerson(s.id, s.name)
                status = ""
            } catch (e: Exception) {
                status = "⚠ ${e.message}"
            }
        }
    }
    val pid = person?.id ?: s.id
    val (_, sortKey, sortDesc) = PERSON_SORTS[sortIdx]
    val libPair = remember(v, pid, s.name) { vm.lib.personLibrary(pid, s.name) }
    val inLib = remember(libPair, sortIdx) { Library.sort(libPair.first, if (sortKey == "popularity") "vote" else sortKey, sortDesc) }
    val other = remember(person, libPair, sortIdx) {
        val seen = HashSet<String>()
        val list = (person?.credits ?: emptyList()).mapNotNull { c ->
            val k = "${c.mediaType}:${c.id}"
            if (k in libPair.second || !seen.add(k)) return@mapNotNull null
            if (c.votes < 5 && c.posterPath == null) return@mapNotNull null
            if (listOf("Self", "Himself", "Herself").any { it in c.role }) return@mapNotNull null
            PosterItem("tmdb", c.title, listOf(c.year, c.role).filter { it.isNotBlank() }.joinToString(" · "), c.posterPath,
                tmdbId = c.id, mediaType = c.mediaType, year = c.year.toIntOrNull() ?: 0, vote = c.vote, popularity = c.popularity)
        }
        Library.sort(list, sortKey, sortDesc).take(150)
    }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(gridMin(vm)),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 110.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        header {
            Column {
                IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zpět") }
                Row(verticalAlignment = Alignment.Top) {
                    val photo = person?.profilePath ?: s.profile
                    Box(Modifier.size(110.dp).clip(CircleShape).background(Surface2), contentAlignment = Alignment.Center) {
                        if (photo != null) AsyncImage(Tmdb.img(photo, "h632"), s.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        else Text(s.name.split(" ").take(2).joinToString("") { it.take(1) }, fontSize = 34.sp, color = Dim)
                    }
                    Column(Modifier.padding(start = 16.dp)) {
                        Text(person?.name ?: s.name, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                        val p = person
                        if (p != null) {
                            val dept = mapOf("Acting" to "Herectví", "Directing" to "Režie", "Writing" to "Scénář", "Production" to "Produkce")
                            val facts = listOf(
                                dept[p.knownFor] ?: p.knownFor,
                                if (p.birthday.isNotBlank()) {
                                    "nar. ${fmtDate(p.birthday)}" + (if (p.placeOfBirth.isNotBlank()) ", ${p.placeOfBirth}" else "")
                                } else "",
                                if (p.deathday.isNotBlank()) "† ${fmtDate(p.deathday)}" else "",
                            ).filter { it.isNotBlank() }
                            Text(facts.joinToString("  ·  "), color = Dim, fontSize = 13.sp)
                        }
                        if (status.isNotBlank()) Text(status, color = Dim, fontSize = 12.sp)
                    }
                }
                val bio = person?.biography ?: ""
                if (bio.isNotBlank()) {
                    Text(if (bioFull || bio.length < 500) bio else bio.take(500).substringBeforeLast(' ') + " …",
                        fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(top = 12.dp))
                    if (bio.length >= 500) TextButton(onClick = { bioFull = !bioFull }) { Text(if (bioFull) "Zkrátit" else "Celý životopis") }
                }
            }
        }
        header {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                Text("Ve vaší knihovně (${inLib.size})", fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Box {
                    TextButton(onClick = { sortMenu = true }) { Icon(Icons.Default.Sort, null); Text(PERSON_SORTS[sortIdx].first) }
                    DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                        PERSON_SORTS.forEachIndexed { i, t ->
                            DropdownMenuItem(text = { Text(t.first) }, onClick = {
                                sortIdx = i
                                vm.store.putInt("sort_person", i)
                                sortMenu = false
                            })
                        }
                    }
                }
            }
        }
        if (inLib.isEmpty()) header { Text("V knihovně není nic s touto osobou.", color = Dim) }
        posterItems(vm, inLib)
        if (other.isNotEmpty()) {
            header {
                Column(Modifier.padding(top = 16.dp)) {
                    Text("Další tvorba (není v knihovně)", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    Text("Klepnutím otevřete titul na themoviedb.org", color = Dim, fontSize = 12.sp)
                }
            }
            viewItems(vm, other) {
                uri.openUri("https://www.themoviedb.org/${it.mediaType}/${it.tmdbId}?language=cs-CZ")
            }
        }
    }
}

@Composable
fun Spacer8() = Spacer(Modifier.height(8.dp))


private fun store_m(vm: AppVM, id: Long?): MediaFile? = vm.store.media(id)

/** Stáhnout do telefonu / průběh stahování / smazat stažené. */
@Composable
fun DownloadButton(vm: AppVM, m: MediaFile) {
    @Suppress("UNUSED_VARIABLE") val v = vm.version
    val dl = vm.downloading[m.id]
    when {
        dl != null -> OutlinedButton(onClick = { vm.cancelDownload(m) }) { Text("Stahuji ${(dl * 100).toInt()} % ✕") }
        vm.isDownloaded(m) -> OutlinedButton(onClick = { vm.deleteDownload(m) }) { Text("✓ V telefonu (smazat)") }
        else -> OutlinedButton(onClick = { vm.download(m) }) { Text("⬇ Stáhnout") }
    }
}

/** Poslat video předem do cloudu (na cestu); jen když je přihlášený pCloud nebo OneDrive. */
@Composable
fun CloudButton(vm: AppVM, m: MediaFile) {
    if (vm.away.accounts.isNotEmpty()) OutlinedButton(onClick = { vm.away.show(m, null, prepare = true) }) { Text("☁ Do cloudu") }
}
