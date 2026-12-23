package app.printjet.markup

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.lifecycle.viewModelScope
import app.printjet.docscan.OcrScript
import app.printjet.files.Doc
import app.printjet.files.Library
import app.printjet.files.NewDoc
import app.printjet.pdftools.PagePicture
import app.printjet.pdftools.PdfFile
import app.printjet.pdftools.PdfModel
import app.printjet.pdftools.PdfPictures
import app.printjet.pdftools.PdfStamp
import app.printjet.pdftools.PdfTools
import app.printjet.pdftools.PdfTraits
import app.printjet.pdftools.Signature
import app.printjet.pdftools.fit
import app.printjet.scan.Corners
import app.printjet.scan.ScanImaging
import app.printjet.text.DocText
import app.printjet.text.LittleText
import app.printjet.ui.PageInView
import app.printjet.ui.Shortcut
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray

/** What waits for its colour to be touched on the page. */
class Picking(val onColor: (Int) -> Unit)

/** The tools of Edit PDF, in their order on the screen. */
enum class MarkTool(val label: String) {
    TEXT("Text"), IMAGE("Image"), SELECT("Select"), FORMS("Forms"), HIDE("Hide"), MARK_UP("Mark up"), BLUR("Blur"), SHAPES("Shapes"), PAGE_TEXT("Edit text")
}

/** What is open for the chosen object: the field for its text, or its options. */
enum class Panel { TYPE, OPTIONS, CROP, ALIGN }

/** Drawing with the finger until Done: the strokes and their pages. With a [target], a drawing on the page is rubbed out. */
data class Sketch(val brush: Brush, val covers: Boolean, val target: Long? = null, val strokes: List<Pair<Int, Stroke>> = emptyList(), val undone: List<Pair<Int, Stroke>> = emptyList())

/** Edit PDF: writing, drawing and covering up on the pages of a PDF. */
class MarkupModel(app: Application) : PdfModel(app, "markup") {

    val art = Art(app)
    val prefs = MarkupPrefs(app)
    private val library = Library.of(app)

    var marks by mutableStateOf(Marks())
        private set
    private var past by mutableStateOf(emptyList<Marks>())
    private var next by mutableStateOf(emptyList<Marks>())

    /** As it was before the change that is going on: a finger that moves, a text being typed. */
    private var before by mutableStateOf<Marks?>(null)

    /** What was last saved. */
    private var saved by mutableStateOf(Marks())
    val unsaved: Boolean get() = marks != saved || sketch?.strokes?.isNotEmpty() == true
    override val losesWork: Boolean get() = unsaved

    var page by mutableStateOf(0)
        private set
    private var sizes = emptyList<Size>()
    private var lastId = 0L

    var tool by mutableStateOf<MarkTool?>(null)
        private set

    /** What a tap puts on the page. */
    var placing by mutableStateOf<Look?>(null)
        private set
    var selected by mutableStateOf(emptySet<Long>())
        private set
    val one: Item? get() = marks[selected.singleOrNull()]

    /** What is chosen, if all of it is of one kind: its options are changed together. */
    val alike: List<Item> get() = marks.items.filter { it.id in selected }.let { all -> if (all.distinctBy { it.look.kind }.size == 1) all else emptyList() }
    var panel by mutableStateOf<Panel?>(null)
        private set
    var sketch by mutableStateOf<Sketch?>(null)
        private set

    /** Hide takes the page's own colour; so it is each time the tool is opened. */
    var autoColor by mutableStateOf(true)
        private set

    /** The text and pictures of the page itself, while "Edit text" is used; null while they are looked for. */
    var pieces by mutableStateOf<List<Piece>?>(null)
        private set
    var piece by mutableStateOf<Piece?>(null)

    /** Select frames a part of the page, not objects. */
    var framing by mutableStateOf(false)
        private set

    /** That part. */
    var part by mutableStateOf<Rect?>(null)
        private set

    /** The next touch of the page is for its colour. */
    var picking by mutableStateOf<Picking?>(null)

    /** The page's own text or picture that was opened: left as it was, nothing has changed. Null once there is a step to undo. */
    private var opened: Item? = null

    /** A text that was just put down: until something is typed, its middle is where the finger was. */
    private var fresh = 0L
    private var starting: Shortcut? = null

    // Opening and leaving.

    override fun open(files: List<Uri>, shortcut: Shortcut?) {
        starting = shortcut
        super.open(files, shortcut)
    }

    override fun close() {
        starting = null
        super.close()
    }

    override fun forgot() {
        marks = Marks(); saved = marks; had = emptySet()
        past = emptyList(); next = emptyList(); before = null
        page = 0; sizes = emptyList()
        rest()
        without = null
        keptAt = null
        // Pictures of the next document can have the same names.
        art.clear()
    }

    /** No tool, nothing chosen. */
    private fun rest() {
        tool = null; placing = null; sketch = null
        selected = emptySet(); panel = null; opened = null
        pieces = null; piece = null
        framing = false; part = null; picking = null
        looking?.cancel()
    }

