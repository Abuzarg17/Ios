package app.printjet.ui

import android.content.Context
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.outlined.FormatListNumbered
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.printjet.AppModel
import app.printjet.PrintDocument
import app.printjet.scan.ScanFiles
import app.printjet.scan.ScanImaging
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The print screen while a Word file becomes a PDF: what is happening, and the WebView doing it, off screen. */
@Composable
fun WordConverting(model: AppModel) {
    val view by model.wordView.collectAsState()
    val step by model.wordStep.collectAsState()
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.padding(horizontal = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator()
            Spacer(Modifier.height(20.dp))
            Text("Converting to PDF", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Text(
                "Laying out the pages as the Word file sets them. This stays on your phone.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            if (step.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Text("$step…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    OffScreen(view)
}

/** Attached but outside the window: a WebView lays out and loads pictures only when attached. */
@Composable
fun OffScreen(view: WebView?) {
    val w = view ?: return
    Box(Modifier.offset(x = (-3000).dp).requiredSize(412.dp, 900.dp)) {
        key(w) { AndroidView(factory = { (w.parent as? ViewGroup)?.removeView(w); w }, modifier = Modifier.fillMaxSize()) }
    }
}

/**
 * For a PDF made from a Word file: where it came from, Save PDF and Share PDF (the converter on
 * its own), page numbers, and anything the conversion left out.
 */
@Composable
fun WordPanel(model: AppModel, doc: PrintDocument) {
    val word = doc.word ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pdf = doc.pdfFile
    val size by produceState<String?>(null, doc) {
        value = withContext(model.renderDispatcher) { runCatching { doc.pageSizes().firstOrNull()?.let { (w, h) -> paperName(w, h) } }.getOrNull() }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null && pdf != null) scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { ScanFiles.copyTo(context, pdf, uri) }.isSuccess }
            Toast.makeText(context, if (ok) "PDF saved" else "Couldn't save the PDF", Toast.LENGTH_SHORT).show()
        }
    }
    Panel {
        Row2(
            headline = "Converted from Word",
            supporting = listOfNotNull(size?.let { "$it pages, as the file sets them" }, "made on this phone").joinToString(" · ")
                .replaceFirstChar { it.uppercase() },
            leading = { IconBadge(Icons.AutoMirrored.Outlined.Article, size = 40.dp) }
        )
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = { runCatching { save.launch(fileName(doc.title)) }.onFailure { toast(context, "No app on this phone can save files") } },
                enabled = pdf != null,
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Outlined.SaveAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Save PDF")
            }
            OutlinedButton(
                onClick = { if (pdf != null) scope.launch { sharePdf(context, pdf, doc.title) } },
                enabled = pdf != null,
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Outlined.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Share PDF")
            }
        }
        if (!word.hasPageNumbers) {
            RowDivider()
            Row2(
                headline = "Page numbers",
                supporting = if (word.pageNumbers) "“Page 1 of ${doc.pageCount}” at the foot of each page" else "The file has none; add them at the foot",
                leading = { Icon(Icons.Outlined.FormatListNumbered, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp)) }
            ) {
                Switch(checked = word.pageNumbers, onCheckedChange = { model.setWordPageNumbers(it) })
            }
        }
        if (word.notes.isNotEmpty()) {
            RowDivider()
            Row2(
                headline = "Not everything could be drawn",
                supporting = word.notes.joinToString(" "),
                leading = { Icon(Icons.Outlined.Info, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp)) }
            )
        }
    }
}

private fun toast(context: Context, text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

/** "Report.pdf", without characters file systems refuse. */
internal fun fileName(title: String): String =
    title.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "_").trim().take(120).ifBlank { "Document" } + ".pdf"

private suspend fun sharePdf(context: Context, pdf: File, title: String) {
    val copy = withContext(Dispatchers.IO) {
        runCatching { File(ScanImaging.sharedDir(context), fileName(title)).also { pdf.copyTo(it, overwrite = true) } }.getOrNull()
    }
    if (copy == null) { toast(context, "Couldn't share the PDF"); return }
    runCatching { ScanFiles.share(context, listOf(copy), "application/pdf") }.onFailure { toast(context, "No app on this phone can take the PDF") }
}

/** "A4", "Letter" or "210 × 297 mm" for a page of [w] × [h] points. */
internal fun paperName(w: Double, h: Double): String {
    val (s, l) = if (w <= h) w to h else h to w
    fun near(a: Double, b: Double) = abs(a - b) < 3
    val name = when {
        near(s, 595.3) && near(l, 841.9) -> "A4"
        near(s, 612.0) && near(l, 792.0) -> "Letter"
        near(s, 612.0) && near(l, 1008.0) -> "Legal"
        near(s, 419.5) && near(l, 595.3) -> "A5"
        near(s, 841.9) && near(l, 1190.6) -> "A3"
        else -> "${(w / 72 * 25.4).roundToInt()} × ${(h / 72 * 25.4).roundToInt()} mm"
    }
    return if (w > h && !name.endsWith("mm")) "$name landscape" else name
}
