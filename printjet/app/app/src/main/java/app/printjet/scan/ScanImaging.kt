package app.printjet.scan

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.PorterDuff
import android.media.ExifInterface
import android.util.LruCache
import app.printjet.Paper
import app.printjet.pdftools.PdfPictures
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pictures for scanned pages: importing them, thumbnails, and the PDF and JPEG files that are
 * saved, shared and printed. Blocking: call off the main thread.
 *
 * Memory with big scans: a 600 dpi A4 colour page is ~35 MP (~140 MB decoded), so pages are
 * never held decoded. Thumbnails are decoded with a sample size; pages to which nothing is done go
 * into the PDF as their JPEG bytes; others are made one by one, at no more than [PAGE_EDGE] pixels.
 */
object ScanImaging {

    /** Long edge of a page picture for text recognition: about 280 dpi on A4. */
    const val READ_EDGE = 3200

    /** Most pixels along a page in the PDF: Legal at 300 dpi. A 12-megapixel photo stays as it is. */
    private const val PAGE_EDGE = 4200

    /** Most pixels along a photo from which a page is cut; more would take too much memory. */
    private const val PHOTO_EDGE = 6000

    /** Long edge for a page that is re-encoded (not a usable JPEG, or a scanner PDF page). */
    private const val IMPORT_EDGE = 3508

    /** The same for a long strip: its short edge, and how many pixels it may have in all (96 MB while it is open). */
    private const val IMPORT_WIDTH = 2480
    private const val IMPORT_PIXELS = 24_000_000f

    private class Bitmaps : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    private val thumbs = Bitmaps()

    /** Pages cut out but not filtered yet, so that a slider's moves show at once. */
    private val cuts = Bitmaps()

    /** Whether a page has colours, which AUTO asks for. */
    private val coloured = LruCache<String, Boolean>(200)

    /** Clockwise degrees from a JPEG's EXIF orientation (mirrored ones count as their turn). */
    fun exifRotation(file: File): Int = runCatching {
        when (ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSPOSE -> 90
            ExifInterface.ORIENTATION_ROTATE_180, ExifInterface.ORIENTATION_FLIP_VERTICAL -> 180
            ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSVERSE -> 270
            else -> 0
        }
    }.getOrDefault(0)

    /**
     * Adds the picture [file] (in the store's folder) as a page. Its EXIF turn moves into the
     * page's rotation, so the file itself is always "as stored". A picture that can't go into a
     * PDF as it is (PNG, CMYK JPEG…) is re-encoded as JPEG first. [place] and [set]: see PageStore.add.
     */
    fun addPicture(store: PageStore, file: File, dpi: Int, place: Int = Int.MAX_VALUE, set: (ScanPage) -> ScanPage = { it }): ScanPage {
        if (JpegInfo.read(file) != null) {
            val turn = exifRotation(file)
            if (turn != 0) runCatching {
                ExifInterface(file.path).apply {
                    setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
                    saveAttributes()
                }
            }
            return store.add(file, turn, dpi, place, set)
        }
        val turn = exifRotation(file)
        val bmp = decodeSampled(file, importEdge(file)) ?: run {
            file.delete()
            error("This picture can't be read.")
        }
        val out = store.newFile()
        try {
            FileOutputStream(out).use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        } finally {
            bmp.recycle()
        }
        file.delete()
        return store.add(out, turn, dpi, place, set)
    }

    /**
     * The longest edge a picture may keep when it is re-encoded. A long screenshot is measured by
     * its width, or its text couldn't be read any more, as far as memory allows.
     */
    private fun importEdge(file: File): Int {
        val (w, h) = sizeOf(file) ?: return IMPORT_EDGE
        val shape = maxOf(w, h).toFloat() / minOf(w, h)
        return if (shape <= 2.5f) IMPORT_EDGE else minOf(IMPORT_WIDTH * shape, sqrt(IMPORT_PIXELS * shape)).toInt()
    }

    /** Splits a PDF the scanner sent into one JPEG page each, at [dpi] (capped at 300). */
    fun addPdf(store: PageStore, pdf: File, dpi: Int): List<ScanPage> {
        val added = ArrayList<ScanPage>()
        val res = dpi.coerceIn(72, 300)
        PdfPictures.use(pdf) { pages ->
            for (i in 0 until pages.count) {
                // A page much bigger than A4 gets fewer dots for each inch, and says so.
                val size = pages.size(i)
                val dots = minOf(res.toFloat(), IMPORT_EDGE * 72f / size.width, IMPORT_EDGE * 2 * 72f / size.height)
                val bmp = pages.draw(i, dots / 72f)
                val out = store.newFile()
                FileOutputStream(out).use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                bmp.recycle()
                added += store.add(out, 0, dots.roundToInt().coerceAtLeast(1))
            }
        }
        pdf.delete()
        return added
    }