    /** A document from My files comes back with its objects, on the PDF without them. */
    override suspend fun loaded(file: PdfFile): PdfFile {
        val kept = withContext(Dispatchers.IO) {
            library.docAt(file.from)?.takeIf { it.changed == file.version }?.let(library::side)?.takeIf(::isKept)?.let { File(it, KEPT) }?.let { side ->
                runCatching { restored(side, file) }.onFailure { Log.w("PrintJet", "objects not read", it) }.getOrNull()
            }
        }
        val now = kept?.first ?: file
        if (file.traits.signed) say(PdfTraits.SIGNED)
        sizes = withContext(Dispatchers.IO) {
            runCatching { PdfPictures.use(now.file) { p -> (0 until p.count).map { n -> runCatching { p.size(n).let { Size(it.width, it.height) } }.getOrNull() } } }.getOrDefault(emptyList())
                // A page that can't be drawn still says how large it is.
                .mapIndexed { n, size -> size ?: runCatching { PdfStamp.sizeOf(now.file, n).let { (w, h) -> Size(w, h) } }.getOrDefault(A4) }
        }
        kept?.let { marks = Marks(it.second); saved = marks }
        had = marks.items.map { it.page }.toSet()
        page = PageInView.take(file.from).coerceIn(0, maxOf(0, now.pages - 1))
        when (starting) {
            Shortcut.ADD_TEXT -> choose(MarkTool.TEXT)
            Shortcut.ADD_IMAGE -> choose(MarkTool.IMAGE)
            Shortcut.MARK_UP -> choose(MarkTool.MARK_UP)
            Shortcut.HIDE -> choose(MarkTool.HIDE)
            Shortcut.BLUR -> choose(MarkTool.BLUR)
            Shortcut.SHAPES -> choose(MarkTool.SHAPES)
            Shortcut.FORMS -> choose(MarkTool.FORMS)
            else -> Unit
        }
        starting = null
        return now
    }

    private fun restored(side: File, file: PdfFile): Pair<PdfFile, List<Item>> {
        dir.listFiles { f -> f.name.startsWith("kept") }?.forEach { it.deleteRecursively() }
        val own = File(dir, "kept-${System.nanoTime()}")
        side.copyRecursively(own)
        val list = JSONArray(File(own, LIST).readText())
        val items = (0 until list.length()).map { itemOf(++lastId, list.getJSONObject(it), own) }
        lastId = maxOf(lastId, items.maxOfOrNull { it.set ?: 0 } ?: 0)
        val base = File(own, BASE)
        check(PdfPictures.use(base) { it.count } == file.pages)
        return file.copy(file = base) to items
    }

    // Steps.

    val canUndo: Boolean get() = sketch?.strokes?.isNotEmpty() ?: (past.isNotEmpty() || before != null && before != marks)
    val canRedo: Boolean get() = sketch?.undone?.isNotEmpty() ?: (next.isNotEmpty() && before == null)

    fun undo() {
        sketch?.let { s ->
            if (s.strokes.isNotEmpty()) { sketch = s.copy(strokes = s.strokes.dropLast(1), undone = s.undone + s.strokes.last()); page = s.strokes.last().first }
            return
        }
        val steps = past
        val open = before != null && before != marks
        val (chosen, was) = selected to panel
        finish()
        // An empty text that has just gone was all there was to undo.
        if (open && past === steps) return
        val last = past.lastOrNull() ?: return
        past = past.dropLast(1)
        next = next + marks
        show(last, chosen, was)
    }

    fun redo() {
        sketch?.let { s ->
            if (s.undone.isNotEmpty()) { sketch = s.copy(strokes = s.strokes + s.undone.last(), undone = s.undone.dropLast(1)); page = s.undone.last().first }
            return
        }
        val (chosen, was) = selected to panel
        finish()
        val last = next.lastOrNull() ?: return
        next = next.dropLast(1)
        past = past + marks
        show(last, chosen, was)
    }

    /** Goes to the page where something changes, so that it can be seen. If all that was [chosen] is still there, [open] stays open for it. */
    private fun show(new: Marks, chosen: Set<Long>, open: Panel?) {
        val old = marks
        marks = new
        selected = chosen.filter { new[it] != null }.toSet()
        val changed = (new.items - old.items.toSet() + (old.items - new.items.toSet())).map { it.page } + (new.gone.keys + old.gone.keys).filter { new.gone[it] != old.gone[it] }
        if (changed.isNotEmpty() && page !in changed) turnTo(changed.first())
        if (selected.isNotEmpty() && selected == chosen) panel = open
        if (tool == MarkTool.PAGE_TEXT) look()
    }

    /** Changes objects as part of a step that [done] ends. */
    fun edit(ids: Set<Long>, by: (Item) -> Item) {
        if (before == null) before = marks
        marks = marks.change(ids, by)
    }

