package cz.marek.kinosal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Nouzový režim po pádu: ukáže chybu a nabídne Kopírovat / Sdílet / Pokračovat / Vymazat knihovnu. */
@Composable
fun CrashScreen(vm: AppVM, text: String) {
    val ctx = LocalContext.current
    var confirmClear by remember { mutableStateOf(false) }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)) {
            Text("Aplikace minule spadla", fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text(
                "Kinosál běží v nouzovém režimu – automatické hledání serverů, sken knihovny ani přehrávání se samy nespustí. " +
                    "Pošlete prosím text chyby autorovi (Kopírovat / Sdílet).",
                color = Dim, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp, bottom = 10.dp),
            )
            Box(
                Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Surface2).padding(10.dp)
                    .verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()),
            ) {
                Text(text, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            }
            Spacer(Modifier.height(10.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    try {
                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("Kinosál – chyba", text))
                        vm.message = "Zkopírováno do schránky"
                    } catch (_: Exception) {
                    }
                }) { Text("Kopírovat") }
                OutlinedButton(onClick = {
                    try {
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_SUBJECT, "Kinosál – chyba")
                            .putExtra(Intent.EXTRA_TEXT, text)
                        ctx.startActivity(Intent.createChooser(send, "Sdílet chybu").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (_: Exception) {
                    }
                }) { Text("Sdílet") }
                TextButton(onClick = { confirmClear = true }) { Text("Vymazat knihovnu…") }
                Button(onClick = { vm.dismissCrash() }) { Text("Pokračovat") }
            }
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Vymazat knihovnu a cache?") },
            text = { Text("Smaže se seznam souborů, metadata, průběh sledování, ruční úpravy a obrázky v cache. Zdroje a nastavení zůstanou.") },
            confirmButton = { TextButton(onClick = { confirmClear = false; vm.clearLibrary(); vm.dismissCrash() }) { Text("Vymazat") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Zrušit") } },
        )
    }
}
