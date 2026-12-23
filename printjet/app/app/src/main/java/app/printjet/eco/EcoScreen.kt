package app.printjet.eco

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.printjet.scan.ScanFiles
import app.printjet.ui.LocalCovered
import app.printjet.ui.LocalDarkTheme
import app.printjet.ui.LocalStatusColors
import app.printjet.ui.Panel
import app.printjet.ui.PrintJetSheet
import app.printjet.ui.RowDivider
import app.printjet.ui.SectionHeader
import app.printjet.ui.ToolBody
import app.printjet.ui.ToolScaffold
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
private fun Plant(level: Level, size: Dp, modifier: Modifier = Modifier) {
    val dark = LocalDarkTheme.current
    Canvas(modifier.size(size)) { drawIntoCanvas { drawPlant(it.nativeCanvas, level, this.size.width, dark) } }
}

/** How many pages didn't need paper, and the levels. [onPaper]: what to do with the paper of a document, where this build can tell. */
@Composable
fun EcoScreen(onBack: () -> Unit, onPaper: (() -> Unit)?) {
    val eco by Eco.current()
    var sharing by rememberSaveable { mutableStateOf(false) }
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    ToolScaffold("Paper saved", onBack) {
        ToolBody(Modifier.weight(1f)) {
            Panel {
                Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    eco.level?.let {
                        Plant(it, 148.dp)
                        Spacer(Modifier.height(12.dp))
                        Text(it.title, style = MaterialTheme.typography.titleMedium, color = LocalStatusColors.current.ok)
                    }
                    Text(number(eco.pages), style = MaterialTheme.typography.displayMedium)
                    Text(if (eco.pages == 1) "page didn't need paper" else "pages didn't need paper", style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
                    if (eco.pages > 0) Text(
                        "About ${Eco.wood(eco.pages)} of wood" + if (eco.pages >= 40) ", or ${Eco.trees(eco.pages)} of a small tree" else "",
                        style = MaterialTheme.typography.bodyMedium, color = quiet, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp)
                    )
                    eco.next?.let { next ->
                        val from = eco.level?.from ?: 0
                        LinearProgressIndicator(progress = { (eco.pages - from).toFloat() / (next.from - from) }, modifier = Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 8.dp))
                        val left = next.from - eco.pages
                        Text("${number(left)} more ${if (left == 1) "page" else "pages"} to ${next.title}", style = MaterialTheme.typography.bodyMedium, color = quiet, textAlign = TextAlign.Center)
                    }
                    if (eco.level != null) Button(onClick = { sharing = true }, modifier = Modifier.padding(top = 16.dp)) { Text("Share certificate") }
                }
            }
            if (onPaper != null) Panel(onClick = onPaper) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text("Keep the paper?", style = MaterialTheme.typography.titleSmall)
                    Text("Ask the AI whether one of your documents still needs its original.", style = MaterialTheme.typography.bodyMedium, color = quiet)
                }
            }
            SectionHeader("Levels")
            Panel {
                Level.entries.forEachIndexed { i, level ->
                    val reached = eco.pages >= level.from
                    if (i > 0) RowDivider()
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
                        Plant(level, 44.dp, Modifier.alpha(if (reached) 1f else 0.4f))
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(level.title, style = MaterialTheme.typography.bodyLarge, color = if (reached) MaterialTheme.colorScheme.onSurface else quiet)
                            Text(if (level.from == 1) "1 page" else "${number(level.from)} pages", style = MaterialTheme.typography.bodySmall, color = quiet)
                        }
                        if (reached) Icon(Icons.Filled.CheckCircle, contentDescription = "Reached", tint = LocalStatusColors.current.ok)
                    }
                }
            }
            Text(
                "Each page counts that you share or save on the phone as a file. What you scan, print or keep in My files doesn't. PrintJet counts on this phone only.",
                style = MaterialTheme.typography.bodySmall, color = quiet, modifier = Modifier.padding(horizontal = 4.dp)
            )
        }
    }
    eco.level?.takeIf { sharing }?.let { CertificateSheet(eco.pages, it) { sharing = false } }
}

