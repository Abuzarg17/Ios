package app.printjet.ui

import android.app.Activity
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import app.printjet.AppModel
import app.printjet.ToolModel
import app.printjet.ai.AskModel
import app.printjet.ai.Claude
import app.printjet.camera.Ask
import app.printjet.camera.CameraChoice
import app.printjet.camera.CameraMode
import app.printjet.camera.CameraModel
import app.printjet.camera.PhonePhotos
import app.printjet.camera.PhotoCamera
import app.printjet.compress.CompressModel
import app.printjet.convert.ConvertModel
import app.printjet.count.CountModel
import app.printjet.docscan.DocScanModel
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.idcard.IdCardModel
import app.printjet.listen.ListenModel
import app.printjet.markup.MarkupModel
import app.printjet.math.MathModel
import app.printjet.measure.MeasureModel
import app.printjet.pages.PagesModel
import app.printjet.pdftools.PdfTask
import app.printjet.pdftools.PdfToolsModel
import app.printjet.qr.QrModel
import app.printjet.receipt.ReceiptModel
import app.printjet.scan.ScanModel
import app.printjet.share.ShareModel
import app.printjet.text.TextModel
import app.printjet.translate.TranslateModel
import app.printjet.web.WebPageModel
import app.printjet.zip.ZipModel

/**
 * Every tool: its name, what it is for, and which files it can start with.
 * This list is the only one: Home, My files and "Open with" are drawn from it.
 */
enum class Tool(val title: String, val hint: String, val takes: Set<Kind> = emptySet(), val ai: Boolean = false) {
    DOC_SCAN("Scan document", "With the camera"),
    ID_CARD("ID card", "Both sides on one page", setOf(Kind.PICTURE)),
    QR("QR code", "Read codes and barcodes", setOf(Kind.PICTURE)),
    MEASURE("Measure", "Lengths and areas in a photo", setOf(Kind.PICTURE)),
    COUNT("Count", "Things of one kind in a photo", setOf(Kind.PICTURE), ai = true),
    MATH("Math", "Solve a photographed exercise", setOf(Kind.PICTURE), ai = true),
    SCAN("Printer scan", "With the printer's scanner"),
    COPY("Copy", "Scan and print"),

    EDIT("Edit PDF", "Write, draw, cover up", setOf(Kind.PDF)),
    PAGES("Pages", "Order, add, crop, number", setOf(Kind.PDF)),
    SIGN("Sign", "Add your signature", setOf(Kind.PDF)),
    WATERMARK("Watermark", "Text across the pages", setOf(Kind.PDF)),
    MERGE("Merge", "Join PDFs", setOf(Kind.PDF)),
    SPLIT("Split", "Take out pages", setOf(Kind.PDF)),
    COMPRESS("Compress", "Make the file smaller", setOf(Kind.PDF)),
    PROTECT("Protect", "Add a password", setOf(Kind.PDF)),

    CONVERT("Convert", "PDF, Word, Excel, pictures", setOf(Kind.PDF, Kind.PICTURE, Kind.WORD, Kind.EXCEL, Kind.SLIDES, Kind.TEXT)),
    TEXT("Get text", "From a photo or a PDF", setOf(Kind.PDF, Kind.PICTURE)),
    LISTEN("Read aloud", "Listen to a document", setOf(Kind.PDF, Kind.PICTURE, Kind.WORD, Kind.SLIDES, Kind.TEXT)),
    TRANSLATE("Translate", "Into another language", setOf(Kind.PDF, Kind.PICTURE, Kind.WORD, Kind.SLIDES, Kind.TEXT), ai = true),
    ZIP("ZIP", "Pack and unpack", setOf(Kind.ARCHIVE)),
    WEB("Web page", "From a link"),
    RECEIPT("Receipts", "Amounts from a receipt", setOf(Kind.PDF, Kind.PICTURE), ai = true),
    ASK("Ask AI", "Summary, translation, questions", setOf(Kind.PDF, Kind.PICTURE, Kind.WORD, Kind.SLIDES, Kind.TEXT), ai = true),

