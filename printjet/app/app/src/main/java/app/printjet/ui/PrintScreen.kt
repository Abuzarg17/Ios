package app.printjet.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.rememberUpdatedState
import app.printjet.Panes
import app.printjet.WindowLayout
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AspectRatio
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Flip
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.InvertColors
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.printjet.AppModel
import app.printjet.DocState
import app.printjet.Face
import app.printjet.Imposition
import app.printjet.Layout
import app.printjet.PageChoice
import app.printjet.PagePicker
import app.printjet.PrintDocument
import app.printjet.PrintJobs
import app.printjet.PrintRunner
import app.printjet.PrintSettings
import app.printjet.TwoSided
import app.printjet.pdftools.LockedPdf
import java.io.File
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrintScreen(model: AppModel, state: DocState, onBack: () -> Unit, onPrinters: () -> Unit, onPrint: (List<Int>) -> Unit = model::print) {
    val doc = (state as? DocState.Ready)?.doc
    val job by model.job.collectAsState()
    val jobShown by model.jobShown.collectAsState()
    // [atTop]: the bar is at the top of the screen, under the status bar (not in tabletop's bottom half).
    val topBar: @Composable (atTop: Boolean) -> Unit = { atTop ->
        // Tall enough for the title and the line under it at large text sizes (200 % on the
        // Fold's cover screen), which the bar's usual 64 dp would cut off.
        val twoLines = with(LocalDensity.current) {
            MaterialTheme.typography.titleLarge.lineHeight.toDp() + MaterialTheme.typography.bodySmall.lineHeight.toDp()
        } + 12.dp
        TopAppBar(
            expandedHeight = maxOf(TopAppBarDefaults.TopAppBarExpandedHeight, if (state is DocState.Failed || state == DocState.Loading) 0.dp else twoLines),
            windowInsets = if (atTop) TopAppBarDefaults.windowInsets else WindowInsets(0),
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
            title = {
                Column {
                    Text(
                        when (state) {
                            DocState.Loading -> "Opening…"
                            is DocState.Failed -> "Can't open file"
                            is DocState.Converting -> state.title
                            is DocState.Locked -> state.title
                            is DocState.Ready -> state.doc.title
                        },
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    doc?.let {
                        Text(
                            if (it.pageCount == 1) "1 page" else "${it.pageCount} pages",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                    if (state is DocState.Converting) {
                        Text(
                            "Word to PDF",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                }
            },
            actions = { doc?.takeIf { it.kind != PrintDocument.Kind.TEST_PAGE }?.let { KeepButton(model, it) } },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
        )
    }
    // A file dropped here from another app opens as a new document, as a new share does.
    FileDropArea(model, Modifier.fillMaxSize(), enabled = !(job != null && jobShown)) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            // The window's layout, as the app's root decided it: this screen fills the window, and
            // deciding from its own place would change while it slides in.
            val layout = LocalWindowLayout.current
            if (state is DocState.Ready) {
                // Keyed on the document: when one replaces another between two frames (without the
                // Opening… state in between), nothing of the old one (its page sizes, the sheet shown)
                // is used for the new one.
                key(state.doc.id) { ReadyContent(model, state.doc, layout, onTop = !(job != null && jobShown), topBar, onPrinters, onPrint) }
            } else Column(Modifier.fillMaxSize()) {
                topBar(true)
                when (state) {
                    DocState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    is DocState.Failed -> EmptyState(
                        Icons.Outlined.Description, "This file can't be printed", state.message,
                        Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                    ) {
                        Button(onClick = onBack) { Text("Back") }
                    }
                    is DocState.Converting -> WordConverting(model)
                    is DocState.Locked -> UnlockDialog(LockedPdf(state.title, File(state.title), state.wrong), true, "Cancel", model::unlock, onBack)
                    is DocState.Ready -> {}
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReadyContent(
    model: AppModel,
    doc: PrintDocument,
    layout: WindowLayout,
    onTop: Boolean,
    topBar: @Composable (atTop: Boolean) -> Unit,
    onPrinters: () -> Unit,
    onPrint: (List<Int>) -> Unit
) {
    // The saved options (changed by the rows below) and, in [look], how they apply to this
    // document: an actual-size picture (the passport sheet) prints one to a sheet at 100 %.
    val settings by model.settings.collectAsState()
    val look = doc.settingsFor(settings)
    val printer by model.selected.collectAsState()
    val readiness by model.readiness.collectAsState()
    val job by model.job.collectAsState()
    val facts by model.facts.collectAsState()
    // A job being prepared or sent; one the printer already has doesn't hold up the next.
    val busy = PrintJobs.blocks(job)
    val photos = doc.kind == PrintDocument.Kind.IMAGES
    // Fit, Fill, scale, margins and n-up don't apply to a picture printed at its real size.
    val actualSize = doc.actualSize
    val known = printer?.let { facts[it.key] }
    val caps = known?.caps
    val duplex = (known?.duplex ?: printer?.duplex) == true
    val colorPrinter = (known?.color ?: printer?.color) != false
    // Which pages print is chosen per document (kept by the model, with the document); the rest
    // is remembered per printer.
    val count = doc.pageCount
    val choice = model.pageChoice
    var sheet by remember { mutableStateOf<OptionSheet?>(null) }
    // Saved under the document's own key, so after Android closes PrintJet it opens again only
    // over the same document.
    var seeAll by rememberSaveable(doc, key = "see-all-pages:${doc.id}") { mutableStateOf(false) }
    val sizes by produceState<List<Pair<Double, Double>>?>(null, doc) {
        value = withContext(model.renderDispatcher) { runCatching { doc.pageSizes() }.getOrNull() }
    }
    val pages = remember(doc, choice) { Imposition.pages(count, choice) }
    // The ticks on the page strip: exactly the pages in [pages], which the plan and the job get.
    val ticked = remember(doc, choice) { PagePicker.ticked(count, choice) }
    val nothing = remember(doc, choice) { PagePicker.nothingReason(choice, count, photos) }
    // The sheets as they will print (before copies), one side at a time.
    val faces = remember(sizes, look, pages) {
        sizes?.let { sz -> Imposition.faces(pages, { sz[it] }, look) }
    }
    val plan = remember(sizes, look, pages, duplex) {
        sizes?.let { sz -> PrintRunner.withoutBlankBacks(Imposition.plan(Imposition.faces(pages, { sz[it] }, look), look, duplex)) }
    }
    // Made once per document, so a tap redraws only the page it changed.
    val toggle: (Int) -> Unit = remember(model, doc) { { i -> model.choosePages(doc) { PagePicker.toggle(it, doc.pageCount, i) } } }
    val changePages: ((PageChoice) -> PageChoice) -> Unit = remember(model, doc) { { change -> model.choosePages(doc, change) } }
    val pageCount = faces?.size ?: 0
    val pager = rememberPagerState { pageCount.coerceAtLeast(1) }
    // The full-screen viewer, open on this sheet; kept through rotation, for this document only.
    var viewerAt by rememberSaveable(doc, key = "sheet-viewer:${doc.id}") { mutableStateOf<Int?>(null) }
    val sheetLook = if (colorPrinter) look else look.copy(color = false)
    val scope = rememberCoroutineScope()

    // The preview: a fixed height above the controls in one column; the whole pane beside or
    // above them in two.
    val previewHeight = (layout.height * 0.5f).coerceIn(240f, 380f).dp
    val previewPane: @Composable (modifier: Modifier, fill: Boolean) -> Unit = { modifier, fill ->
        // Preview on a neutral backdrop, one sheet side at a time.
        Column(modifier.background(MaterialTheme.colorScheme.surfaceContainer).testTag("print-preview-pane")) {
            HorizontalPager(
                state = pager,
                contentPadding = PaddingValues(horizontal = if (fill) (if (pageCount > 1) 48.dp else 24.dp) else if (pageCount > 1) 64.dp else 40.dp, vertical = 20.dp),
                pageSpacing = 16.dp,
                modifier = if (fill) Modifier.fillMaxWidth().weight(1f) else Modifier.fillMaxWidth().height(previewHeight)
            ) { index ->
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    val face = faces?.getOrNull(index)
                    when {
                        faces == null -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        face == null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("Nothing to print", style = MaterialTheme.typography.titleMedium)
                            Text(
                                nothing ?: "No pages chosen",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                        }
                        else -> Sheet(model, doc, face, sheetLook, label = "Sheet ${index + 1}", onOpen = { viewerAt = index })
                    }
                }
            }
            if (pageCount > 1 || (pageCount == 1 && (count > 1 || look.layout != Layout.SINGLE))) {
                val current = pager.currentPage.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
                val onSheet = faces?.getOrNull(current)?.let { pagesOn(it, photos) }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .padding(start = 16.dp, end = 8.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        sheetLabel(current, pageCount, look.twoSided) + (onSheet?.let { " · $it" } ?: ""),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
    val controlsPane: @Composable (modifier: Modifier) -> Unit = { modifier ->
        Column(modifier.testTag("print-controls-pane").padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // Made from a Word file: save or share the PDF itself, page numbers, what was left out.
            if (doc.word != null) WordPanel(model, doc)
            // Every page, ticked when it prints: tap one to skip it. Not for a single page.
            if (count > 1) {
                PagesCard(
                    doc, sizes, ticked, model.thumbnails,
                    onToggle = toggle,
                    onAll = { changePages { PagePicker.all(it, count) } },
                    onNone = { changePages { PagePicker.none(it) } },
                    onSeeAll = { seeAll = true }
                )
            }
            Panel(onClick = onPrinters) {
                Row2(
                    headline = printer?.displayName ?: "Choose a printer",
                    supporting = printer?.subtitle ?: "None selected",
                    leading = { IconBadge(Icons.Outlined.Print, size = 40.dp) }
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (printer != null) StatusPill(readiness)
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = "Change printer",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Panel {
                SettingLine(Icons.Outlined.ContentCopy, "Copies") {
                    Stepper(settings.copies, { model.update(settings.copy(copies = it)) })
                }
                if (settings.copies > 1) {
                    RowDivider()
                    SettingLine(Icons.Outlined.Layers, "Collate") {
                        Switch(checked = settings.collate, onCheckedChange = { model.update(settings.copy(collate = it)) })
                    }
                }
                RowDivider()
                SettingLine(Icons.Outlined.InvertColors, "Colour") {
                    Choice(
                        listOf(true to "Colour", false to "B&W"),
                        if (colorPrinter) settings.color else false,
                        enabled = colorPrinter
                    ) { model.update(settings.copy(color = it)) }
                }
            }

            Panel {
                OptionLink(Icons.Outlined.Description, "Pages", OptionSummary.pages(choice, count)) { sheet = OptionSheet.PAGES }
                RowDivider()
                if (!actualSize) {
                    OptionLink(Icons.Outlined.GridView, "Pages per sheet", OptionSummary.layout(settings)) { sheet = OptionSheet.LAYOUT }
                    RowDivider()
                    // The passport sheet is one picture with no back: it always prints on one side.
                    OptionLink(Icons.Outlined.Flip, "Two-sided", OptionSummary.sides(look, plan)) { sheet = OptionSheet.SIDES }
                    RowDivider()
                }
                if (actualSize) {
                    // No Fit / Fill, scale, margins or position for the passport sheet or an ID card: a line saying why.
                    Row2(
                        headline = "Actual size",
                        supporting = "Prints at actual size, centred on the paper." + if (photos) " On 4×6 in photo paper it fills the page." else "",
                        leading = { Icon(Icons.Outlined.AspectRatio, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp)) }
                    )
                } else {
                    OptionLink(Icons.Outlined.AspectRatio, "Size and position", OptionSummary.size(settings, photos)) { sheet = OptionSheet.SIZE }
                }
                RowDivider()
                OptionLink(Icons.Outlined.Tune, "Paper and quality", OptionSummary.paper(settings, colorPrinter)) { sheet = OptionSheet.PAPER }
            }
        }
    }
    // What will print, and the one primary action; always on screen, under the controls.
    val canPrint = (printer == null || (plan?.sheets ?: 0) > 0) && !busy
    // The pages as ticked now, even if this frame hasn't caught up with the last tap.
    val printNow = {
        if (printer == null) onPrinters()
        else Imposition.pages(count, model.pageChoice).takeIf { it.isNotEmpty() }?.let(onPrint)
    }
    // Ctrl+P on a keyboard does what the button does, only while this screen is on top: not
    // from under the job screen, where Print would start another job (or one over the stack
    // waiting to be turned over).
    val latestCan by rememberUpdatedState(canPrint)
    val latestPrint by rememberUpdatedState(printNow)
    if (onTop) DisposableEffect(Unit) {
        val handler = { if (latestCan) { latestPrint(); true } else false }
        KeyShortcuts.print = handler
        onDispose { if (KeyShortcuts.print === handler) KeyShortcuts.print = null }
    }
    val footer: @Composable () -> Unit = {
        // Beside large text the words would get a few letters a line: then the button goes under them.
        val large = isTextLarge()
        @Composable
        fun Words(modifier: Modifier) = Column(modifier) {
            val sheets = plan?.sheets ?: 0
            Text(
                if (nothing != null) "Nothing to print" else "$sheets ${if (sheets == 1) "sheet" else "sheets"} of paper",
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                nothing ?: when (plan?.sides) {
                    TwoSided.MANUAL -> "Two-sided by hand: you'll turn the stack over once"
                    TwoSided.PRINTER -> "${settings.paper.label} · printed on both sides"
                    else -> "${settings.paper.label} · ${if (settings.color && colorPrinter) "Colour" else "Black & white"}"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (nothing != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (large) 3 else 2
            )
        }
        @Composable
        fun PrintButton(modifier: Modifier) = Button(
            onClick = { printNow() },
            modifier = modifier,
            enabled = canPrint,
            contentPadding = PaddingValues(horizontal = 28.dp, vertical = 14.dp)
        ) {
            Icon(Icons.Outlined.Print, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(if (printer == null) "Choose printer" else if (busy) "Printing…" else "Print")
        }
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                val place = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                if (large) Column(place, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Words(Modifier.fillMaxWidth())
                    PrintButton(Modifier.fillMaxWidth())
                } else Row(place, verticalAlignment = Alignment.CenterVertically) {
                    Words(Modifier.weight(1f))
                    Spacer(Modifier.width(12.dp))
                    PrintButton(Modifier)
                }
            }
        }
    }

    // One column ↔ two panes (rotating the inner screen, unfolding): the preview and the
    // controls move to their new place rather than being made again, so the page strip's
    // scroll, the Word panel's Save PDF in progress and the sheets drawn are kept, and the
    // controls stay scrolled where they were.
    val latestPreview by rememberUpdatedState(previewPane)
    val latestControls by rememberUpdatedState(controlsPane)
    val preview = remember { movableContentOf { m: Modifier, fill: Boolean -> latestPreview(m, fill) } }
    val controls = remember { movableContentOf { m: Modifier -> latestControls(m) } }
    val scroll = rememberScrollState()
    val previewPx = with(LocalDensity.current) { previewHeight.roundToPx() }
    // In one column the preview scrolls above the controls; in two it doesn't. Read before the
    // new arrangement is measured (which clamps the scroll), applied once it has been.
    val switch = remember { PaneSwitch(layout.panes) }
    if (switch.panes != layout.panes) {
        val wasSingle = switch.panes == Panes.SINGLE
        if (wasSingle != (layout.panes == Panes.SINGLE)) {
            switch.target = when {
                // At the end (Print's last options): stay at the end.
                scroll.maxValue > 0 && scroll.value >= scroll.maxValue -> Int.MAX_VALUE
                else -> (if (wasSingle) scroll.value - previewPx else scroll.value + previewPx).coerceAtLeast(0)
            }
        }
        switch.panes = layout.panes
    }
    LaunchedEffect(layout.panes) {
        val target = switch.target ?: return@LaunchedEffect
        switch.target = null
        withFrameNanos { }
        scroll.scrollTo(target)
    }
    val gap = (layout.secondStart - layout.firstEnd).coerceAtLeast(0f).dp
    when (layout.panes) {
        // Phones, the cover screen, a narrow split screen: the preview above the controls.
        Panes.SINGLE -> Column(Modifier.fillMaxSize()) {
            topBar(true)
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(scroll)
            ) {
                preview(Modifier.fillMaxWidth(), false)
                controls(
                    Modifier
                        .align(Alignment.CenterHorizontally)
                        .widthIn(max = MAX_CONTENT_WIDTH + 32.dp)
                        .fillMaxWidth()
                )
            }
            footer()
        }
        // Unfolded, or half open like a book: the preview on the left (up to the hinge), the
        // controls and Print on the right.
        Panes.SIDE_BY_SIDE -> Row(Modifier.fillMaxSize()) {
            Column(Modifier.width(layout.firstEnd.dp).fillMaxHeight()) {
                topBar(true)
                preview(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom + WindowInsetsSides.Start)),
                    true
                )
            }
            if (gap > 0.dp) Spacer(Modifier.width(gap))
            // Clear of a navigation bar or camera cutout on the right (a phone on its side).
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.End))
            ) {
                Spacer(Modifier.windowInsetsTopHeight(WindowInsets.statusBars))
                controls(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(scroll)
                        .padding(top = 8.dp)
                )
                footer()
            }
        }
        // Half open on a table: the sheet stands on the top half; everything to touch, Back
        // included, lies on the bottom half.
        Panes.TOP_AND_BOTTOM -> Column(Modifier.fillMaxSize()) {
            preview(
                Modifier
                    .height(layout.firstEnd.dp)
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.statusBars),
                true
            )
            if (gap > 0.dp) Spacer(Modifier.height(gap))
            Column(Modifier.weight(1f).fillMaxWidth()) {
                topBar(false)
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(scroll)
                ) {
                    controls(
                        Modifier
                            .align(Alignment.CenterHorizontally)
                            .widthIn(max = MAX_CONTENT_WIDTH + 32.dp)
                            .fillMaxWidth()
                    )
                }
                footer()
            }
        }
    }

    sheet?.let { which ->
        OptionSheetHost(
            which,
            OptionContext(model, doc, settings, choice, changePages, caps, duplex, colorPrinter, plan, sizes),
            onDismiss = { sheet = null }
        )
    }

    val shownFaces = faces
    viewerAt?.let { at ->
        if (!shownFaces.isNullOrEmpty()) {
            SheetViewer(model, doc, shownFaces, sheetLook, at, photos) { last ->
                viewerAt = null
                // Back on the print screen at the sheet looked at last.
                scope.launch { pager.scrollToPage(last.coerceIn(0, (pager.pageCount - 1).coerceAtLeast(0))) }
            }
        }
    }

    if (seeAll && count > 1) {
        PagePickerSheet(
            doc, sizes, choice, model.thumbnails,
            onToggle = toggle,
            onSet = { set -> changePages { PagePicker.show(it, count, set) } },
            onDismiss = { seeAll = false }
        )
    }
}

/** "page 3", "pages 1, 2" or "pages 1–4": which pages a sheet side carries. */
internal fun pagesOn(face: Face, photos: Boolean): String? {
    val n = face.placements.map { it.item + 1 }.distinct()
    if (n.isEmpty()) return null
    val word = if (photos) "photo" else "page"
    if (n.size == 1) return "$word ${n[0]}"
    val run = n.size > 2 && n.zipWithNext().all { (a, b) -> b == a + 1 }
    return "${word}s " + if (run) "${n.first()}–${n.last()}" else n.joinToString(", ")
}

/** A row that opens a group of options: icon, title, current value, chevron. */
@Composable
private fun OptionLink(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, value: String, onClick: () -> Unit) {
    Row2(
        headline = title,
        supporting = value,
        leading = { Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp)) },
        onClick = onClick
    ) {
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SettingLine(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, control: @Composable () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp)
            .height(44.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(16.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        control()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> Choice(options: List<Pair<T, String>>, selected: T, enabled: Boolean = true, onSelect: (T) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.width((options.size * 88).dp)) {
        options.forEachIndexed { i, (value, label) ->
            SegmentedButton(
                selected = value == selected,
                onClick = { onSelect(value) },
                enabled = enabled,
                shape = SegmentedButtonDefaults.itemShape(i, options.size),
                icon = {},
                label = { Text(label, maxLines = 1) }
            )
        }
    }
}

/**
 * One side of a sheet with its pages drawn on it, exactly as [PrintDocument.renderFace] prints it.
 * A tap opens it full screen ([onOpen]).
 */
@Composable
private fun Sheet(model: AppModel, doc: PrintDocument, face: Face, settings: PrintSettings, label: String, onOpen: () -> Unit) {
    val paper = settings.paper
    // Only what changes the drawing; copies, quality and the like don't redraw the preview.
    val look = drawingLook(settings)
    val bitmap by produceState<ImageBitmap?>(null, doc, face, look) {
        val w = 720
        val h = w * paper.heightPt / paper.widthPt
        value = withContext(model.renderDispatcher) {
            runCatching { doc.renderFace(face, look, w, h, grey = !look.color).asImageBitmap() }.getOrNull()
        }
    }
    // As tall as the page allows, or as wide when the pane is narrow (one half of a Fold half
    // open like a book).
    Box(
        Modifier
            .aspectRatio(paper.widthPt.toFloat() / paper.heightPt, matchHeightConstraintsFirst = true)
            .shadow(6.dp, RoundedCornerShape(2.dp))
            .background(Color.White, RoundedCornerShape(2.dp))
            .border(0.5.dp, Color.Black.copy(alpha = 0.08f), RoundedCornerShape(2.dp))
            .clickable(onClickLabel = "Open full screen", role = Role.Image, onClick = onOpen)
            .semantics { contentDescription = label }
    ) {
        bitmap?.let {
            Image(it, contentDescription = null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
        } ?: CircularProgressIndicator(Modifier.align(Alignment.Center).size(24.dp), strokeWidth = 2.dp)
    }
}

/** Which arrangement the print screen last had, and where to scroll once it has changed. */
private class PaneSwitch(var panes: Panes) {
    var target: Int? = null
}