/** Tells about a level that was reached, once. Shown on Home only, when nothing is being done: it waits while anything lies over Home. */
@Composable
fun LevelNews() {
    val context = LocalContext.current
    val eco by Eco.current()
    var sharing by rememberSaveable { mutableStateOf(false) }
    if (LocalCovered.current) return
    eco.news?.let { level ->
        AlertDialog(
            onDismissRequest = { Eco.told(context, level) },
            icon = { Plant(level, 120.dp) },
            title = { Text("${level.title} reached", textAlign = TextAlign.Center) },
            text = { Text("${level.line} So far: ${number(eco.pages)} ${if (eco.pages == 1) "page" else "pages"}.", textAlign = TextAlign.Center) },
            confirmButton = {
                // One page is a beginning, not yet something to show around.
                if (level != Level.SEED) TextButton(onClick = { Eco.told(context, level); sharing = true }) { Text("Share achievement") }
            },
            dismissButton = { TextButton(onClick = { Eco.told(context, level) }) { Text("Got it") } }
        )
    }
    eco.level?.takeIf { sharing }?.let { CertificateSheet(eco.pages, it) { sharing = false } }
}

/** The certificate as it will be shared, light or dark. */
@Composable
private fun CertificateSheet(pages: Int, level: Level, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val now = LocalDarkTheme.current
    var dark by rememberSaveable { mutableStateOf(now) }
    var problem by remember { mutableStateOf(false) }
    val picture by produceState<ImageBitmap?>(null, pages, level, dark) {
        value = null
        value = try {
            withContext(Dispatchers.Default) { Certificate.draw(pages, level, dark).asImageBitmap() }
        } catch (e: OutOfMemoryError) {
            null
        }
        problem = value == null
    }
    PrintJetSheet(onDismissRequest = onClose) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("Share certificate", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            val shape = RoundedCornerShape(12.dp)
            Box(Modifier.widthIn(max = 280.dp).fillMaxWidth().aspectRatio(0.8f).border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape).clip(shape)) {
                picture?.let { Image(it, contentDescription = "Certificate: ${number(pages)} pages, ${level.title}", modifier = Modifier.fillMaxWidth()) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!dark, { dark = false }, { Text("Light") })
                FilterChip(dark, { dark = true }, { Text("Dark") })
            }
            if (problem) Text("The picture couldn't be made. The phone may be full, or other apps may need its memory.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            Button(
                onClick = {
                    val chosen = picture?.asAndroidBitmap() ?: return@Button
                    scope.launch(Dispatchers.Main.immediate) {
                        problem = runCatching {
                            val file = withContext(Dispatchers.IO) { Certificate.file(context, chosen) }
                            ScanFiles.share(context, listOf(file), "image/png", paper = false)
                        }.isFailure
                    }
                },
                enabled = picture != null,
                modifier = Modifier.fillMaxWidth()
            ) { Text("Share") }
        }
    }
}

/** Settings: the way to the pages saved and whether they are counted, and the tips about paper. */
@Composable
fun EcoSettings(onOpen: () -> Unit) {
    val context = LocalContext.current
    val eco by Eco.current()
    var tips by remember { mutableStateOf(PaperTipModel.on(context)) }
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clickable(role = Role.Button, onClick = onOpen).padding(start = 16.dp, top = 10.dp, bottom = 10.dp, end = 12.dp)) {
                Text("Paper saved", style = MaterialTheme.typography.bodyLarge)
                Text("Counts the pages you share or save as files. Tap to see them.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            VerticalDivider(Modifier.height(32.dp), color = MaterialTheme.colorScheme.outlineVariant)
            Switch(eco.on, { Eco.turn(context, it) }, Modifier.padding(start = 12.dp, end = 16.dp).semantics { contentDescription = "Count pages" })
        }
        if (app.printjet.ai.Claude.available) {
            RowDivider()
            Choice("Paper tips", "Offers to ask the AI whether a document still needs its original", tips) { tips = it; PaperTipModel.turn(context, it) }
        }
    }
}

@Composable
private fun Choice(title: String, line: String, on: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).padding(horizontal = 16.dp, vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically
) {
    Column(Modifier.weight(1f)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Spacer(Modifier.width(12.dp))
    Switch(checked = on, onCheckedChange = null)
}