    SHARE("Share", "Format, size, password", Kind.entries.toSet());

    companion object {
        /** The tools this build has: those with AI only in private builds. */
        val all: List<Tool> get() = entries.filter { !it.ai || Claude.available }
    }
}

/**
 * A part of a tool that has a tile or a button of its own: the tool opens, and as soon as it has
 * a file it goes straight there.
 */
enum class Shortcut(val tool: Tool, val title: String) {
    PASSPORT(Tool.ID_CARD, "Passport"),

    ADD_TEXT(Tool.EDIT, "Add text"),
    ADD_IMAGE(Tool.EDIT, "Add image"),
    MARK_UP(Tool.EDIT, "Mark up"),
    HIDE(Tool.EDIT, "Hide"),
    BLUR(Tool.EDIT, "Blur"),
    SHAPES(Tool.EDIT, "Add shapes"),
    FORMS(Tool.EDIT, "Fill in a form"),

    ADD_PAGE(Tool.PAGES, "Add page"),
    FOOTER(Tool.PAGES, "Add footer"),
    NUMBERING(Tool.PAGES, "Add numbering"),

    TO_TEXT(Tool.CONVERT, "To TXT"),
    TO_EXCEL(Tool.CONVERT, "To XLS"),
    TO_WORD(Tool.CONVERT, "To DOC"),
    TO_PDF(Tool.CONVERT, "To PDF"),
    TO_SLIDES(Tool.CONVERT, "To PPT"),
    TO_JPG(Tool.CONVERT, "To JPG"),

    SUMMARISE(Tool.ASK, "Summarise"),
    FINISH_WRITING(Tool.ASK, "Finish writing"),
    MAKE_SHORTER(Tool.ASK, "Make shorter"),
    SIMPLIFY(Tool.ASK, "Simplify"),
    CHECK_LOGIC(Tool.ASK, "Check for logic"),
    CHECK_GRAMMAR(Tool.ASK, "Check for grammar"),
    SOLVE_TASKS(Tool.ASK, "Solve tasks and tests"),
    FIND_MISLEADING(Tool.ASK, "Find misleading info"),
    REWRITE(Tool.ASK, "Rewrite")
}

private val Tool.pdfTask: PdfTask?
    get() = when (this) {
        Tool.MERGE -> PdfTask.MERGE
        Tool.SPLIT -> PdfTask.SPLIT
        Tool.PROTECT -> PdfTask.PROTECT
        Tool.SIGN -> PdfTask.SIGN
        Tool.WATERMARK -> PdfTask.WATERMARK
        else -> null
    }

/** Its view model, made when the tool is first used. */
private val Tool.model: Class<out ViewModel>
    get() = when (this) {
        Tool.SCAN, Tool.COPY -> ScanModel::class.java
        Tool.DOC_SCAN -> DocScanModel::class.java
        Tool.ID_CARD -> IdCardModel::class.java
        Tool.QR -> QrModel::class.java
        Tool.MEASURE -> MeasureModel::class.java
        Tool.COUNT -> CountModel::class.java
        Tool.MATH -> MathModel::class.java
        Tool.EDIT -> MarkupModel::class.java
        Tool.PAGES -> PagesModel::class.java
        Tool.MERGE, Tool.SPLIT, Tool.PROTECT, Tool.SIGN, Tool.WATERMARK -> PdfToolsModel::class.java
        Tool.COMPRESS -> CompressModel::class.java
        Tool.CONVERT -> ConvertModel::class.java
        Tool.TEXT -> TextModel::class.java
        Tool.LISTEN -> ListenModel::class.java
        Tool.ZIP -> ZipModel::class.java
        Tool.WEB -> WebPageModel::class.java
        Tool.RECEIPT -> ReceiptModel::class.java
        Tool.ASK -> AskModel::class.java
        Tool.TRANSLATE -> TranslateModel::class.java
        Tool.SHARE -> ShareModel::class.java
    }

