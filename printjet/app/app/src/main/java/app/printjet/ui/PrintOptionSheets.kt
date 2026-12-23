package app.printjet.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import app.printjet.AppModel
import app.printjet.Fit
import app.printjet.FlipEdge
import app.printjet.Imposition
import app.printjet.JobPlan
import app.printjet.Layout
import app.printjet.Margins
import app.printjet.Orientation
import app.printjet.PageChoice
import app.printjet.PagePicker
import app.printjet.PageSet
import app.printjet.Paper
import app.printjet.PaperType
import app.printjet.Position
import app.printjet.PrintDocument
import app.printjet.PrintSettings
import app.printjet.PrinterCaps
import app.printjet.Quality
import app.printjet.TwoSided

/** The groups of print options, each opened from a row of the print screen. */
enum class OptionSheet(val title: String) {
    PAGES("Pages"),
    LAYOUT("Pages per sheet"),
    SIDES("Two-sided printing"),
    SIZE("Size and position"),
    PAPER("Paper and quality")
}

/** Everything an option sheet needs to show and change. */
class OptionContext(
    val model: AppModel,
    val doc: PrintDocument,
    val settings: PrintSettings,
    val choice: PageChoice,
    /** Changes the page choice from the one it is when applied, so quick taps all count. */
    val changePages: ((PageChoice) -> PageChoice) -> Unit,
    val caps: PrinterCaps?,
    val duplex: Boolean,
    val colorPrinter: Boolean,
    val plan: JobPlan?,
    /** Page sizes in points, null until read. */
    val sizes: List<Pair<Double, Double>>? = null
) {
    val photos get() = doc.kind == PrintDocument.Kind.IMAGES
    /** How [settings] apply to this document (one to a sheet for the actual-size passport sheet); changes go to [settings]. */
    val look get() = doc.settingsFor(settings)
    fun update(s: PrintSettings) = model.update(s)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OptionSheetHost(which: OptionSheet, c: OptionContext, onDismiss: () -> Unit) {
    PrintJetSheet(onDismissRequest = onDismiss) {
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(which.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            TextButton(onClick = onDismiss) { Text("Done") }
        }
        if (which == OptionSheet.PAGES) {
            PagesSheet(c)
        } else {
            Column(
                Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 28.dp)
            ) {
                when (which) {
                    OptionSheet.LAYOUT -> LayoutSheet(c)
                    OptionSheet.SIDES -> SidesSheet(c)
                    OptionSheet.SIZE -> SizeSheet(c)
                    OptionSheet.PAPER -> PaperSheet(c)
                    OptionSheet.PAGES -> {}
                }
            }
        }
    }
}

// ---- Pages ----

