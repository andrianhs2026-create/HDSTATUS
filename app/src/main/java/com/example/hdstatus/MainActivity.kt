package com.example.hdstatus

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { Screen() } }
    }
}

@Composable
fun Screen() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var uri by remember { mutableStateOf<Uri?>(null) }
    var preset by remember { mutableIntStateOf(1) }
    var progress by remember { mutableFloatStateOf(0f) }
    var busy by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<File>>(emptyList()) }

    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri = it; results = emptyList() }

    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("HD Status", style = MaterialTheme.typography.headlineMedium)
        Text("Kompres sebelum dibagikan agar WhatsApp tidak memburamkan Status.")
        Button(onClick = { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageAndVideo)) }) {
            Text(if (uri == null) "Pilih video / foto" else "Ganti file")
        }
        if (uri != null) {
            Text("Kualitas")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PRESETS.forEachIndexed { i, p ->
                    FilterChip(selected = preset == i, onClick = { preset = i }, label = { Text(p.name) })
                }
            }
            Button(enabled = !busy, onClick = {
                busy = true; progress = 0f
                scope.launch {
                    try { results = Compressor.process(ctx, uri!!, PRESETS[preset]) { progress = it } }
                    catch (e: Exception) { Toast.makeText(ctx, "Gagal: ${e.message}", Toast.LENGTH_LONG).show() }
                    busy = false
                }
            }) { Text("Kompres") }
        }
        if (busy) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        if (results.isNotEmpty()) {
            val mb = results.sumOf { it.length() } / 1_048_576.0
            Text("Selesai: ${results.size} bagian, total %.1f MB".format(mb))
            Button(onClick = { shareToWhatsApp(ctx, results) }) { Text("Bagikan ke WhatsApp") }
            Text("Tips: pilih \"Status Saya\" di WhatsApp, jangan edit/crop lagi setelah ini.",
                style = MaterialTheme.typography.bodySmall)
        }
    }
}

fun shareToWhatsApp(ctx: Context, files: List<File>) {
    val uris = ArrayList(files.map { FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", it) })
    val i = Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
        type = "video/mp4"
        if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris[0]) else putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val wa = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull {
        try { ctx.packageManager.getPackageInfo(it, 0); true } catch (e: Exception) { false }
    }
    if (wa != null) i.setPackage(wa)
    ctx.startActivity(if (wa != null) i else Intent.createChooser(i, "Bagikan"))
}