/**
 * The tools that are open, one over the other (Share opened from a scan goes back to the scan),
 * and the camera scanner's launcher. [own] is PrintJet's camera, while that [isOwn] choice is made.
 */
@Stable
class Tools internal constructor(
    private val state: MutableState<List<Tool>>,
    private val folder: MutableState<String?>,
    private val camera: () -> Unit,
    private val docEmpty: () -> Boolean,
    private val models: ViewModelProvider,
    private val own: CameraModel? = null,
    private val isOwn: () -> Boolean = { false }
) {
    /** The one that shows. */
    val current: Tool? get() = state.value.lastOrNull()

    /** The folder of My files that the first of them was opened for: ToolHost.into. */
    val into: String? get() = folder.value

    /**
     * Opens [tool] over what is open, starting with [files] if there are any; Scan document goes
     * straight to the camera when there are no pages yet. A tool that works with the same view
     * model is left first: there is one of each. What is opened over another tool works for the
     * same folder as that; [into] is that of the first.
     *
     * With PrintJet's own camera a tool that begins with a photo opens with it, unless it lies
     * over another one.
     */
    fun open(tool: Tool, files: List<Uri> = emptyList(), shortcut: Shortcut? = null, into: String? = null) {
        val mode = if (state.value.isEmpty() && files.isEmpty() && isOwn()) CameraMode.of(tool, shortcut)?.takeIf { it.first } else null
        open(tool, files, shortcut, into, mode)
    }

    private fun open(tool: Tool, files: List<Uri>, shortcut: Shortcut?, into: String?, mode: CameraMode?) {
        if (state.value.isEmpty()) folder.value = into
        fromHome.value = mode != null
        val (same, others) = state.value.partition { it.model == tool.model }
        same.filter { it != tool }.forEach(::leave)
        state.value = others + tool
        if (tool == Tool.DOC_SCAN) models[DocScanModel::class.java].into = folder.value
        if (files.isNotEmpty() || shortcut != null) (models[tool.model] as? ToolModel)?.open(files, shortcut)
        else if (tool == Tool.DOC_SCAN && docEmpty() && mode == null) camera()
        if (mode != null && mode != CameraMode.QR && (tool != Tool.DOC_SCAN || docEmpty())) photograph(mode, tool)
    }

    /** Whether the tool that shows began with PrintJet's camera from Home: then its modes are offered. */
    private val fromHome = mutableStateOf(false)
    val hasModes: Boolean get() = fromHome.value && state.value.size == 1 && isOwn()

    /** Another mode of the camera was chosen: its tool takes the place of this one, for the same folder. */
    fun switchTo(mode: CameraMode) {
        val folder = into
        closeAll()
        mode.tool?.let { open(it, emptyList(), mode.shortcut, folder, mode) }
    }

    private fun photograph(mode: CameraMode, tool: Tool) {
        val limit = when (mode) {
            CameraMode.ID_CARD -> if (models[IdCardModel::class.java].state.value.both) 1 else MANY
            CameraMode.DOCUMENTS, CameraMode.PASSPORT -> MANY
            else -> 1
        }
        own?.open(Ask(door(mode, tool), mode, limit, tool, strip = true))
    }

    /**
     * Closes the tool that shows, back to the one under it: its copies of the files go and what it
     * was loading stops; a scan or copy carries on.
     */
    fun close() {
        current?.let(::leave)
        state.value = state.value.dropLast(1)
    }

    /** Closes every tool: something of My files is to be seen. */
    fun closeAll() {
        state.value.forEach(::leave)
        state.value = emptyList()
    }

    /** A widget, a tile or a shared link asks for something else: the tools close, but one with work that isn't saved stays under that. */
    fun makeRoom() {
        val (kept, others) = state.value.partition { (models[it.model] as? ToolModel)?.losesWork == true || own?.shots?.isNotEmpty() == true && own.ask?.tool == it }
        others.forEach(::leave)
        state.value = kept
    }

    private fun leave(tool: Tool) {
        own?.forget(tool)
        (models[tool.model] as? ToolModel)?.close()
    }

    fun scanWithCamera() = camera()

    companion object {
        /** So many photos nobody takes in a row: without an end. */
        const val MANY = 500
    }
}