    /** What has changed since the last step can now be undone. */
    fun done() {
        // A text without letters, or the page's own as it was: a step only with what is still to come.
        if (panel != null && one?.let { it == opened || (it.look as? Words)?.text?.isBlank() == true } == true) return
        val old = before ?: return
        before = null
        if (old != marks) { past = (past + old).takeLast(STEPS); next = emptyList(); opened = null }
    }

    private fun step(new: Marks) {
        done()
        before = marks
        marks = new
        done()
    }

    // Pages and tools.

    fun turnTo(to: Int) {
        if (to == page || to !in 0 until pageCount) return
        // The rubber is for a drawing on this page.
        if (sketch?.target != null) stop()
        finish()
        part = null
        selected = emptySet()
        page = to
        if (tool == MarkTool.PAGE_TEXT) look()
    }

    private val pageCount: Int get() = files.value.singleOrNull()?.pages ?: 0
    private fun size(page: Int): Size = sizes.getOrNull(page) ?: A4

    /** Points on this page for one on A4: a photo as a page can be ten times as large. */
    val unit: Float get() = size(page).minDimension / 595f

    /** The same for letters and borders: on paper, a point is a point. */
    val enlarged: Float get() = size(page).enlarged

    fun choose(to: MarkTool) {
        stop()
        tool = to
        when (to) {
            MarkTool.TEXT -> placing = prefs.text
            MarkTool.MARK_UP -> sketch = Sketch(prefs.pen, covers = false)
            MarkTool.HIDE -> { autoColor = true; sketch = Sketch(prefs.cover, covers = true) }
            MarkTool.PAGE_TEXT -> look()
            else -> Unit
        }
    }

    fun place(look: Look) {
        placing = look
    }

    /** The next tap signs with [signature]: a copy of it, which stays if the saved one is deleted. */
    fun sign(signature: Signature) = act("The signature can't be read.", "Reading the signature") {
        val own = withContext(Dispatchers.IO) { File(dir.also { it.mkdirs() }, "signature-${signature.file.name}").also { signature.file.copyTo(it, overwrite = true) } }
        tool = MarkTool.FORMS
        placing = Signed(signature.copy(file = own), signature.color)
    }

    /** Select chooses objects, or [of] the page a part. */
    fun framing(of: Boolean) {
        framing = of
        part = null
    }

    /** Puts the tool away; what was drawn stays. */
    fun stop() {
        finishSketch()
        finish()
        rest()
    }

    /** Something is open or chosen that Back closes before the screen is left. */
    val canGoBack: Boolean get() = picking != null || part != null || panel != null || piece != null || tool != null || sketch != null || selected.isNotEmpty()

    /** What Back does here: closes what is open, the innermost first. False if nothing is. */
    fun back(): Boolean = when {
        picking != null -> { picking = null; true }
        part != null -> { part = null; true }
        panel == Panel.CROP -> { panel = Panel.OPTIONS; true }
        panel != null -> { finish(); true }
        piece != null -> { piece = null; true }
        tool != null || sketch != null -> { stop(); true }
        selected.isNotEmpty() -> { selected = emptySet(); true }
        else -> false
    }

    // Objects.

    fun select(ids: Set<Long>) {
        finish()
        // With what was only opened, the paper under it has gone.
        selected = ids.filter { marks[it] != null }.toSet()
    }

    /** Chooses [item] and opens what it is most often chosen for. */
    fun open(item: Item) {
        select(setOf(item.id))
        val look = one?.look ?: return
        panel = when (look) {
            is Words -> if (look.day == null) Panel.TYPE else Panel.OPTIONS
            is Drawing, is Patch, Blur -> null
            else -> Panel.OPTIONS
        }
    }

    /** Chooses what the frame [area] touches; false if that is nothing. */
    fun selectIn(area: Rect): Boolean {
        val found = marks.on(page).filter { it.bounds.overlaps(area) }.map { it.id }.toSet()
        if (found.isNotEmpty()) { stop(); selected = found }
        return found.isNotEmpty()
    }

    fun openPanel(to: Panel) {
        panel = to
    }

    /** Puts [placing] on the page, its middle at [at]. */
    fun put(at: Offset) {
        val size = size(page)
        val look = placing?.enlarged(size.enlarged) ?: return
        val item = Item(++lastId, page, at.x, at.y, 0f, 0f, look).let { i ->
            when (look) {
                is Words -> Lettering.measure(getApplication(), look, null, size.width).let { i.copy(w = it.width, h = it.height) }
                is Mark -> maxOf(size.minDimension * 0.04f, 16f).let { i.copy(w = it, h = it) }
                is Signed -> (size.width * 0.35f).let { i.copy(w = it, h = it * look.signature.height / look.signature.width) }
                is Photo -> i.fitted(look.width.toFloat() / look.height, size)
                is Shape -> i.fitted(look.kind.ratio, size)
                else -> i
            }
        }.movedIn(size)
        if (look is Words && look.day == null) {
            // One step with what is typed; none at all if that is nothing.
            before = marks
            marks = marks.copy(items = marks.items + item)
            tool = null; placing = null
            selected = setOf(item.id)
            fresh = item.id
            panel = Panel.TYPE
            return
        }
        step(marks.copy(items = marks.items + item))
        // A form has many boxes to tick.
        if (look is Mark) return
        tool = null; placing = null
        selected = setOf(item.id)
    }

