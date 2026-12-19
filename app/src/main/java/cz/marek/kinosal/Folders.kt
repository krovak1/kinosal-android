package cz.marek.kinosal

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.Collator
import java.util.Locale

/** Záložka „Složky“: procházení sdílených složek na Samba serverech, přehrání videa přímo ze složky. */
@Composable
fun FolderTab(vm: AppVM) {
    val sources = remember(vm.version) { vm.store.sources() }
    val src = sources.firstOrNull { it.id == vm.browseSourceId }

    if (src == null) {
        if (sources.isEmpty()) {
            CenterText("Nejdřív přidejte Samba zdroj v Nastavení.")
            return
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 110.dp)) {
            items(sources, key = { it.id }) { s ->
                FolderRow(Icons.Default.Storage, s.name.ifBlank { s.host }, "smb://" + listOf(s.host, s.share, s.path)
                    .filter { it.isNotBlank() }.joinToString("/"), tint = Accent) {
                    vm.browseSourceId = s.id
                    vm.browsePath = ""
                }
            }
        }
        return
    }

    val path = vm.browsePath
    var reload by remember { mutableIntStateOf(0) }
    var entries by remember(src.id, path) { mutableStateOf<List<SmbPool.Entry>?>(null) }
    var error by remember(src.id, path) { mutableStateOf<String?>(null) }
    LaunchedEffect(src.id, path, reload) {
        // naposledy načtený obsah ukázat hned, aktuální výpis ze serveru jen na pozadí doplnit
        val cached = vm.cachedFolder(src, path)
        entries = cached
        error = null
        try {
            entries = vm.listFolder(src, path)
        } catch (e: Exception) {
            if (cached == null) error = e.message ?: e.javaClass.simpleName
        }
    }

    Column(Modifier.fillMaxSize()) {
        // cesta + nahoru + obnovit
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.browseUp() }) { Icon(Icons.Default.ArrowUpward, "Nahoru", tint = Accent) }
            Text(
                (listOf(src.name.ifBlank { src.host }) + path.split('/').filter { it.isNotBlank() }).joinToString("  ›  "),
                fontSize = 13.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { reload++ }) { Icon(Icons.Default.Refresh, "Obnovit", tint = Dim) }
        }
        val list = entries
        when {
            error != null -> CenterText("Složku nelze otevřít:\n$error")
            list == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            else -> {
                val coll = remember { Collator.getInstance(Locale("cs", "CZ")).apply { strength = Collator.SECONDARY } }
                val dirs = remember(list) {
                    list.filter { it.isDir && !it.name.startsWith(".") && !it.name.startsWith("@") && !it.name.startsWith("$") }
                        .sortedWith(compareBy(coll) { it.name })
                }
                val videos = remember(list) {
                    list.filter { !it.isDir && it.name.substringAfterLast('.', "").lowercase() in Scanner.VIDEO }
                        .sortedWith(compareBy(coll) { it.name })
                }
                val subs = remember(list) {
                    list.filter { !it.isDir && it.name.substringAfterLast('.', "").lowercase() in Scanner.SUBS }.map { it.name }
                }
                val prog = remember(vm.version) { vm.store.allProgress() }
                if (dirs.isEmpty() && videos.isEmpty()) {
                    CenterText("Ve složce nejsou žádné podsložky ani videa.")
                } else {
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 110.dp)) {
                        items(dirs, key = { "d:" + it.name }) { d ->
                            FolderRow(Icons.Default.Folder, d.name, null, tint = Accent) {
                                vm.browsePath = if (path.isEmpty()) d.name else "$path/${d.name}"
                            }
                        }
                        items(videos, key = { "f:" + it.name }) { f ->
                            val rel = if (path.isEmpty()) f.name else "$path/${f.name}"
                            val m = vm.store.mediaByPath(src.id, rel)
                            val p = m?.let { prog[it.id] }
                            val playing = m != null && vm.current?.id == m.id
                            val info = listOfNotNull(
                                fmtSize(f.size),
                                when {
                                    playing -> "▶ hraje"
                                    p?.watched == true -> "zhlédnuto"
                                    p?.inProgress == true -> "rozkoukáno ${fmtTime(p.position)}"
                                    else -> null
                                },
                            ).joinToString(" · ")
                            val stem = f.name.substringBeforeLast('.').lowercase()
                            val mySubs = subs.filter { it.lowercase().startsWith(stem) || videos.size == 1 }
                                .map { if (path.isEmpty()) it else "$path/$it" }
                            FolderRow(
                                if (playing) Icons.Default.PlayArrow else if (p?.watched == true) Icons.Default.CheckCircle else Icons.Default.Movie,
                                f.name, info, tint = if (playing) Accent else Dim,
                                progress = if (p?.inProgress == true) p.fraction else null,
                            ) { vm.playPath(src, rel, f.size, f.mtime, mySubs) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FolderRow(
    icon: ImageVector, title: String, subtitle: String?, tint: Color = Dim, progress: Float? = null, onClick: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().focusHighlight().clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(26.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onBackground)
            if (!subtitle.isNullOrBlank()) Text(subtitle, fontSize = 12.sp, color = Dim, maxLines = 1)
            if (progress != null) {
                Box(Modifier.padding(top = 4.dp).fillMaxWidth(0.5f).height(3.dp).clip(RoundedCornerShape(2.dp)).background(Surface2)) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(progress.coerceIn(0f, 1f)).background(Accent))
                }
            }
        }
    }
}