@Composable
private fun PagesSheet(c: OptionContext) {
    val count = c.doc.pageCount
    val choice = c.choice
    val change = c.changePages
    // The same ticks as the page strip on the print screen: exactly the pages that print.
    val ticked = remember(choice, count) { PagePicker.ticked(count, choice) }
    val toggle: (Int) -> Unit = remember(change, count) { { i -> change { PagePicker.toggle(it, count, i) } } }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(96.dp),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 28.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        full {
            Column {
                PageSet.entries.forEach { set ->
                    if (set == PageSet.SELECTED && count < 2) return@forEach
                    ChoiceRow(
                        set.label,
                        detail = PagePicker.setDetail(set, count),
                        selected = choice.set == set,
                        enabled = !(set == PageSet.EVEN && count < 2)
                    ) {
                        // Choosing pages starts from the pages picked before, or else from what prints now.
                        change { PagePicker.show(it, count, set) }
                    }
                }
            }
        }
        if (choice.set == PageSet.RANGE) {
            full { PageRangeField(choice.range, count) { text -> change { it.copy(range = text) } } }
        }
        if (choice.set == PageSet.SELECTED) {
            full {
                Row(Modifier.padding(start = 24.dp, end = 12.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${ticked.size} of $count will print",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .weight(1f)
                            .semantics { liveRegion = LiveRegionMode.Polite }
                    )
                    TextButton(onClick = { change { PagePicker.pickAll(it, count) } }, enabled = ticked.size < count) { Text("All") }
                    TextButton(onClick = { change { PagePicker.none(it) } }, enabled = ticked.isNotEmpty()) { Text("None") }
                }
            }
            items(count, key = { it }) { i ->
                val shape = pageShape(c.sizes, i)
                PickThumb(
                    c.doc, i, i in ticked, c.photos, shape,
                    frame = DpSize(72.dp, 96.dp), maxEdge = 320,
                    thumbs = c.model.thumbnails, onToggle = toggle,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        full {
            Column {
                SwitchRow(
                    "Print in reverse order",
                    "Last page first, so the stack comes out in order on printers that stack face up.",
                    choice.reverse
                ) { on -> change { it.copy(reverse = on) } }
            }
        }
    }
}

/**
 * The pages to print, typed. What is typed is kept here too: the model's copy ([range]) comes back
 * a moment late, and on a slow phone the letters typed meanwhile would be lost.
 */
@Composable
internal fun PageRangeField(range: String, count: Int, onRange: (String) -> Unit) {
    var typed by remember { mutableStateOf(range) }
    val bad = typed.isNotBlank() && Imposition.parseRange(typed, count) == null
    OutlinedTextField(
        value = typed,
        onValueChange = { typed = it.take(200); onRange(typed) },
        label = { Text("Pages to print") },
        placeholder = { Text("For example 1-3, 5, 8-") },
        singleLine = true,
        isError = bad,
        supportingText = {
            Text(
                if (bad) "Use page numbers from 1 to $count, with commas and dashes."
                else "\"8-\" means page 8 to the end. \"3-1\" prints backwards."
            )
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp)
    )
}

/** A full-width row of the grid, back out to the sheet's edges past the grid's side padding. */
private fun LazyGridScope.full(content: @Composable () -> Unit) =
    item(span = { GridItemSpan(maxLineSpan) }) {
        Box(
            Modifier.layout { m, c ->
                val extra = 36.dp.roundToPx()
                val w = c.maxWidth + extra
                val p = m.measure(c.copy(minWidth = w, maxWidth = w))
                layout(c.maxWidth, p.height) { p.place(-extra / 2, 0) }
            }
        ) { content() }
    }

// ---- Pages per sheet ----

@Composable
private fun LayoutSheet(c: OptionContext) {
    val s = c.settings
    Spacer(Modifier.height(4.dp))
    // Nine ways in one menu: pages per sheet, posters and the booklet.
    DropdownField("Layout", Layout.entries, s.layout, { it.label }, ::layoutDetail) { c.update(s.copy(layout = it)) }
    // What the chosen layout does, where it needs saying.
    when {
        s.layout.isPoster -> Note("Enlarges each page across ${s.layout.poster * s.layout.poster} sheets you trim and tape together, with cut lines.")
        s.layout == Layout.BOOKLET -> Note(
            "Fold the printed stack in half to read it like a book. " + if (c.duplex) "Booklets print on both sides. Choose Both sides (printer) in Two-sided printing to let the printer turn the paper."
            else "Your printer prints one side at a time, so PrintJet will ask you to turn the stack over halfway."
        )
        else -> {}
    }
    SwitchRow("Print border lines", "A thin frame around each page on the sheet.", s.borderLines) { c.update(s.copy(borderLines = it)) }
    // A new document starts at one page per sheet again (PrintSettings.forNewDocument).
    Note(JUST_THIS_DOCUMENT)
}

// ---- Two-sided ----

@Composable
private fun SidesSheet(c: OptionContext) {
    val s = c.settings
    // A new document starts one-sided again; the turning-over choices below are kept.
    Note("One side or two is just for this document. How to turn the paper is kept.")
    TwoSided.entries.forEach { side ->
        ChoiceRow(
            side.label,
            when (side) {
                TwoSided.ONE -> null
                TwoSided.PRINTER -> if (c.duplex) "Your printer turns the paper itself" else "Your printer can't print the back by itself"
                TwoSided.MANUAL -> "PrintJet prints the fronts, you turn the stack over, then it prints the backs"
            },
            selected = s.sides == side,
            enabled = side != TwoSided.PRINTER || c.duplex
        ) { c.update(s.copy(sides = side)) }
    }
    val booklet = c.look.layout == Layout.BOOKLET
    if (booklet) Note("Booklets always print on both sides.")
    if (s.sides != TwoSided.ONE && !booklet) {
        Section("Binding")
        FlipEdge.entries.forEach { e -> ChoiceRow(e.label, null, s.flip == e) { c.update(s.copy(flip = e)) } }
    }
    if (c.plan?.isManual == true || s.sides == TwoSided.MANUAL) {
        Section("Turning over by hand")
        SwitchRow("Print backs in reverse order", null, s.reverseBacks) { c.update(s.copy(reverseBacks = it)) }
        SwitchRow("Turn backs upside down", null, s.rotateBacks) { c.update(s.copy(rotateBacks = it)) }
        Note(
            "Most printers need the backs in reverse order. If side 2 comes out on the wrong sheet or upside down, " +
                "change these and try 2 pages first. PrintJet remembers your choice for this printer."
        )
    }
}

// ---- Size and position ----

@Composable
private fun SizeSheet(c: OptionContext) {
    val s = c.settings
    Spacer(Modifier.height(4.dp))
    val fit = s.scaling(c.photos)
    val fits = if (c.photos) listOf(Fit.FIT, Fit.FILL, Fit.STRETCH) else listOf(Fit.FIT, Fit.ACTUAL)
    DropdownField("Scaling", fits, fit, ::scaleLabel, { scaleDetail(it, c.photos) }) {
        c.update(if (c.photos) s.copy(fit = it) else s.copy(docFit = it))
    }
    Note(scaleDetail(fit, c.photos))
    if (!c.photos) {
        if (fit == Fit.ACTUAL) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 24.dp, end = 16.dp, top = 0.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Scale", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                ScaleStepper(s.scalePercent) { c.update(s.copy(scalePercent = it)) }
            }
        }
    }
    Section("Orientation")
    Segmented(Orientation.entries.map { it to it.label }, s.orientation) { c.update(s.copy(orientation = it)) }
    Note("Auto turns each page to suit the sheet.")
    Spacer(Modifier.height(8.dp))
    DropdownField("Margins", Margins.entries, s.margins, { it.label }, { null }) { c.update(s.copy(margins = it)) }
    if (s.margins == Margins.NONE) Note("Most printers can't print right to the edge; with no margins the outer few millimetres may be cut off.")
    Section("Position")
    Segmented(Position.entries.map { it to it.label }, s.position) { c.update(s.copy(position = it)) }
}

