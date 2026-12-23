package app.printjet.ui

import android.graphics.BitmapFactory
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.RotateRight
import androidx.compose.material.icons.outlined.Calculate
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.DialogProperties
import app.printjet.Panes
import app.printjet.camera.CameraMode
import app.printjet.files.AutoFolder
import app.printjet.files.Kind
import app.printjet.math.Line
import app.printjet.math.MathModel
import app.printjet.math.MathText
import app.printjet.math.Piece
import app.printjet.math.Solution
import app.printjet.math.SolutionPage
import java.io.ByteArrayInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Math: a photo of an exercise, a frame around it, and the solution step by step. */
@Composable
fun MathScreen(model: MathModel, host: ToolHost) {
    val photo by model.photo.collectAsState()
    val solution by model.solution.collectAsState()
    val pictures = rememberPictures(model::say, mode = CameraMode.MATH, onShots = { model.take(it.first().file, it.first().seen) }) { model.take(it.first()) }
    val s = solution
    val p = photo
    when {
        s != null -> SolutionBody(model, s, host)
        p != null -> FrameBody(model, p, pictures)
        else -> StartBody(model, pictures, host.back)
    }
}

@Composable
private fun StartBody(model: MathModel, pictures: Pictures, onBack: () -> Unit) {
    val busy by model.busy.collectAsState()
    val message by model.message.collectAsState()
    val files = rememberFilePicker(setOf(Kind.PICTURE)) { model.open(it) }
    ToolScaffold(Tool.MATH.title, onBack, busy != null) {
        ToolBody(Modifier.weight(1f)) {
            message?.let { MessageCard(it) { model.say(null) } }
            EmptyState(Icons.Outlined.Calculate, "Solve an exercise", "Take a photo of it and get the solution, step by step.", Modifier.fillMaxWidth()) {
                Button(onClick = pictures.camera, enabled = busy == null) { Text("Take a photo") }
                OutlinedButton(onClick = pictures.gallery, enabled = busy == null) { Text("Choose from gallery") }
                TextButton(onClick = files, enabled = busy == null) { Text("Choose a file") }
            }
        }
    }
}

@Composable
private fun ColumnScope.Message(model: MathModel) {
    val message by model.message.collectAsState()
    message?.let { Box(Modifier.centredColumn().padding(horizontal = 16.dp, vertical = 8.dp)) { MessageCard(it) { model.say(null) } } }
}

@Composable
private fun FrameBody(model: MathModel, photo: MathModel.Photo, pictures: Pictures) {
    val busy by model.busy.collectAsState()
    BackHandler(onBack = model::close)
    ToolScaffold(Tool.MATH.title, model::close, busy == MathModel.Busy.OPENING, actions = {
        IconButton(onClick = model::turn, enabled = busy == null) { Icon(Icons.AutoMirrored.Outlined.RotateRight, contentDescription = "Turn the photo") }
        IconButton(onClick = pictures.camera, enabled = busy == null) { Icon(Icons.Outlined.PhotoCamera, contentDescription = "Take another photo") }
    }) {
        val layout = LocalWindowLayout.current
        val texts = @Composable {
            Column {
                Message(model)
                Text(
                    "Fit the frame around the exercise. Only what is inside is sent to the AI.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.centredColumn().padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
        }
        val picture = @Composable { modifier: Modifier ->
            CropFrame(photo.picture, photo.frame, model::move, modifier, "Photo with a frame around the exercise", onDone = model::keep)
        }
        val solve = @Composable {
            Button(
                onClick = model::solve, enabled = busy == null,
                modifier = Modifier.centredColumn().padding(horizontal = 16.dp, vertical = 12.dp)
            ) { Text("Solve") }
        }
        // Clear of the navigation bar and the camera, also where they are at the side: what lies under them can't be taken hold of.
        val clear = Modifier.weight(1f).windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)))
        // On a wide window the photo gets the whole height, on a book that is half open its left side.
        if (layout.panes == Panes.SIDE_BY_SIDE) Row(clear) {
            picture(Modifier.weight(1f).fillMaxHeight())
            Column(Modifier.width((layout.width - layout.firstEnd).dp).fillMaxHeight(), verticalArrangement = Arrangement.Center) {
                Box(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) { texts() }
                solve()
            }
        } else Column(clear) {
            TextsOverPicture(Modifier.weight(1f), texts) { picture(Modifier) }
            solve()
        }
    }
    if (busy == MathModel.Busy.SOLVING) AlertDialog(
        onDismissRequest = model::cancel,
        properties = DialogProperties(dismissOnClickOutside = false),
        icon = { CircularProgressIndicator(Modifier.size(32.dp)) },
        title = { Text("Solving…") },
        text = { Text("This can take a minute. Keep PrintJet open.") },
        confirmButton = { TextButton(onClick = model::cancel) { Text("Cancel") } }
    )
}

/** The picture gets the height the texts leave; if that is too little (large text, a message), both scroll. */
@Composable
private fun TextsOverPicture(modifier: Modifier, texts: @Composable () -> Unit, picture: @Composable () -> Unit) = BoxWithConstraints(modifier) {
    val all = constraints.maxHeight
    val least = minOf(all, with(LocalDensity.current) { 280.dp.roundToPx() })
    Layout(contents = listOf(texts, { Box(propagateMinConstraints = true) { picture() } }), modifier = Modifier.verticalScroll(rememberScrollState())) { (above, below), c ->
        val top = above.map { it.measure(c.copy(minHeight = 0)) }
        val used = top.sumOf { it.height }
        val rest = maxOf(all - used, least)
        val under = below.map { it.measure(Constraints.fixed(c.maxWidth, rest)) }
        layout(c.maxWidth, used + rest) {
            top.forEach { it.place(0, 0) }
            under.forEach { it.place(0, used) }
        }
    }
}