    /**
     * Decodes with a power-of-two sample so the long edge is at least near [maxEdge]; null if
     * unreadable. What is see-through in it becomes white, as on paper, but for [clear]: then it
     * stays, for a picture that goes on top of something.
     */
    fun decodeSampled(file: File, maxEdge: Int, clear: Boolean = false): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxEdge) sample *= 2
        val bmp = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample; inMutable = !clear }) ?: return null
        if (!clear && bmp.hasAlpha()) {
            Canvas(bmp).drawColor(Color.WHITE, PorterDuff.Mode.DST_OVER)
            bmp.setHasAlpha(false)
        }
        val long = maxOf(bmp.width, bmp.height)
        if (long <= maxEdge) return bmp
        val s = maxEdge.toFloat() / long
        val scaled = Bitmap.createScaledBitmap(bmp, (bmp.width * s).toInt().coerceAtLeast(1), (bmp.height * s).toInt().coerceAtLeast(1), true)
        if (scaled !== bmp) bmp.recycle()
        return scaled
    }

    /** As [decodeSampled], turned upright by the picture's own EXIF note. */
    fun decodeUpright(file: File, maxEdge: Int, clear: Boolean = false): Bitmap? = decodeSampled(file, maxEdge, clear)?.let { rotated(it, exifRotation(file)) }

    private fun rotated(bmp: Bitmap, degrees: Int): Bitmap {
        if (degrees % 360 == 0) return bmp
        val out = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(degrees.toFloat()) }, true)
        if (out !== bmp) bmp.recycle()
        return out
    }

    /** Grey bytes of [bmp], a row at a time (no second full-size pixel array). */
    fun lumaOf(bmp: Bitmap): ByteArray {
        val w = bmp.width
        val h = bmp.height
        val out = ByteArray(w * h)
        val row = IntArray(w)
        for (y in 0 until h) {
            bmp.getPixels(row, 0, w, 0, y, w, 1)
            val base = y * w
            for (x in 0 until w) out[base + x] = DocFilter.luma(row[x]).toByte()
        }
        return out
    }

    /** A picture's width and height as stored, or null if it can't be read. */
    fun sizeOf(file: File): Pair<Int, Int>? {
        JpegInfo.read(file)?.let { return it.width to it.height }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        return if (bounds.outWidth > 0 && bounds.outHeight > 0) bounds.outWidth to bounds.outHeight else null
    }

    /**
     * The page's width and height in pixels of its picture, before it is turned: what the crop
     * leaves (or that made flat), and with a paper size the longer side as it is and the shorter one as that needs.
     */
    private fun shape(page: ScanPage, file: Pair<Int, Int>): Pair<Float, Float> {
        val w = page.unrolled?.width?.toFloat() ?: page.corners?.width ?: file.first.toFloat()
        val h = page.unrolled?.height?.toFloat() ?: page.corners?.height ?: file.second.toFloat()
        val size = page.size?.takeIf { it != PageSize.ORIGINAL } ?: return w to h
        val short = maxOf(w, h) * size.widthPt / size.heightPt
        return if (w > h) w to short else short to h
    }

    /**
     * The edge at which to decode a picture [long] pixels long when [wanted] are wanted: a half (or
     * a quarter…) that is nearly as long will do, and more than [PHOTO_EDGE] is always halved. A
     * photo of 48 megapixels would take 200 MB otherwise.
     */
    internal fun decodeEdge(long: Int, wanted: Int): Int {
        var part = long
        while (part > PHOTO_EDGE || part / 2 >= wanted * 0.9f) part /= 2
        return minOf(part, wanted)
    }

    /** The page cut out of its picture, in its shape, with the long edge at most [maxEdge], or just that with [enlarge]. */
    private fun cut(page: ScanPage, maxEdge: Int, enlarge: Boolean = false): Bitmap? {
        val file = sizeOf(page.file) ?: return null
        val (w, h) = shape(page, file)
        val s = (maxEdge / maxOf(w, h)).let { if (enlarge) it else minOf(1f, it) }
        val tw = (w * s).roundToInt().coerceAtLeast(1)
        val th = (h * s).roundToInt().coerceAtLeast(1)
        val long = maxOf(file.first, file.second)
        val photo = decodeSampled(page.file, decodeEdge(long, (long * minOf(1f, s)).roundToInt().coerceIn(1, PHOTO_EDGE))) ?: return null
        val whole = page.corners
        val flat = page.unrolled
        val out = if (flat != null) photo.flattened(flat, tw, th) else if (whole != null) photo.straightened(whole.scaled(photo.width.toFloat() / file.first), tw, th) else Bitmap.createScaledBitmap(photo, tw, th, true)
        if (out !== photo) photo.recycle()
        return out
    }

    private class BitmapPixels(private val b: Bitmap) : Pixels {
        override val width = b.width
        override val height = b.height
        override fun read(y: Int, rows: Int, into: IntArray) = b.getPixels(into, 0, width, 0, y, width, rows)
        override fun write(y: Int, rows: Int, from: IntArray) = b.setPixels(from, 0, width, 0, y, width, rows)
    }

    private fun key(page: ScanPage) = "${page.file.path}|${page.file.lastModified()}|${page.corners}|${page.unrolled?.hashCode()}"

    /** The page's filter, with AUTO decided: once for each page, so that previews and the PDF agree. */
    private fun decided(page: ScanPage): Look {
        if (page.look.mode != DocFilter.Mode.AUTO) return page.look
        return page.look.copy(mode = if (isColourful(page)) DocFilter.Mode.ORIGINAL else DocFilter.Mode.BLACK_WHITE)
    }

    /** What AUTO goes by. */
    fun isColourful(page: ScanPage): Boolean = coloured.get(key(page)) ?: run {
        val b = cut(page, 600) ?: return true
        DocFilter.isColourful(Small.of(BitmapPixels(b))).also { b.recycle(); coloured.put(key(page), it) }
    }

    /** [cut] with its clean-up and filter; [cut] itself stays, and comes back if there is nothing to do. */
    private fun finished(page: ScanPage, cut: Bitmap): Bitmap {
        val look = decided(page)
        // Curves are gone from the cut already.
        if (look.isPlain && (page.fixes - Fix.CURVES).isEmpty()) return cut
        val out = Bitmap.createBitmap(cut.width, cut.height, Bitmap.Config.ARGB_8888)
        DocFilter.apply(BitmapPixels(cut), BitmapPixels(out), look, page.fixes)
        return out
    }

    /** [picture] in that filter, as a new one: for what isn't the page of a scan. */
    fun filtered(picture: Bitmap, look: Look): Bitmap {
        val out = Bitmap.createBitmap(picture.width, picture.height, Bitmap.Config.ARGB_8888)
        DocFilter.apply(BitmapPixels(picture), BitmapPixels(out), look)
        return out
    }

    /**
     * How the page is bent, in its crop; null if it is flat or can't be told: see [Flatten.find],
     * which also calls [check]. Looks at a small copy, however large the picture is.
     */
    fun bentShape(page: ScanPage, check: () -> Unit = {}): Flat? {
        val file = sizeOf(page.file) ?: return null
        val long = maxOf(file.first, file.second)
        val area = page.corners?.let { maxOf(it.width, it.height) } ?: long.toFloat()
        if (area < 1) return null
        val photo = decodeSampled(page.file, (long * minOf(1f, Flatten.EDGE / area)).roundToInt().coerceIn(1, PHOTO_EDGE)) ?: return null
        try {
            check()
            val scale = file.first.toFloat() / photo.width
            return Flatten.find(photo, page.corners?.scaled(1 / scale), scale, lens(page.file, file), check)
        } finally {
            photo.recycle()
        }
    }

    /** The camera's focal length as a part of the picture's longer edge, if the picture says it (as on film, whose diagonal is 43.3 mm). */
    private fun lens(file: File, size: Pair<Int, Int>): Float {
        val mm = runCatching { ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0) }.getOrDefault(0)
        if (mm !in 10..200) return Flatten.LENS
        val (w, h) = size
        return mm / 43.3f * hypot(w.toFloat(), h.toFloat()) / maxOf(w, h)
    }

    /** Which fixes but [Fix.CURVES] (for that, see [bentShape]) would do something for the page. */
    fun needed(page: ScanPage, edge: Int = READ_EDGE): Set<Fix> {
        val b = cut(page, edge) ?: return emptySet()
        return try { CleanUp.needed(BitmapPixels(b)) } finally { b.recycle() }
    }

    /**
     * The page upright, as it was set, with the long edge at most [maxEdge]. With [mode] it has
     * that filter instead of its own; ORIGINAL then is the bare picture, cut out, flat and turned.
     */
    fun render(page: ScanPage, maxEdge: Int, mode: DocFilter.Mode? = null): Bitmap? {
        val p = page.with(mode)
        val cut = cut(p, maxEdge) ?: return null
        val out = finished(p, cut)
        if (out !== cut) cut.recycle()
        return rotated(out, p.rotation)
    }

    private fun ScanPage.with(mode: DocFilter.Mode?) = when (mode) {
        null -> this
        DocFilter.Mode.ORIGINAL -> copy(look = Look.PLAIN, fixes = fixes intersect setOf(Fix.CURVES))
        else -> copy(look = Look(mode), fixes = fixes intersect setOf(Fix.CURVES))
    }

    /** [render] for the screen, kept for the next time it is shown. */
    fun thumbnail(page: ScanPage, maxEdge: Int, mode: DocFilter.Mode? = null): Bitmap? {
        val p = page.with(mode)
        val base = "${key(p)}|${p.size}|$maxEdge"
        val key = "$base|${p.rotation}|${p.look}|${p.fixes}"
        thumbs.get(key)?.let { return it }
        val cut = cuts.get(base) ?: (cut(p, maxEdge) ?: return null).also { cuts.put(base, it) }
        val out = finished(p, cut)
        // The cut stays for the next filter, so it isn't given to rotated(), which would recycle it.
        val upright = if (p.rotation == 0) out else Bitmap.createBitmap(out, 0, 0, out.width, out.height, Matrix().apply { postRotate(p.rotation.toFloat()) }, true)
        if (out !== cut && upright !== out) out.recycle()
        thumbs.put(key, upright)
        return upright
    }

    /**
     * A new folder for files handed to other apps (FileProvider path "shared"). The last few stay:
     * a mail may read its attachment only when it is sent, and must not find the next scan there.
     */
    fun sharedDir(context: Context): File {
        val all = File(context.cacheDir, "shared")
        val old = all.listFiles().orEmpty().sortedByDescending { it.name.toLongOrNull() ?: 0 }
        val yesterday = System.currentTimeMillis() - 86_400_000L
        old.filterIndexed { i, f -> i >= SHARED - 1 || (f.name.toLongOrNull() ?: 0) < yesterday }.forEach { it.deleteRecursively() }
        val name = maxOf(System.currentTimeMillis(), (old.firstOrNull()?.name?.toLongOrNull() ?: 0) + 1)
        return File(all, "$name").apply { mkdirs() }
    }

    private const val SHARED = 5

    /** "Copy 2026-12-18 1432", for what isn't kept; new documents get DocNames.next. */
    fun fileName(prefix: String, now: Date = Date()): String =
        "$prefix ${SimpleDateFormat("yyyy-MM-dd HHmm", Locale.US).format(now)}"

    /**
     * A PDF of [pages], each with its own filter and size, or all with [mode]. Scanner pages
     * ([ScanPage.dpi] > 0) without a size get their own from the resolution; camera pages without
     * one are fitted on [paper], turned to match the page.
     * [textFor] gives a page's recognised text, which goes in unseen so the PDF can be searched.
     */
    fun writePdf(
        pages: List<ScanPage>,
        out: File,
        mode: DocFilter.Mode? = null,
        paper: Paper = Paper.A4,
        textFor: (ScanPage) -> PageText? = { null },
        onPage: (Int) -> Unit = {},
        quality: PictureQuality = PictureQuality.HIGH
    ) {
        require(pages.isNotEmpty()) { "There are no pages." }
        val made = File(out.path + ".jpg")
        try {
            FileOutputStream(out).use { stream ->
                PdfWriter(stream).use { pdf ->
                    pages.forEachIndexed { n, original ->
                        onPage(n)
                        val page = original.with(mode)
                        val file = sizeOf(page.file) ?: error("Page ${n + 1} can't be read.")
                        val (image, turn) = picture(page, file, quality, made) ?: error("Page ${n + 1} can't be read.")
                        val (w, h) = shape(page, file).let { (w, h) -> if (page.rotation % 180 != 0) h to w else w to h }
                        val size = page.size
                        val (pw, ph) = when {
                            size != null && size != PageSize.ORIGINAL -> if (w > h) size.heightPt.toFloat() to size.widthPt.toFloat() else size.widthPt.toFloat() to size.heightPt.toFloat()
                            // Pixels at the scan resolution, in points.
                            page.dpi > 0 -> w * 72f / page.dpi to h * 72f / page.dpi
                            // The picture's own shape, as long as A4.
                            size != null -> (Paper.A4.heightPt / maxOf(w, h)).let { w * it to h * it }
                            w > h -> paper.heightPt.toFloat() to paper.widthPt.toFloat()
                            else -> paper.widthPt.toFloat() to paper.heightPt.toFloat()
                        }
                        pdf.addPage(pw, ph, image, turn, textFor(page), stretch = size != null)
                    }
                    pdf.finish()
                }
            }
        } catch (e: Throwable) {
            out.delete()
            throw e
        } finally {
            made.delete()
        }
    }

    /** What goes into the PDF for a page, with [made] as the place for a new JPEG, and how it is still to be turned. */
    private fun picture(page: ScanPage, file: Pair<Int, Int>, quality: PictureQuality, made: File): Pair<PdfWriter.Image, Int>? {
        val (w, h) = shape(page, file)
        val dots = page.size?.dots ?: 0
        val level = page.level
        val enlarge = level == null && quality == PictureQuality.HD && maxOf(w, h) < dots
        // A compressed page would get big again, and no better.
        val edge = if (level == null) PAGE_EDGE else (minOf(maxOf(w, h), PAGE_EDGE.toFloat()) * level.scale).toInt()
        val packing = minOf(quality.jpeg, level?.jpeg ?: 100)
        val jpeg = JpegInfo.read(page.file)
        val untouched = page.look.isPlain && page.fixes.isEmpty() && page.corners == null && jpeg != null
        if (untouched && !enlarge && packing == 100) return PdfWriter.Image.Jpeg(page.file, jpeg!!) to page.rotation

        val look = decided(page)
        val cut = cut(page, if (enlarge) dots else edge, enlarge) ?: return null
        val b = finished(page, cut)
        if (b !== cut) cut.recycle()
        try {
            // Black and white is smaller without JPEG, and has no grey haze around the letters.
            if (look.mode == DocFilter.Mode.BLACK_WHITE) return PdfWriter.Image.Gray(b.width, b.height, lumaOf(b)) to page.rotation
            FileOutputStream(made).use { b.compress(Bitmap.CompressFormat.JPEG, packing, it) }
        } finally {
            b.recycle()
        }
        // Compressing again what was compressed well already can make it bigger.
        if (untouched && !enlarge && made.length() >= page.file.length()) return PdfWriter.Image.Jpeg(page.file, jpeg!!) to page.rotation
        return PdfWriter.Image.Jpeg(made, JpegInfo.read(made) ?: return null) to page.rotation
    }

    /**
     * One JPEG per page in [dir], named after [base]. A turned page gets an EXIF orientation
     * instead of being re-encoded, so even a 600 dpi page is never decoded, unless a lower
     * [quality] makes it smaller.
     */
    fun writeJpegs(pages: List<ScanPage>, dir: File, base: String, quality: PictureQuality = PictureQuality.HIGH): List<File> {
        val names = names(base, pages.size, "jpg")
        return pages.mapIndexed { i, page ->
            val out = File(dir, names[i])
            if (quality.jpeg == 100 || !shrunk(page, out, quality.jpeg)) page.file.copyTo(out, overwrite = true)
            if (page.rotation != 0) runCatching {
                val tag = when (page.rotation) {
                    90 -> ExifInterface.ORIENTATION_ROTATE_90
                    180 -> ExifInterface.ORIENTATION_ROTATE_180
                    else -> ExifInterface.ORIENTATION_ROTATE_270
                }
                ExifInterface(out.path).apply {
                    setAttribute(ExifInterface.TAG_ORIENTATION, tag.toString())
                    saveAttributes()
                }
            }
            out
        }
    }

    /** Writes the page's picture to [out] once more, as a JPEG of that [quality]; false if it can't be read or didn't get smaller. */
    private fun shrunk(page: ScanPage, out: File, quality: Int): Boolean {
        val b = cut(page, PAGE_EDGE) ?: return false
        try {
            FileOutputStream(out).use { b.compress(Bitmap.CompressFormat.JPEG, quality, it) }
        } finally {
            b.recycle()
        }
        return out.length() in 1 until page.file.length()
    }

    /** "Scan.jpg", or "Scan (1).jpg", "Scan (2).jpg"… for several. */
    fun names(base: String, count: Int, extension: String): List<String> =
        if (count == 1) listOf("$base.$extension") else List(count) { "$base (${it + 1}).$extension" }
}