    /** As large as fits in a part of the page that is the same on every page. */
    private fun Item.fitted(ratio: Float, page: Size): Item {
        val k = page.minDimension / 360 * 1.3f
        val w = minOf(98f * k, 34f * k * ratio)
        return copy(w = w, h = w / ratio)
    }

    fun blur(area: Rect) {
        val r = area.intersect(Rect(Offset.Zero, size(page)))
        if (r.width < Item.LEAST || r.height < Item.LEAST) return
        val item = Item(++lastId, page, r.center.x, r.center.y, r.width, r.height, Blur)
        step(marks.copy(items = marks.items + item))
        tool = null
        selected = setOf(item.id)
    }

    /** Changes how what is chosen looks; text keeps the corner where it begins. */
    fun change(by: (Look) -> Look) {
        edit(alike.map { it.id }.toSet()) { i -> i.with(by(i.look)) }
        if ((one?.look as? Words)?.text?.isNotEmpty() == true) fresh = 0
    }

    private fun Item.with(look: Look) = if (look is Words) Lettering.fit(getApplication(), this, look, size(page), new = id == fresh) else copy(look = look)

    /** With the box that its letters need, around the same middle. */
    private fun Item.boxed(): Item = (look as? Words)?.let { l ->
        Lettering.measure(getApplication(), l, w.takeIf { l.fixed }, size(page).width).let { copy(w = it.width, h = it.height) }
    } ?: this

    /** Pulls [item] (as it was when the finger came down) at one of its handles. */
    fun pull(item: Item, hold: Hold, by: Offset) = edit(setOf(item.id)) {
        val pulled = item.pulled(hold, by, size(item.page))
        (item.look as? Words)?.let { Lettering.fit(getApplication(), pulled, it.copy(fixed = true), size(item.page)) } ?: pulled
    }

    /** Moves [items] (as they were) together; the middle of each stays on the page. */
    fun move(items: List<Item>, by: Offset) {
        val size = size(page)
        val x = by.x.coerceIn(-items.minOf { it.x }, (size.width - items.maxOf { it.x }).coerceAtLeast(-items.minOf { it.x }))
        val y = by.y.coerceIn(-items.minOf { it.y }, (size.height - items.maxOf { it.y }).coerceAtLeast(-items.minOf { it.y }))
        val were = items.associateBy { it.id }
        edit(were.keys) { were.getValue(it.id).moved(Offset(x, y), size) }
    }

    /** Makes [items] (as they were) [by] times as large together; [about] stays where it is. */
    fun size(items: List<Item>, by: Float, about: Offset) = put(items, items.sized(by, about, size(page)).map { it.boxed() })

    /** Turns [items] (as they were) together around the middle of their frame. */
    fun turn(items: List<Item>, by: Float) = put(items, items.turned(by, items.frame().center))

    private fun put(items: List<Item>, new: List<Item>) {
        val now = new.associateBy { it.id }
        edit(items.map { it.id }.toSet()) { now.getValue(it.id).moved(Offset.Zero, size(page)) }
    }

    fun turn(item: Item, to: Float) = edit(setOf(item.id)) { item.turnedTo(to) }

    fun delete() {
        val ids = selected
        selected = emptySet(); panel = null; opened = null
        step(marks.without(ids))
    }

    fun duplicate() {
        finish()
        val copies = marks.items.filter { it.id in selected }.map { it.copy(id = ++lastId, set = null).moved(Offset(it.h, it.h) * 0.15f, size(it.page)) }
        step(marks.copy(items = marks.items + copies))
        selected = copies.map { it.id }.toSet()
    }

    /** A copy on every other page, at the same place for its size and as large for it; earlier copies go. */
    fun onAllPages() {
        val item = one ?: return
        val from = size(item.page)
        val set = item.set ?: ++lastId
        val copies = (0 until pageCount).filter { it != item.page }.map { n ->
            val to = size(n)
            val copy = item.copy(id = ++lastId, page = n, set = set, x = item.x * to.width / from.width, y = item.y * to.height / from.height)
            when (val look = item.look) {
                is Signed -> minOf(to.width / from.width, to.height / from.height).let { copy.copy(w = item.w * it, h = item.h * it) }
                is Words -> {
                    val k = to.enlarged / from.enlarged
                    val large = copy.copy(w = item.w * k, look = look.scaled(k)).boxed()
                    // A line that was as wide as a page must not run off a smaller one.
                    val all = if (look.fixed) large.w else Lettering.wide(getApplication(), large.look as Words) + 1 + 2 * Lettering.PAD
                    if (all <= to.width) large else (to.width / all).let { large.copy(w = large.w * it, look = (large.look as Words).scaled(it * 0.98f)).boxed() }
                }
                else -> copy
            }.movedIn(to)
        }
        step(marks.copy(items = marks.items.filterNot { it.set == set && it.id != item.id && it.page != item.page }.map { if (it.id == item.id) it.copy(set = set) else it } + copies))
    }