@Composable
private fun SolutionBody(model: MathModel, solution: Solution, host: ToolHost) {
    val busy by model.busy.collectAsState()
    val output = rememberOutput(host, model::say, { listOf("${model.name}.pdf") }, listOfNotNull(model.from), AutoFolder.MATH, make = model::pdf)
    val free = busy == null && !output.working
    // Asks before the solution goes: true leads to the start, false back to the photo.
    var leaving by rememberSaveable { mutableStateOf<Boolean?>(null) }
    BackHandler { leaving = false }
    ToolScaffold(Tool.MATH.title, { leaving = false }, !free, actions = {
        IconButton(onClick = { leaving = true }, enabled = free) { Icon(Icons.Outlined.Delete, contentDescription = "Delete") }
        IconButton(onClick = output.share, enabled = free) { Icon(Icons.Outlined.Share, contentDescription = "Share") }
    }) {
        Message(model)
        SolutionView(model, solution, Modifier.weight(1f))
        ToolFooter(if (busy == MathModel.Busy.WRITING) "Making the PDF…" else "Solution", null) {
            OutlinedButton(onClick = output::print, enabled = free) { Icon(Icons.Outlined.Print, contentDescription = "Print", modifier = Modifier.size(18.dp)) }
            SaveButton(output, free)
        }
    }
    leaving?.let { start ->
        AlertDialog(
            onDismissRequest = { leaving = null },
            title = { Text("Delete this solution?") },
            text = { Text("It is lost unless you have saved it.") },
            confirmButton = { TextButton(onClick = { leaving = null; if (start) model.close() else model.discard() }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { leaving = null }) { Text("Cancel") } }
        )
    }
}

private fun Color.css() = "#%06x".format(toArgb() and 0xFFFFFF)

/** The solution with its formulas set as in a book, or in plain characters where the phone's WebView can't do it. */
@Composable
private fun SolutionView(model: MathModel, solution: Solution, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val colours = remember(scheme) { SolutionPage.Colours(scheme.background.css(), scheme.onBackground.css(), scheme.outline.css()) }
    // Null while it isn't known; empty if there is no page to show.
    val page by produceState<String?>(null, solution, colours) { value = model.page(solution, colours).orEmpty() }
    var broken by remember { mutableStateOf(false) }
    Box(modifier.fillMaxWidth()) {
        val html = page ?: return@Box
        if (html.isEmpty() || broken) PlainSolution(model, solution) else PageView(html, onBroken = { broken = true })
    }
}

/** A page of PrintJet's own: no scripts, nothing loaded, two fingers enlarge it. */
@Composable
private fun PageView(html: String, onBroken: () -> Unit) {
    val context = LocalContext.current
    val text = LocalDensity.current.fontScale
    // Android may end the page's process to get its memory back; then it is made anew.
    var again by remember { mutableIntStateOf(0) }
    key(again) {
        val web = remember {
            // Fails while Android is updating its WebView.
            runCatching { WebView(context) }.getOrNull()?.apply {
                // Without this the page believes that its window has no height.
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                settings.apply {
                    javaScriptEnabled = false
                    allowFileAccess = false
                    allowContentAccess = false
                    blockNetworkLoads = true
                    setSupportZoom(true)
                    builtInZoomControls = true
                    displayZoomControls = false
                }
                webViewClient = object : WebViewClient() {
                    /** The page asks for nothing; if it did, it would get nothing. */
                    override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? =
                        if (request?.url?.scheme?.startsWith("http") == true) WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0))) else null

                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?) = true

                    override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                        if (again < 3) again++ else onBroken()
                        return true
                    }
                }
            }
        }
        if (web == null) onBroken()
        else AndroidView(
            factory = { web }, modifier = Modifier.fillMaxSize(),
            update = {
                it.settings.textZoom = (text * 100).toInt()
                if (it.tag != html) {
                    it.tag = html
                    it.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
                }
            },
            onRelease = { it.destroy() }
        )
    }
}

@Composable
private fun PlainSolution(model: MathModel, s: Solution) {
    val figure by produceState<ImageBitmap?>(null, s) {
        value = withContext(Dispatchers.IO) { model.figure(s)?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() } }
    }
    SelectionContainer {
        ToolBody {
            Heading(s.exerciseTitle)
            Lines(s.exercise)
            figure?.let { Image(it, contentDescription = "The exercise", modifier = Modifier.fillMaxWidth()) }
            Heading(s.solutionTitle)
            s.steps.forEachIndexed { i, step ->
                Text("${i + 1}. ${step.title}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 4.dp))
                Lines(step.lines)
            }
            if (s.answer.isNotEmpty()) Panel {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(s.answerTitle, style = MaterialTheme.typography.titleMedium)
                    Lines(s.answer)
                }
            }
            Text(SolutionPage.NOTE, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Heading(text: String) = Text(text, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })

@Composable
private fun Lines(lines: List<Line>) = lines.forEach { line ->
    Text(line.joinToString("") { if (it is Piece.Formula) leftToRight(MathText.of(it.term)) else (it as Piece.Words).text }, style = MaterialTheme.typography.bodyLarge.asWritten)
}

/** A formula in a sentence that is written from right to left. */
private fun leftToRight(formula: String) = formula.lines().joinToString("\n") { "\u2066$it\u2069" }