@Composable
fun rememberTools(): Tools {
    val state = rememberSaveable { mutableStateOf(emptyList<Tool>()) }
    val folder = rememberSaveable { mutableStateOf<String?>(null) }
    val doc: DocScanModel = viewModel()
    val owner = checkNotNull(LocalViewModelStoreOwner.current)
    val context = LocalContext.current
    LaunchedEffect(Unit) { if (Tool.ID_CARD !in state.value) IdCardModel.clearUp(context) }
    // Registered on every composition, so the result still arrives if Android closed PrintJet
    // while the camera was open; the pages are on disk.
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        val pages = DocScanModel.resultPages(r.data)
        if (r.resultCode == Activity.RESULT_OK && pages.isNotEmpty()) doc.addPages(pages)
        else {
            doc.scannerClosed()
            if (doc.pages.pages.value.isEmpty()) state.value -= Tool.DOC_SCAN
        }
    }
    // Launched by whichever screen is current when Play services answers (see DocScanModel.request).
    val pending by doc.request.collectAsState()
    LaunchedEffect(pending) {
        val request = if (pending != null) doc.takeRequest() else null
        if (request != null) {
            runCatching { launcher.launch(request) }
                .onFailure { doc.scannerClosed(); doc.say("The document scanner couldn't open. Try again.") }
        }
    }
    // PrintJet's own camera in the scanner's place: the same pages arrive, with what it saw of the paper.
    val own: CameraModel = viewModel()
    val door = door(CameraMode.DOCUMENTS, Tool.DOC_SCAN)
    LaunchedEffect(own.hasFor(door)) {
        val shots = own.pickUp(door) ?: return@LaunchedEffect
        if (shots.isNotEmpty()) doc.addShots(shots)
        else {
            doc.scannerClosed()
            if (doc.pages.pages.value.isEmpty()) state.value -= Tool.DOC_SCAN
        }
    }
    val isOwn = { CameraChoice.chosen(context) == CameraChoice.OWN }
    val launch by rememberUpdatedState {
        val activity = context.findActivity()
        if (isOwn()) own.open(Ask(door, CameraMode.DOCUMENTS, if (doc.isRetaking) 1 else Tools.MANY, Tool.DOC_SCAN, secret = doc.isPrivate))
        else if (activity == null) doc.say("The document scanner needs PrintJet in the foreground.")
        else doc.openScanner(activity)
    }
    return remember(state, folder, owner) {
        own.isSecret = { state.value.isNotEmpty() && Library.of(context).tree.isShut(folder.value) }
        Tools(state, folder, { launch() }, { doc.pages.pages.value.isEmpty() }, ViewModelProvider(owner), own, isOwn)
    }
}

/** What the tools' screens and My files need from the app around them. */
@Composable
fun rememberHost(tools: Tools, model: AppModel, onShow: (id: String, around: Boolean) -> Unit): ToolHost {
    val show by rememberUpdatedState(onShow)
    return remember(tools, model) {
        // Documents of My files are printed this way, too, with no tool open.
        val folder = { tools.into.takeIf { tools.current != null } }
        ToolHost(
            back = tools::close,
            print = { f -> model.open(listOf(Uri.fromFile(f)), Kind.mime(f.extension), into = folder()) },
            open = { tool, files -> tools.open(tool, files) },
            start = { shortcut, files -> tools.open(shortcut.tool, files, shortcut) },
            show = { show(it, false) },
            showAround = { show(it, true) },
            printCopy = { f, copied -> model.open(listOf(Uri.fromFile(f)), Kind.mime(f.extension), copied, folder()) },
            scanInto = { tools.open(Tool.DOC_SCAN, into = it) },
            into = { tools.into }
        )
    }
}

/**
 * The open tool's screen, sliding in over the tabs (under the print screen, so Print from a
 * scan comes back to it). [onPrinters] opens the printer picker.
 */