    fun shift(up: Boolean) {
        one?.let { step(marks.shift(it, up)) }
    }

    fun align(side: Side) {
        val new = marks.items.filter { it.id in selected }.ifEmpty { return }.aligned(side).associateBy { it.id }
        step(marks.change(selected) { new.getValue(it.id).moved(Offset.Zero, size(it.page)) })
    }

    /** Closes the panel. Text that is left empty goes; the page's own text or picture that wasn't changed is the page's again. */
    fun finish() {
        picking = null
        val item = alike.firstOrNull()
        if (panel != null && item != null) {
            when {
                opened != null && item == opened -> { before?.let { marks = it }; selected = emptySet() }
                (item.look as? Words)?.text?.isBlank() == true -> { marks = marks.without(setOf(item.id)); selected = emptySet() }
                else -> prefs.remember(item.look.enlarged(1 / size(item.page).enlarged))
            }
        }
        opened = null
        panel = null
        done()
    }

    // Drawing.

    fun brush(by: (Brush) -> Brush) {
        val s = sketch ?: return
        val new = by(s.brush)
        sketch = s.copy(brush = new)
        if (s.target != null) prefs.keepRubber(new.size) else if (s.covers) prefs.cover = new else prefs.pen = new
    }

    /** A colour chosen by hand ends the automatic one; ending that chooses white. */
    fun autoColor(on: Boolean) {
        autoColor = on
        if (!on) brush { it.copy(color = MarkupPrefs.WHITE) }
    }

    fun color(c: Int) {
        if (sketch?.covers == true) autoColor = false
        brush { it.copy(color = c) }
    }

    /** The stroke that starts at [at]; [paper] is the page's picture. */
    fun stroke(at: Offset, paper: Bitmap?): Stroke? {
        val s = sketch ?: return null
        val size = size(page)
        val color = if (s.target == null && s.covers && autoColor && paper != null) paper.colorAround((at.x / size.width * paper.width).toInt(), (at.y / size.height * paper.height).toInt()) else s.brush.color
        return Stroke(listOf(at), s.brush.size * unit, color.faded(if (s.covers) 1f else s.brush.opacity), erase = s.target != null)
    }

    fun add(stroke: Stroke) {
        val s = sketch ?: return
        sketch = s.copy(strokes = s.strokes + (page to stroke.copy(points = stroke.points.thinned(0.5f * unit))), undone = emptyList())
    }

    /** Rubs out parts of the chosen drawing. */
    fun erase() {
        val item = one ?: return
        val look = item.look as? Drawing ?: return
        finish()
        selected = emptySet()
        sketch = Sketch((if (look.covers) prefs.cover else prefs.pen).let { it.copy(size = prefs.rubber(it.size)) }, look.covers, item.id)
    }

    /** [item] with what is being rubbed out of it. */
    fun rubbed(item: Item, more: Stroke? = null): Item {
        val s = sketch?.takeIf { it.target == item.id } ?: return item
        val look = item.look as Drawing
        return item.copy(look = look.copy(strokes = look.strokes + (s.strokes.filter { it.first == item.page }.map { it.second } + listOfNotNull(more)).map { it.within(item) }))
    }

    /** What was drawn becomes one object for each page. */
    private fun finishSketch() {
        val s = sketch ?: return
        if (s.strokes.isNotEmpty()) {
            val item = marks[s.target]
            if (item != null) {
                val new = rubbed(item)
                val look = new.look as Drawing
                val left = Art.raster(look, minOf(1f, 1000 / maxOf(look.width, look.height)))
                step(if (left == null) marks.without(setOf(item.id)) else marks.change(setOf(item.id)) { new })
                left?.recycle()
            } else {
                step(marks.copy(items = marks.items + s.strokes.groupBy({ it.first }, { it.second }).map { (p, strokes) -> drawing(++lastId, p, strokes, s.covers) }))
                prefs.drawn = true
            }
        }
        sketch = null
    }

    // Pictures.

    /** A picture from the camera or the gallery ([file] is deleted): to be placed, or in the place of the chosen one. */
    fun picture(file: File, replace: Boolean) = act("This picture can't be read.", "Reading the picture") {
        val look = withContext(Dispatchers.IO) {
            try {
                photo(ScanImaging.decodeUpright(file, 3000, clear = true) ?: error("unreadable"))
            } finally {
                file.delete()
            }
        }
        val old = one?.look as? Photo
        if (replace && old != null) {
            // Into the old one's frame, so that it doesn't cover what stands around it.
            edit(selected) { i -> minOf(i.w / look.width, i.h / look.height).let { k -> i.copy(w = look.width * k, h = look.height * k, look = look.copy(opacity = old.opacity, clear = old.clear)) } }
            done()
        } else if (!replace) {
            tool = MarkTool.IMAGE
            placing = look
        }
    }