private fun scaleDetail(f: Fit, photos: Boolean) = when (f) {
    Fit.FIT -> if (photos) "Whole photo, keeps its shape" else "Whole page, inside the margins"
    Fit.FILL -> "Fills the space, trims the edges"
    Fit.STRETCH -> "Fills the space, may change its shape"
    Fit.ACTUAL -> "Printed at its own size, or the scale below"
}

/** The menu's second line for a layout, where its name doesn't say it all. */
private fun layoutDetail(l: Layout): String? = when {
    l.isPoster -> "${l.poster * l.poster} sheets per page, with cut lines"
    l == Layout.BOOKLET -> "Fold the printed stack in half"
    else -> null
}

private fun scaleLabel(f: Fit) = when (f) {
    Fit.FIT -> "Scale to fit"
    Fit.FILL -> "Crop to fill"
    Fit.STRETCH -> "Stretch to fit"
    Fit.ACTUAL -> "Actual size"
}

@Composable
private fun ScaleStepper(value: Int, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { onChange((value - 10).coerceAtLeast(PrintSettings.MIN_SCALE)) }, enabled = value > PrintSettings.MIN_SCALE) { Text("−10") }
        Text("$value%", style = MaterialTheme.typography.titleMedium, modifier = Modifier.width(56.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        TextButton(onClick = { onChange((value + 10).coerceAtMost(PrintSettings.MAX_SCALE)) }, enabled = value < PrintSettings.MAX_SCALE) { Text("+10") }
    }
}

// ---- Paper and quality ----

/** Under the Pages per sheet and Two-sided choices: a new document starts without them. */
private const val JUST_THIS_DOCUMENT = "Just for this document."

/** Short enough to fit a phone without scrolling: two menus, then quality and colour. */
@Composable
private fun PaperSheet(c: OptionContext) {
    val s = c.settings
    val offered = (c.caps?.papers(paperChoices(c.photos)) ?: paperChoices(c.photos)).let { if (s.paper in it) it else it + s.paper }
    Spacer(Modifier.height(4.dp))
    DropdownField("Paper size", offered, s.paper, { it.label }, { it.detail }) { c.update(s.copy(paper = it)) }
    DropdownField("Paper type", PaperType.entries, s.paperType, { it.label }, { null }) { c.update(s.copy(paperType = it)) }
    Section("Quality")
    val qualities = c.caps?.qualityChoices() ?: Quality.entries
    Segmented(qualities.map { it to it.label }, s.quality.takeIf { it in qualities } ?: Quality.NORMAL) { c.update(s.copy(quality = it)) }
    Section("Colour")
    Segmented(listOf(true to "Colour", false to "Black & white"), if (c.colorPrinter) s.color else false, enabled = c.colorPrinter) {
        c.update(s.copy(color = it))
    }
    if (!c.colorPrinter) Note("This printer prints in black and white.")
    // PrintSettings.forNewDocument keeps these; photo paper is for this document only.
    Note("Paper size, quality and colour are kept for your next print.")
}