@Composable
fun ToolScreens(tools: Tools, model: AppModel, host: ToolHost, camera: PhotoCamera = PhonePhotos, onPrinters: () -> Unit) {
    val scan: ScanModel = viewModel()
    val doc: DocScanModel = viewModel()
    val web: WebPageModel = viewModel()
    val ask: AskModel = viewModel()
    val own: CameraModel = viewModel()
    val demo by model.demo.collectAsState()
    val sharedLink by model.webLink.collectAsState()

    LaunchedEffect(demo) { scan.setDemo(demo) }

    // A link shared to PrintJet opens here, ready to preview.
    LaunchedEffect(sharedLink) {
        val link = sharedLink ?: return@LaunchedEffect
        web.address = link
        model.webLink.value = null
        model.closeDocument()
        tools.makeRoom()
        tools.open(Tool.WEB)
    }

    // Added before what the tool shows, so its own BackHandler (a step back, a question) comes first.
    BackHandler(enabled = tools.current != null) {
        val back = when (tools.current) {
            Tool.DOC_SCAN -> doc.back()
            else -> false
        }
        if (!back) tools.close()
    }

    AnimatedVisibility(
        visible = tools.current != null,
        // TalkBack doesn't find what the camera covers.
        modifier = if (own.isOver(tools.current)) Modifier.clearAndSetSemantics { } else Modifier,
        enter = slideInHorizontally { it } + fadeIn(),
        exit = slideOutHorizontally { it } + fadeOut()
    ) {
        // Keep showing the last tool while the screen slides away.
        val last = remember { mutableStateOf<Tool?>(null) }
        tools.current?.let { last.value = it }
        // Once it slides away it is behind the others: it hears no Back, and what it plays or reads stops.
        BackLayer(LocalCovered.current || tools.current == null || own.isOver(tools.current)) {
            CompositionLocalProvider(LocalTool provides last.value) { key(last.value) {
                when (val t = last.value) {
                    Tool.SCAN, Tool.COPY -> ScanScreen(model, scan, startInCopy = t == Tool.COPY, onBack = host.back, onPrinters = onPrinters, onPrintFile = host.print, host = host)
                    Tool.DOC_SCAN -> DocScanScreen(doc, host, onScanMore = tools::scanWithCamera, onAsk = { tools.open(Tool.ASK); ask.openScan(it, doc.source, doc.isSecret) })
                    Tool.WEB -> WebPageScreen(web, onBack = host.back, onPrintFile = host.print)
                    Tool.MERGE, Tool.SPLIT, Tool.PROTECT, Tool.SIGN, Tool.WATERMARK -> t.pdfTask?.let { PdfToolScreen(it, viewModel(), host) }
                    Tool.ASK -> AskScreen(ask, host)
                    Tool.ID_CARD -> IdCardScreen(viewModel(), host)
                    Tool.QR -> QrScreen(viewModel(), host) {
                        if (tools.hasModes) Box(Modifier.background(Color.Black).navigationBarsPadding()) { CameraModes(CameraMode.QR, tools::switchTo) }
                    }
                    Tool.MEASURE -> MeasureScreen(viewModel(), host)
                    Tool.COUNT -> CountScreen(viewModel(), host)
                    Tool.MATH -> MathScreen(viewModel(), host)
                    Tool.EDIT -> MarkupScreen(viewModel(), host)
                    Tool.PAGES -> PagesScreen(viewModel(), host)
                    Tool.COMPRESS -> CompressScreen(viewModel(), host)
                    Tool.CONVERT -> ConvertScreen(viewModel(), host)
                    Tool.TEXT -> TextScreen(viewModel(), host)
                    Tool.LISTEN -> ListenScreen(viewModel(), host)
                    Tool.ZIP -> ZipScreen(viewModel(), host)
                    Tool.RECEIPT -> ReceiptScreen(viewModel(), host)
                    Tool.TRANSLATE -> TranslateScreen(viewModel(), host)
                    Tool.SHARE -> ShareScreen(viewModel(), host)
                    null -> {}
                }
            } }
        }
    }
    CameraLayer(own, tools, model, camera)
}