    private fun photo(b: Bitmap): Photo {
        dir.mkdirs()
        val clear = b.hasAlpha()
        val to = File.createTempFile("picture", if (clear) ".png" else ".jpg", dir)
        FileOutputStream(to).use { check(b.compress(if (clear) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 93, it)) }
        return Photo(to, b.width, b.height).also { b.recycle() }
    }

    /** Cuts the chosen picture to a frame, whose corners are parts of its width and height. */
    fun crop(corners: List<Offset>) {
        val look = one?.look as? Photo ?: return
        val cut = Corners.of(corners.map { Offset(it.x * look.width, it.y * look.height) })
        edit(selected) { i ->
            // What stays keeps its size on the page.
            val whole = look.crop?.let { c -> Corners.of(c.map { Offset(it.x * look.width, it.y * look.height) }).width } ?: look.width.toFloat()
            val w = (i.w * cut.width / whole).coerceAtLeast(Item.LEAST)
            i.copy(w = w, h = w * cut.height / cut.width, look = look.copy(crop = corners))
        }
    }

    // The page's own text and pictures.

    private var looking: Job? = null

    private fun look() {
        val file = files.value.singleOrNull() ?: return
        val n = page
        pieces = null; piece = null
        looking?.cancel()
        looking = viewModelScope.launch {
            val found = try {
                withContext(Dispatchers.IO) { find(file, n) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w("PrintJet", "page not read", e)
                say(DocText.NOT_READ)
                emptyList()
            }
            pieces = found
        }
    }

    private suspend fun find(file: PdfFile, n: Int): List<Piece> {
        val gone = marks.gone[n].orEmpty()
        val (own, all) = PDDocument.load(file.file, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            PageContent.find(doc, n).let { own -> own to letters(own).let { it >= LittleText.FEW && !LittleText.mayBeMore(it, doc.getPage(n)) } }
        }
        val here = own.filter { p -> p.places.none { it in gone } }
        if (all) return here
        return here + try { inPicture(file, n, own) } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // What needs no reading can be changed all the same.
            if (here.isEmpty()) throw e
            Log.w("PrintJet", "page not read", e)
            say(DocText.NOT_READ)
            emptyList()
        }
    }

    /** The text that is only a picture on the page; [own] is what the PDF has itself. */
    private suspend fun inPicture(file: PdfFile, n: Int, own: List<Piece>): List<Piece> {
        // Larger than on the screen: small print is read better.
        fun draw(edge: Int) = PdfPictures.use(file.file) { it.fit(n, edge) }
        val picture = try { draw(DocText.EDGE) } catch (e: OutOfMemoryError) { draw(DocText.EDGE / 2) }
        val known = own.filter { it.text != null }.map { it.box.bounds } + marks.on(n).filter { it.look is Patch }.map { it.bounds }
        val read = PageContent.read(picture, n, size(n).width, DocText.reader, OcrScript.chosen(getApplication()))
        if (letters(own) >= LittleText.FEW && !LittleText.isMore(letters(read), letters(own))) return emptyList()
        return read.filter { p -> known.none { it.contains(p.box.middle) } }
    }

    private fun letters(pieces: List<Piece>) = pieces.sumOf { LittleText.letters(it.text.orEmpty()) }

    /** Makes an object of the page's own text or picture, and opens it. */
    fun editPiece() {
        val p = piece ?: return
        val file = files.value.singleOrNull() ?: return
        val text = p.text
        if (text == null) return act("This picture can't be changed.", "Reading the picture") {
            val look = withContext(Dispatchers.IO) {
                photo(checkNotNull(PDDocument.load(file.file, MemoryUsageSetting.setupTempFileOnly()).use { PageContent.picture(it, p) }))
            }
            val item = p.box.copy(id = ++lastId, look = look.copy(flipX = p.flipX))
            tool = null; piece = null; pieces = null
            done()
            before = marks
            marks = marks.takeOut(p.page, p.places).copy(items = marks.items + item)
            opened = item
            selected = setOf(item.id)
            panel = Panel.OPTIONS
        }
        // A second tap must not make a second one.
        piece = null
        viewModelScope.launch {
            val patch = if (p.places.isEmpty()) patch(p) else null
            val words = words(p)
            before = marks
            marks = marks.takeOut(p.page, p.places).let { it.copy(items = it.items + listOfNotNull(patch) + words) }
            tool = null; pieces = null
            opened = words
            selected = setOf(words.id)
            panel = Panel.TYPE
        }
    }

    fun deletePiece() {
        val p = piece ?: return
        piece = null
        viewModelScope.launch {
            step(if (p.places.isEmpty()) marks.copy(items = marks.items + patch(p)) else marks.takeOut(p.page, p.places))
            pieces = pieces?.minus(p)
        }
    }