/**
 * A read-only field showing [selected] under [label]; a tap opens a menu of [options], each with
 * its [detail] in smaller text. TalkBack reads the label and the value, and that it opens a list.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> DropdownField(
    label: String,
    options: List<T>,
    selected: T,
    text: (T) -> String,
    detail: (T) -> String?,
    onSelect: (T) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(
        expanded = open,
        onExpandedChange = { open = it },
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 6.dp)
    ) {
        OutlinedTextField(
            value = text(selected),
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = open) },
            modifier = Modifier
                .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                .fillMaxWidth()
        )
        ExposedDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(text(option), style = MaterialTheme.typography.bodyLarge)
                            detail(option)?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    },
                    leadingIcon = {
                        RadioButton(selected = option == selected, onClick = null)
                    },
                    onClick = {
                        onSelect(option)
                        open = false
                    },
                    contentPadding = ExposedDropdownMenuDefaults.ItemContentPadding,
                    // TalkBack says which one is chosen, as the old lists did.
                    modifier = Modifier.semantics { this.selected = option == selected }
                )
            }
        }
    }
}

/** Paper sizes offered for photos and for documents, most used first. */
fun paperChoices(photos: Boolean): List<Paper> =
    if (photos) listOf(Paper.A4, Paper.LETTER, Paper.PHOTO_4X6, Paper.PHOTO_5X7, Paper.PHOTO_3_5X5, Paper.PHOTO_8X10, Paper.A5, Paper.A6, Paper.LEGAL, Paper.B5)
    else listOf(Paper.A4, Paper.LETTER, Paper.LEGAL, Paper.A5, Paper.A6, Paper.B5)

// ---- Pieces ----

@Composable
private fun Section(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 4.dp)
    )
}

@Composable
private fun Note(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp)
    )
}

/** A radio row: label, optional detail, disabled with its reason. */
@Composable
private fun ChoiceRow(label: String, detail: String?, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 52.dp)
            .padding(start = 12.dp, end = 24.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled, modifier = Modifier.padding(12.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                label,
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
            )
            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@Composable
private fun SwitchRow(label: String, detail: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .heightIn(min = 56.dp)
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Spacer(Modifier.width(16.dp))
        Switch(checked = checked, onCheckedChange = null)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> Segmented(options: List<Pair<T, String>>, selected: T, enabled: Boolean = true, onSelect: (T) -> Unit) {
    SingleChoiceSegmentedButtonRow(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 6.dp)
            .height(IntrinsicSize.Min)
    ) {
        options.forEachIndexed { i, (value, label) ->
            SegmentedButton(
                // All as tall as the tallest, when one label takes two lines.
                modifier = Modifier.fillMaxHeight(),
                selected = value == selected,
                onClick = { onSelect(value) },
                enabled = enabled,
                shape = SegmentedButtonDefaults.itemShape(i, options.size),
                icon = {},
                // Two lines at large text sizes on a narrow window (the Fold's cover screen at
                // 200 %), rather than "Black &" cut short.
                label = { Text(label, maxLines = 2, textAlign = TextAlign.Center) }
            )
        }
    }
}

// ---- Summaries for the print screen's rows ----

object OptionSummary {
    fun pages(choice: PageChoice, count: Int): String {
        var s = when (choice.set) {
            PageSet.ALL -> if (count == 1) "1 page" else "All $count pages"
            PageSet.ODD, PageSet.EVEN -> choice.set.label
            PageSet.SELECTED -> "${choice.selected.count { it in 0 until count }} of $count chosen"
            PageSet.RANGE -> if (choice.range.isBlank()) "Range" else "Pages ${choice.range.trim()}"
        }
        if (choice.reverse) s += ", reversed"
        return s
    }

    fun layout(s: PrintSettings): String = s.layout.short + if (s.borderLines) " · Borders" else ""

    fun sides(s: PrintSettings, plan: JobPlan?): String {
        val sides = plan?.sides ?: s.sides
        if (s.layout == Layout.BOOKLET) return if (sides == TwoSided.MANUAL) "Booklet, two-sided by hand" else "Booklet, two-sided"
        return sides.short
    }

    fun size(s: PrintSettings, photos: Boolean): String {
        val fit = s.scaling(photos)
        val scale = when {
            fit == Fit.ACTUAL && s.scalePercent != 100 -> "${s.scalePercent}%"
            else -> fit.label
        }
        return listOf(scale, s.orientation.label, s.margins.short + if (s.margins == Margins.NONE) "" else " margins", s.position.label)
            .joinToString(" · ")
    }

    fun paper(s: PrintSettings, colorPrinter: Boolean): String =
        listOf(s.paper.label, s.paperType.label, s.quality.label, if (s.color && colorPrinter) "Colour" else "Black & white").joinToString(" · ")
}