    /** Paper over text that is part of a picture. */
    private suspend fun patch(p: Piece): Item {
        val size = size(p.page)
        val color = shown(p.page)?.bitmap?.let { b ->
            val k = b.width / size.width
            val r = p.box.bounds
            val x = (r.left * k).toInt().coerceIn(0, b.width - 1)
            val y = (r.top * k).toInt().coerceIn(0, b.height - 1)
            b.colorOf(x, y, (r.width * k).toInt().coerceIn(1, b.width - x), (r.height * k).toInt().coerceIn(1, b.height - y))
        } ?: MarkupPrefs.WHITE
        // A little more: letters are blurred at their edges.
        return p.box.copy(id = ++lastId, w = p.w + p.size * 0.2f, h = p.h + p.size * 0.1f, look = Patch(color))
    }

    /** [p] as an object, its letters where they were. */
    private fun words(p: Piece): Item {
        val app = getApplication<Application>()
        var look = Words(p.text.orEmpty(), p.font, p.bold, p.italic, p.size, p.color)
        // How large the letters in a picture are is only a guess; how long the line is isn't.
        if (p.places.isEmpty()) look = look.copy(size = (p.size * p.w / Lettering.wide(app, look).coerceAtLeast(1f)).coerceIn(p.size * 0.6f, p.size * 1.5f))
        val size = Lettering.measure(app, look, null, Float.MAX_VALUE)
        val top = -p.h / 2 + p.base - Lettering.PAD - Lettering.layout(app, look, size.width, size.width).getLineBaseline(0)
        val at = p.box.outside(Offset(-p.w / 2 - Lettering.PAD + size.width / 2, top + size.height / 2))
        return p.box.copy(id = ++lastId, x = at.x, y = at.y, w = size.width, h = size.height, look = look)
    }

    /** The last page that was drawn without some of its own content. */
    private var without: Triple<Int, Set<List<Int>>, File>? = null

    /** A page as it is now, without the objects on it. */
    suspend fun shown(n: Int): PagePicture? {
        val file = files.value.singleOrNull() ?: return null
        val gone = marks.gone[n].orEmpty()
        if (gone.isEmpty()) return page(file, n)
        val last = without
        val cut = without?.takeIf { it.first == n && it.second == gone }?.third ?: withContext(Dispatchers.IO) {
            runCatching {
                File.createTempFile("cut", ".pdf", dir).also { to ->
                    PDDocument.load(file.file, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                        PageContent.remove(doc, n, gone)
                        PDDocument().use { one ->
                            // Which layers show; without it hidden ones would appear.
                            doc.documentCatalog.cosObject.getDictionaryObject(COSName.OCPROPERTIES)?.let { one.documentCatalog.cosObject.setItem(COSName.OCPROPERTIES, it) }
                            one.importPage(doc.getPage(n)).resources = doc.getPage(n).resources
                            one.save(to)
                        }
                    }
                }
            }.onFailure { Log.w("PrintJet", "page not cut", it) }.getOrNull()
        }?.also { without = Triple(n, gone, it) } ?: return page(file, n)
        return page(PdfFile("", cut, 1), 0).also { if (last != null && last.third != cut) last.third.delete() }
    }

    private fun act(problem: String, what: String, work: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                working(what) { withContext(Dispatchers.Main.immediate) { work() } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w("PrintJet", problem, e)
                say(problem)
            }
        }
    }

    // Saving.

    private var keptAt: File? = null

    /** What is kept beside the document in My files, to change the objects again: never what Hide or Blur covered. */
    fun side(): File? = keptAt

    /** Which of the document's pages each of the new ones is: the data of a receipt on a page where something was covered would still say it. Null: they are all the same. */
    fun kept(): List<Int?>? = files.value.singleOrNull()?.let { file -> written.covered.takeIf { it.isNotEmpty() }?.let { gone -> List(file.pages) { n -> n.takeIf { it !in gone } } } }

    /** The pages with something on them when the document was opened, or replaced since. */
    private var had: Set<Int> = emptySet()

    override fun replaced(doc: Doc) {
        // What was read since may be of what is on them now.
        had = anew()
        super.replaced(doc)
    }

    /** The pages of what was written last that say something else than the document's: there is something on them, or there was. */
    fun anew(): Set<Int> = had + written.items.map { it.page } + written.gone.filterValues { it.isNotEmpty() }.keys

    /** What goes when the document is replaced, besides what can be seen; null if nothing does. */
    fun lost(scanned: Boolean): String? = files.value.singleOrNull()?.let { file ->
        val drawn = sketch?.strokes?.isNotEmpty() == true
        PdfTraits.lost(
            // As long as nothing is changed, the file stays as it was signed.
            signed = file.traits.signed && (!marks.isEmpty || drawn || file.hadPassword),
            files = file.traits.files && (marks.covered.isNotEmpty() || drawn && sketch?.covers == true), scanned = scanned
        )
    }

    fun name(file: PdfFile) = "${file.name} (edited).pdf"

    /** What was written last; more can have been drawn since. */
    private var written = Marks()

    fun wasSaved() {
        saved = written
    }

    /** [doc] as it is known in My files after saving. */
    fun marked(doc: Doc): Doc = if (marks.items.any { it.look is Signed }) doc.copy(signed = true) else doc

    suspend fun make(): List<File> {
        stop()
        // Android can have closed PrintJet while the place to save it was chosen.
        val file = files.value.singleOrNull() ?: error("The PDF isn't open any more. Open it again.")
        val all = marks
        written = all
        return working("Saving") {
            PdfTools.init(getApplication())
            val temp = File(dir, "work").also { it.deleteRecursively(); it.mkdirs() }
            val out = File(ScanImaging.sharedDir(getApplication()), name(file))
            val written = MarkupWriter(getApplication(), art).write(file.file, all, out, temp)
            keptAt = if (written.items.isEmpty()) null else keep(written)
            temp.deleteRecursively()
            listOf(out)
        }
    }

    // A part of the page.

    /** Frames [area] of the page, as far as it is on it; false if that is nothing. */
    fun frame(area: Rect): Boolean {
        val r = area.intersect(Rect(Offset.Zero, size(page)))
        // A little less: a frame that was pulled as small as it gets is still one.
        part = r.takeIf { minOf(it.width, it.height) > Item.LEAST - 0.1f }
        return part != null
    }

    private suspend fun <T> withPart(use: suspend (Bitmap, PdfFile, Rect) -> T): T {
        val file = files.value.single()
        val area = checkNotNull(part)
        val (all, n) = marks to page
        return withContext(Dispatchers.IO) {
            PdfTools.init(getApplication())
            val temp = File(dir, "part").also { it.deleteRecursively(); it.mkdirs() }
            try {
                val picture = MarkupWriter(getApplication(), art).part(file.file, all, n, area, temp)
                try { use(picture, file, area) } finally { picture.recycle() }
            } finally {
                temp.deleteRecursively()
            }
        }
    }

    /** Puts what is in the frame on the page as a picture, a little beside it so that it can be seen. */
    fun placePart() = act("This part can't be taken as a picture.", "Taking the picture") {
        val (look, area) = withPart { b, _, area -> photo(b.copy(Bitmap.Config.ARGB_8888, false).also { it.setHasAlpha(false) }) to area }
        val n = page
        stop()
        val item = Item(++lastId, n, area.center.x, area.center.y, area.width, area.height, look).moved(Offset(12f, 12f) * unit, size(n))
        step(marks.copy(items = marks.items + item))
        selected = setOf(item.id)
    }

    /** Keeps what is in the frame as a PDF in [into] (ToolHost.into) or beside the document, as private as that; [then] gets its name. */
    fun keepPart(into: String? = null, then: (String) -> Unit) = act("The PDF couldn't be saved.", "Saving") {
        val doc = withPart { b, file, area ->
            val out = File.createTempFile("part", ".pdf", dir)
            try {
                MarkupWriter(getApplication(), art).sheet(b, area.size, out)
                val from = library.sourcesOf(listOfNotNull(file.from))
                val folder = into?.takeIf(library.tree::hasFolder) ?: from.firstOrNull { !library.tree.isBinned(it) }?.folder
                library.addAll(listOf(NewDoc(out, "${file.name} (part)", take = true)), folder, from).single()
            } finally {
                out.delete()
            }
        }
        then(doc.name)
    }

    /** What is in the frame as a picture for other apps; [then] gets the file. */
    fun sharePart(then: (File) -> Unit) = act("This part can't be taken as a picture.", "Taking the picture") {
        then(withPart { b, file, _ ->
            File(ScanImaging.sharedDir(getApplication()), "${file.name} (part).jpg").also { to ->
                FileOutputStream(to).use { check(b.compress(Bitmap.CompressFormat.JPEG, 92, it)) }
                library.madeFrom(to, library.sourcesOf(listOfNotNull(file.from)), secret = file.hadPassword)
            }
        })
    }

    private fun keep(w: MarkupWriter.Written): File {
        val side = File(dir, "side").also { it.deleteRecursively() }
        val to = File(side, KEPT).also { it.mkdirs() }
        w.base.copyTo(File(to, BASE))
        val names = HashMap<File, String>()
        val list = JSONArray()
        for (i in w.items) list.put(i.json { f -> names.getOrPut(f) { "${names.size}.${f.extension}".also { f.copyTo(File(to, it)) } } })
        File(to, LIST).writeText(list.toString())
        return side
    }

    companion object {
        /** In a document's side folder: the objects, and the PDF without them ([BASE]). */
        internal const val KEPT = "markup"
        internal const val BASE = "base.pdf"
        private const val LIST = "markup.json"

        /** Whether what was added to a document can still be changed: [side] is its side folder. */
        internal fun isKept(side: File) = File(File(side, KEPT), LIST).isFile
        private const val STEPS = 100
        private val A4 = Size(595f, 842f)
    }
}

/** This colour, [opacity] as strong. */
internal fun Int.faded(opacity: Float): Int = (this and 0xFFFFFF) or (((this ushr 24) * opacity).toInt() shl 24)
