package app.printjet.passport

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/*
 SnapForge's Passport Photo Maker, ported from the iPhone app's PassportModel.swift (itself a 1:1
 port of public/js/01-block.js 349-725 and public/js/passport-enhancer.js in
 github.com/abuzar310/snapforge). The same presets, frame, zoom, guides, auto-fit, photo check,
 lighting, background cut-out, sheets and file rules, with the same numbers and words. Pixel sizes
 are SnapForge's: print cells at 300 DPI on a 4 × 6 in sheet, and an editor frame 460 px tall that
 every output is scaled from.

 Plain Kotlin, no Android classes, so PassportParityTest can check it on the JVM against
 SnapForge's own outputs. Names follow the Swift file so the two can be read side by side.
 */

object Passport {
    /** 4 × 6 in at 300 DPI (SHEET_A, SHEET_B). */
    const val SHEET_SHORT = 1200
    const val SHEET_LONG = 1800

    /** Editor frame height (PREVIEW_H). */
    const val PREVIEW_HEIGHT = 460.0

    /** Photos are shrunk to this long side when loaded (MAX_SRC). */
    const val MAX_SOURCE = 1600.0

    /** SnapForge's MM(): millimetres to pixels at 300 DPI. */
    fun mm(mm: Double): Int = jsRound(mm / 25.4 * 300)

    /**
     * Eyes to chin as a share of the head (top of the hair to chin), for faces measured from their
     * eyes and chin. Real faces measure about 0.47-0.50; SnapForge's 0.55 made every head about 15%
     * bigger than meant after Auto-fit, with the hair cut off at the top of the photo.
     */
    const val EYES_TO_CHIN = 0.48
}

/** JavaScript's Math.round: halves go up. */
fun jsRound(x: Double): Int = floor(x + 0.5).toInt()

/** A store into a Uint8ClampedArray: clamped to 0...255, halves to even. */
fun clampedByte(x: Double): Int {
    if (!(x > 0)) return 0
    if (x >= 255) return 255
    val f = floor(x)
    val r = x - f
    if (r > 0.5) return f.toInt() + 1
    if (r < 0.5) return f.toInt()
    return if (f.toInt() % 2 == 0) f.toInt() else f.toInt() + 1
}

/** A size or a point in frame, photo or sheet pixels (CGSize / CGPoint in the Swift). */
data class SizeD(val width: Double, val height: Double)
data class PointD(val x: Double, val y: Double)

/** A rectangle in frame pixels, its top-left corner and size (CGRect in the Swift). */
data class RectD(val x: Double, val y: Double, val width: Double, val height: Double) {
    val maxX: Double get() = x + width
    val maxY: Double get() = y + height

    /** As CGRect.contains: the left and top edges are inside, the right and bottom ones not; an empty rectangle holds nothing. */
    fun contains(px: Double, py: Double): Boolean =
        width > 0 && height > 0 && px >= x && px < maxX && py >= y && py < maxY
}

/**
 * A photo size (SnapForge's PRESETS). A missing head value uses SnapForge's default: 0.70 of the
 * height (passes 0.60-0.80). The crown, eye and chin lines are where a real head of that size puts
 * them (see [eyeLine]).
 */
data class PassportPreset(
    val id: String,
    val label: String,
    /** Digital size, pixels (the single-photo download). */
    val w: Int,
    val h: Int,
    /** Print size at 300 DPI where it differs from the digital size. */
    val printW: Int? = null,
    val printH: Int? = null,
    val dpi: Int = 300,
    val minKb: Int? = null,
    val maxKb: Int? = null,
    val head: Double? = null,
    val headLo: Double? = null,
    val headHi: Double? = null,
    val eye: Double? = null
) {
    /** The print cell at 300 DPI (cell()). */
    val cell: SizeD get() = SizeD((printW ?: w).toDouble(), (printH ?: h).toDouble())
    val headFraction: Double get() = head ?: 0.70
    val headLow: Double get() = headLo ?: 0.60
    val headHigh: Double get() = headHi ?: 0.80

    /**
     * Guide lines, fractions of the height from the top. With no eye rule they are SnapForge's
     * (drawGuides(): 45% of the free height above the head) and the eye line sits where a real head
     * between those guides has its eyes. Where the office sets the eye height ([eye]), the crown and
     * chin lines follow from it instead. Either way Auto-fit puts the crown, eyes and chin on the
     * three lines.
     */
    val eyeLine: Double get() = eye ?: (crownLine + (1 - Passport.EYES_TO_CHIN) * headFraction)
    val crownLine: Double
        get() = if (eye != null) eye - (1 - Passport.EYES_TO_CHIN) * headFraction else (1 - headFraction) * 0.45
    val chinLine: Double get() = crownLine + headFraction

    /** "630 × 810 px · 35 × 45 mm · 457 DPI" (refreshDims()). */
    val dims: String
        get() {
            val mm = if (printW != null && printH != null)
                "${jsRound(printW.toDouble() / 300 * 25.4)} × ${jsRound(printH.toDouble() / 300 * 25.4)} mm · " else ""
            return "$w × $h px · " + mm + "$dpi DPI"
        }

    /** The editor frame: 460 px tall, the print cell's shape (setPreviewSize()). */
    val frame: SizeD
        get() {
            val c = cell
            return SizeD(jsRound(Passport.PREVIEW_HEIGHT * c.width / c.height).toDouble(), Passport.PREVIEW_HEIGHT)
        }

    companion object {
        val all: List<PassportPreset> = listOf(
            PassportPreset("in", "India — 35 × 45 mm (Passport Seva 630 × 810)", 630, 810,
                printW = Passport.mm(35.0), printH = Passport.mm(45.0), dpi = 457, minKb = 12, maxKb = 240,
                head = 0.825, headLo = 0.80, headHi = 0.85),
            // The US sets the eye height: 1 1/8 to 1 3/8 in from the bottom (0.31-0.44 from the top).
            PassportPreset("us", "USA — 2 × 2 in (51 × 51 mm)", 600, 600, dpi = 300,
                head = 0.62, headLo = 0.50, headHi = 0.69, eye = 0.38),
            PassportPreset("uk", "UK — 35 × 45 mm (digital 600 × 750)", 600, 750,
                printW = Passport.mm(35.0), printH = Passport.mm(45.0), dpi = 435, minKb = 52,
                head = 0.70, headLo = 0.64, headHi = 0.76),
            // Head sizes from each office's rules (SnapForge r12, iOS 0.4.1): EU / Australia / Japan
            // 32-36 mm of 45, Canada 31-36 mm of 70, China 28-33 mm of 48. The eye line is where the
            // crown and chin guides put the eyes.
            PassportPreset("eu", "Schengen / EU — 35 × 45 mm", Passport.mm(35.0), Passport.mm(45.0), dpi = 300,
                head = 0.76, headLo = 0.72, headHi = 0.80),
            PassportPreset("au", "Australia — 35 × 45 mm", Passport.mm(35.0), Passport.mm(45.0), dpi = 300,
                head = 0.76, headLo = 0.72, headHi = 0.80),
            PassportPreset("ca", "Canada — 50 × 70 mm", Passport.mm(50.0), Passport.mm(70.0), dpi = 300,
                head = 0.48, headLo = 0.45, headHi = 0.51),
            PassportPreset("cn", "China visa — 33 × 48 mm", Passport.mm(33.0), Passport.mm(48.0), dpi = 300,
                head = 0.63, headLo = 0.59, headHi = 0.68),
            PassportPreset("jp", "Japan — 35 × 45 mm", Passport.mm(35.0), Passport.mm(45.0), dpi = 300,
                head = 0.76, headLo = 0.72, headHi = 0.80),
            PassportPreset("sq", "Square — 35 × 35 mm", Passport.mm(35.0), Passport.mm(35.0), dpi = 300)
        )

        fun byId(id: String?): PassportPreset = all.firstOrNull { it.id == id } ?: all[0]
    }
}

/** The background colours (the #pp-swatches buttons). */
data class PassportColor(val hex: String, val name: String) {
    /** 0xRRGGBB. */
    val rgb: Int get() = hex.drop(1).toIntOrNull(16) ?: 0xFFFFFF

    companion object {
        val all: List<PassportColor> = listOf(
            PassportColor("#ffffff", "White"),
            PassportColor("#f2f2f2", "Off-white"),
            PassportColor("#d7e6f5", "Light blue"),
            PassportColor("#c9d6e8", "Pale blue-grey"),
            PassportColor("#bfc4c9", "Light grey")
        )

        fun byHex(hex: String?): PassportColor = all.firstOrNull { it.hex == hex } ?: all[0]
    }
}

// ---- Sheets

/** How many print cells fit on the 4 × 6 in sheet, upright or sideways (sheetPlan()). */
data class SheetPlan(val w: Int, val h: Int, val cols: Int, val rows: Int, val count: Int) {
    /** "6×4 in" sideways, "4×6 in" upright. */
    val sizeText: String get() = if (w > h) "6×4 in" else "4×6 in"

    companion object {
        fun best(cell: SizeD): SheetPlan {
            val pw = cell.width.toInt()
            val ph = cell.height.toInt()
            var best: SheetPlan? = null
            for ((w, h) in listOf(Passport.SHEET_SHORT to Passport.SHEET_LONG, Passport.SHEET_LONG to Passport.SHEET_SHORT)) {
                val cols = max(1, w / pw)
                val rows = max(1, h / ph)
                if (best == null || cols * rows > best.count) best = SheetPlan(w, h, cols, rows, cols * rows)
            }
            return best!!
        }
    }
}

/** Where the photos go on a sheet: top-left corners, in sheet pixels. */
data class SheetLayout(val size: SizeD, val cell: SizeD, val origins: List<PointD>) {

    /** Length of the corner crop marks. */
    val markLength: Double get() = min(12, jsRound(min(cell.width, cell.height) * 0.04)).toDouble()

    companion object {
        /**
         * "Download print sheet" (composeSheet()): the best plan, a gutter of 1.3% of the sheet
         * width (at least 6 px) made smaller until the block fits, the block centred.
         */
        fun printSheet(cell: SizeD): Pair<SheetLayout, SheetPlan> {
            val b = SheetPlan.best(cell)
            val pw = cell.width.toInt()
            val ph = cell.height.toInt()
            var g = max(6, jsRound(b.w * 0.013))
            while (g > 0 && (b.cols * pw + (b.cols - 1) * g > b.w || b.rows * ph + (b.rows - 1) * g > b.h)) g -= 2
            if (g < 0) g = 0
            val blockW = b.cols * pw + (b.cols - 1) * g
            val blockH = b.rows * ph + (b.rows - 1) * g
            val left = jsRound((b.w - blockW).toDouble() / 2)
            val top = jsRound((b.h - blockH).toDouble() / 2)
            val origins = ArrayList<PointD>()
            for (r in 0 until b.rows) for (c in 0 until b.cols) {
                origins += PointD((left + c * (pw + g)).toDouble(), (top + r * (ph + g)).toDouble())
            }
            return SheetLayout(SizeD(b.w.toDouble(), b.h.toDouble()), cell, origins) to b
        }

        /**
         * "Sheet with cut marks" (composeEnhancedSheet()): always upright 1200 × 1800, a 12 px gutter
         * made smaller where the photos fill the width (USA), the block centred.
         */
        fun cutMarksSheet(cell: SizeD): SheetLayout {
            val bigW = Passport.SHEET_SHORT
            val bigH = Passport.SHEET_LONG
            val pw = cell.width.toInt()
            val ph = cell.height.toInt()
            val cols = max(1, bigW / pw)
            val rows = max(1, bigH / ph)
            var gutter = jsRound(min(bigW, bigH) * 0.01)
            if (cols > 1) gutter = min(gutter, floor((bigW - cols * pw).toDouble() / (cols - 1)).toInt())
            if (rows > 1) gutter = min(gutter, floor((bigH - rows * ph).toDouble() / (rows - 1)).toInt())
            gutter = max(0, gutter)
            val totalW = cols * pw + (cols - 1) * gutter
            val totalH = rows * ph + (rows - 1) * gutter
            val ox = jsRound((bigW - totalW).toDouble() / 2)
            val oy = jsRound((bigH - totalH).toDouble() / 2)
            val origins = ArrayList<PointD>()
            for (r in 0 until rows) for (c in 0 until cols) {
                origins += PointD((ox + c * (pw + gutter)).toDouble(), (oy + r * (ph + gutter)).toDouble())
            }
            return SheetLayout(SizeD(bigW.toDouble(), bigH.toDouble()), cell, origins)
        }
    }
}

// ---- Frame

/** The face, as auto-fit uses it: eye centres and the bottom of the face, in source pixels. */
data class FaceMarks(
    val eyeX: Double,
    val eyeY: Double,
    /** The two eyes' heights, for the tilt check. */
    val rY: Double,
    val lY: Double,
    val chinY: Double
) {
    /** Crown to chin, estimated from eyes to chin (Passport.EYES_TO_CHIN of the head). */
    val headPx: Double get() = max(1.0, (chinY - eyeY) / Passport.EYES_TO_CHIN)

    fun scaled(k: Double) = FaceMarks(eyeX * k, eyeY * k, rY * k, lY * k, chinY * k)
}

/**
 * How the photo sits in the editor frame: source pixels × scale, its top-left at (offX, offY),
 * in frame pixels (scale, offX, offY in 01-block.js).
 */
data class PhotoFit(val scale: Double, val offX: Double, val offY: Double) {

    /** Zoom to [newScale] keeping [anchor] (frame pixels) still. */
    fun zoomed(newScale: Double, anchor: PointD): PhotoFit {
        val k = newScale / scale
        return PhotoFit(newScale, anchor.x - (anchor.x - offX) * k, anchor.y - (anchor.y - offY) * k)
    }

    fun moved(dx: Double, dy: Double) = PhotoFit(scale, offX + dx, offY + dy)

    companion object {
        /** The photo just covering the frame, at 92%, centred and 4% of the height up (fitImage()). */
        fun initial(image: SizeD, frame: SizeD): PhotoFit {
            val cover = max(frame.width / image.width, frame.height / image.height)
            val s = cover * 0.92
            return PhotoFit(s, (frame.width - image.width * s) / 2, (frame.height - image.height * s) / 2 - frame.height * 0.04)
        }

        /** The zoom slider's ends: 0.4 to 3 times the cover size, to 3 decimals (syncZoom()). */
        fun zoomRange(image: SizeD, frame: SizeD): ClosedFloatingPointRange<Double> {
            val cover = max(frame.width / image.width, frame.height / image.height)
            // Swift's rounded() and toFixed(3) take a half up (4312.5 → 4.313); Math.rint would go to even.
            fun fixed3(v: Double) = floor(v * 1000 + 0.5) / 1000
            return fixed3(cover * 0.4)..fixed3(cover * 3)
        }

        /**
         * "Auto-fit face" (autoFit()): head (crown to chin) at the preset's share of the height, eyes
         * on the eye line, the point between the eyes in the middle.
         */
        fun autoFit(face: FaceMarks, preset: PassportPreset, image: SizeD, frame: SizeD): PhotoFit {
            val targetHead = preset.headFraction * frame.height
            val eyeTargetY = preset.eyeLine * frame.height
            val range = zoomRange(image, frame)
            val ns = min(max(targetHead / face.headPx, range.start), range.endInclusive)
            return PhotoFit(ns, frame.width / 2 - face.eyeX * ns, eyeTargetY - face.eyeY * ns)
        }
    }
}

// ---- Photo check

/** One line of the photo check: a green tick, an amber "!" or a red cross. */
data class CheckRow(val state: State, val label: String, val tip: String? = null) {
    enum class State { OK, WARN, BAD }
}

/**
 * The frame's measurements the check uses (_stats()): colour spread of the top 6% and the side
 * 5% strips, and the brightness of the middle of the frame.
 */
data class PhotoStats(
    /** Null when too little of the wall shows to judge it. */
    val bgStd: Double?,
    val faceLum: Double
) {
    companion object {
        /** Background samples needed for a verdict on the wall. */
        const val MIN_WALL_SAMPLES = 50

        /**
         * [d]: the frame as shown (photo over the background colour), [pw] × [ph] pixels, RGBA.
         * [head], in the same pixels, is left out of the wall's sample once the face is known
         * ([headArea]), and the side strips stop at its bottom, the chin, so hair and shoulders
         * don't count as a busy wall. Without it this is SnapForge's _stats() exactly.
         */
        fun measure(d: ByteArray, pw: Int, ph: Int, head: RectD? = null): PhotoStats? {
            if (pw <= 0 || ph <= 0 || d.size < pw * ph * 4) return null
            val t = max(2, jsRound(ph * 0.06))
            val sw = max(2, jsRound(pw * 0.05))
            var sr = 0.0
            var sg = 0.0
            var sb = 0.0
            // The samples, as r, g, b triples.
            val arr = DoubleArrayList()
            fun ad(xx: Int, yy: Int) {
                if (head != null && head.contains(xx + 0.5, yy + 0.5)) return
                val i = (yy * pw + xx) * 4
                val r = (d[i].toInt() and 255).toDouble()
                val g = (d[i + 1].toInt() and 255).toDouble()
                val b = (d[i + 2].toInt() and 255).toDouble()
                sr += r; sg += g; sb += b
                arr.add(r); arr.add(g); arr.add(b)
            }
            var yy = 0
            while (yy < t) {
                var xx = 0
                while (xx < pw) { ad(xx, yy); xx += 3 }
                yy += 1
            }
            val sideEnd = if (head == null) ph else min(ph, max(t, ceil(head.maxY).toInt()))
            yy = t
            while (yy < sideEnd) {
                for (xx in 0 until sw) ad(xx, yy)
                for (xx in (pw - sw) until pw) ad(xx, yy)
                yy += 3
            }
            val samples = arr.size / 3
            var bgStd: Double? = null
            if (samples > 0 && (head == null || samples >= MIN_WALL_SAMPLES)) {
                val bn = samples.toDouble()
                val mr = sr / bn
                val mg = sg / bn
                val mb = sb / bn
                var vv = 0.0
                var k = 0
                while (k < arr.size) {
                    val r = arr[k]; val g = arr[k + 1]; val b = arr[k + 2]
                    vv += (r - mr) * (r - mr) + (g - mg) * (g - mg) + (b - mb) * (b - mb)
                    k += 3
                }
                bgStd = sqrt(vv / bn)
            } else if (head == null) {
                return null
            }
            var ls = 0.0
            var ln = 0.0
            yy = jsRound(ph * 0.22)
            while (yy < jsRound(ph * 0.78)) {
                var xx = jsRound(pw * 0.28)
                while (xx < jsRound(pw * 0.72)) {
                    val i = (yy * pw + xx) * 4
                    ls += 0.2126 * (d[i].toInt() and 255) + 0.7152 * (d[i + 1].toInt() and 255) + 0.0722 * (d[i + 2].toInt() and 255)
                    ln += 1
                    xx += 3
                }
                yy += 3
            }
            return PhotoStats(bgStd, ls / max(1.0, ln))
        }

        /**
         * The head in frame pixels, a little larger than the face model's crown-to-chin box: from
         * above the hair to the chin, 0.8 of the head's height wide (hair and ears), centred on the eyes.
         */
        fun headArea(face: FaceMarks, fit: PhotoFit): RectD {
            val head = face.headPx * fit.scale
            val cx = face.eyeX * fit.scale + fit.offX
            val eyes = face.eyeY * fit.scale + fit.offY
            val top = eyes - (1 - Passport.EYES_TO_CHIN + 0.13) * head
            val chin = face.chinY * fit.scale + fit.offY
            return RectD(cx - 0.4 * head, top, 0.8 * head, max(0.0, chin - top))
        }
    }
}

/** A growable list of doubles, without boxing. */
private class DoubleArrayList {
    private var a = DoubleArray(256)
    var size = 0
        private set

    fun add(v: Double) {
        if (size == a.size) a = a.copyOf(a.size * 2)
        a[size++] = v
    }

    operator fun get(i: Int) = a[i]
}

object PhotoCheck {
    /** Shown until the face has been found (runCheck() without lastFace). */
    const val AUTO_FIT_HINT = "Tap Auto-fit face to check head size, tilt & centring."

    /** The rows of the photo check, in SnapForge's order and words (runCheck()). */
    fun rows(face: FaceMarks?, fit: PhotoFit, preset: PassportPreset, frame: SizeD, removed: Boolean, stats: PhotoStats?): List<CheckRow> {
        val rows = ArrayList<CheckRow>()
        if (face != null) {
            val headFrac = face.headPx * fit.scale / frame.height
            val lo = preset.headLow
            val hi = preset.headHigh
            val mid = (lo + hi) / 2
            rows += if (headFrac >= lo && headFrac <= hi) {
                CheckRow(CheckRow.State.OK, "Head size looks right")
            } else if (headFrac >= lo - 0.08 && headFrac <= hi + 0.08) {
                CheckRow(CheckRow.State.WARN, "Head size a little " + (if (headFrac < mid) "small" else "large"), "Auto-fit nudges it")
            } else {
                CheckRow(CheckRow.State.BAD, "Head " + (if (headFrac < mid) "too small" else "too large"), "tap Auto-fit")
            }
            val tilt = abs(face.rY - face.lY) / face.headPx
            rows += when {
                tilt < 0.045 -> CheckRow(CheckRow.State.OK, "Eyes are level")
                tilt < 0.09 -> CheckRow(CheckRow.State.WARN, "Head slightly tilted")
                else -> CheckRow(CheckRow.State.BAD, "Head is tilted", "straighten the photo")
            }
            val ex = face.eyeX * fit.scale + fit.offX
            val off = abs(ex - frame.width / 2) / frame.width
            rows += when {
                off < 0.05 -> CheckRow(CheckRow.State.OK, "Face is centred")
                off < 0.10 -> CheckRow(CheckRow.State.WARN, "Slightly off-centre")
                else -> CheckRow(CheckRow.State.BAD, "Face off-centre", "drag to centre")
            }
        }
        if (stats != null) {
            val bgStd = stats.bgStd
            if (removed) {
                rows += CheckRow(CheckRow.State.OK, "Background is plain")
            } else if (bgStd != null) {
                // No row when too little of the wall shows to judge it.
                rows += when {
                    bgStd < 22 -> CheckRow(CheckRow.State.OK, "Background looks plain")
                    bgStd < 42 -> CheckRow(CheckRow.State.WARN, "Background a bit busy", "a plain wall is best")
                    else -> CheckRow(CheckRow.State.BAD, "Background not plain", "use Remove background")
                }
            }
            rows += when {
                stats.faceLum >= 92 && stats.faceLum <= 208 -> CheckRow(CheckRow.State.OK, "Lighting looks good")
                stats.faceLum < 92 -> CheckRow(CheckRow.State.WARN, "Photo looks a little dark")
                else -> CheckRow(CheckRow.State.WARN, "Photo looks a little bright")
            }
        }
        return rows
    }
}

// ---- Lighting

/**
 * "Adjust lighting" (passport-enhancer.js): brightness and contrast, then a shadow lift and a
 * highlight pull measured on that result. All at 0 is the photo exactly as it came.
 */
data class Lighting(val bright: Int = 0, val contrast: Int = 0, val shadows: Int = 0, val highlights: Int = 0) {

    val isOn: Boolean get() = bright != 0 || contrast != 0 || shadows != 0 || highlights != 0

    /** applyLighting() on straight (not premultiplied) RGBA; alpha is left as it is. */
    fun apply(d: ByteArray) {
        val add = bright * 2.55
        val k = (contrast + 50).toDouble() / 50
        val sAmt = shadows * 0.5
        val hAmt = highlights * 0.5
        fun level(v: Byte): Double = min(255, max(0, jsRound(((v.toInt() and 255) - 128) * k + 128 + add))).toDouble()
        var i = 0
        while (i + 3 < d.size) {
            val r = level(d[i])
            val g = level(d[i + 1])
            val u = level(d[i + 2])
            val lum = 0.2126 * r + 0.7152 * g + 0.0722 * u
            var f = 0.0
            if (lum < 128 && sAmt > 0) f = (128 - lum) / 128 * sAmt
            else if (lum > 128 && hAmt > 0) f = -(lum - 128) / 127 * hAmt
            d[i] = clampedByte(r + f).toByte()
            d[i + 1] = clampedByte(g + f).toByte()
            d[i + 2] = clampedByte(u + f).toByte()
            i += 4
        }
    }

    companion object {
        /** The "Auto" button. */
        val AUTO = Lighting(12, 8, 10, 5)
        val BRIGHT_RANGE = -50..50
        val CONTRAST_RANGE = -50..50
        val SHADOWS_RANGE = 0..50
        val HIGHLIGHTS_RANGE = 0..30
    }
}

// ---- Background

object Matte {
    /**
     * The cut-out's edge (removeBgAI()): [pa] is the person matte, 0-255, already scaled to the
     * photo and blurred. Coverage goes through a smoothstep from 0.3 to 0.7; half-covered pixels
     * are cleaned of the old background, F = C + k(C - B), B the background colour nearby (from a
     * coarse grid of clearly-background pixels, grown into the cells the person covers) and k
     * capped, so a coloured wall doesn't bleed into the new background. [d] is straight RGBA.
     */
    fun apply(d: ByteArray, pa: ByteArray, W: Int, H: Int) {
        // SnapForge keeps the grid in Float32Arrays and does the arithmetic in doubles; so does this.
        val G = max(8, jsRound(max(W, H).toDouble() / 40))
        val gw = (W + G - 1) / G
        val gh = (H + G - 1) / G
        val n = gw * gh
        val sr = FloatArray(n)
        val sg = FloatArray(n)
        val sb = FloatArray(n)
        val sn = FloatArray(n)
        var y = 0
        while (y < H) {
            var x = 0
            while (x < W) {
                val p = (pa[y * W + x].toInt() and 255) / 255.0
                if (p < 0.15) {
                    val i = (y * W + x) * 4
                    val wgt = 1 - p
                    val c = (y / G) * gw + x / G
                    sr[c] = (sr[c].toDouble() + (d[i].toInt() and 255) * wgt).toFloat()
                    sg[c] = (sg[c].toDouble() + (d[i + 1].toInt() and 255) * wgt).toFloat()
                    sb[c] = (sb[c].toDouble() + (d[i + 2].toInt() and 255) * wgt).toFloat()
                    sn[c] = (sn[c].toDouble() + wgt).toFloat()
                }
                x += 2
            }
            y += 2
        }
        var br = FloatArray(n)
        var bg = FloatArray(n)
        var bb = FloatArray(n)
        var has = BooleanArray(n)
        for (c in 0 until n) {
            if (sn[c] > 0) {
                br[c] = (sr[c].toDouble() / sn[c].toDouble()).toFloat()
                bg[c] = (sg[c].toDouble() / sn[c].toDouble()).toFloat()
                bb[c] = (sb[c].toDouble() / sn[c].toDouble()).toFloat()
                has[c] = true
            }
        }
        val steps = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)
        for (pass in 0 until max(gw, gh)) {
            val nr = br.copyOf()
            val ng = bg.copyOf()
            val nb = bb.copyOf()
            val nh = has.copyOf()
            var grew = false
            for (gy in 0 until gh) for (gx in 0 until gw) {
                val c = gy * gw + gx
                if (has[c]) continue
                var ar = 0.0
                var ag = 0.0
                var ab = 0.0
                var an = 0.0
                for ((ox, oy) in steps) {
                    val xx = gx + ox
                    val yy = gy + oy
                    if (xx < 0 || yy < 0 || xx >= gw || yy >= gh) continue
                    val k = yy * gw + xx
                    if (has[k]) { ar += br[k].toDouble(); ag += bg[k].toDouble(); ab += bb[k].toDouble(); an += 1 }
                }
                if (an > 0) {
                    nr[c] = (ar / an).toFloat(); ng[c] = (ag / an).toFloat(); nb[c] = (ab / an).toFloat()
                    nh[c] = true; grew = true
                }
            }
            br = nr; bg = ng; bb = nb; has = nh
            if (!grew) break
        }
        finishMatte(d, pa, W, H, G, gw, br, bg, bb, has)
    }

    private fun finishMatte(
        d: ByteArray, pa: ByteArray, W: Int, H: Int, G: Int, gw: Int,
        br: FloatArray, bg: FloatArray, bb: FloatArray, has: BooleanArray
    ) {
        for (y in 0 until H) for (x in 0 until W) {
            val i = (y * W + x) * 4
            var a = ((pa[y * W + x].toInt() and 255) / 255.0 - 0.3) / 0.4
            a = if (a < 0) 0.0 else if (a > 1) 1.0 else a
            a = a * a * (3 - 2 * a)
            if (a >= 0.995) { d[i + 3] = 255.toByte(); continue }
            if (a <= 0.005) { d[i + 3] = 0; continue }
            val c = (y / G) * gw + x / G
            if (has[c]) {
                val k = min(0.6, (1 - a) / a) * 0.8
                for (ch in 0..2) {
                    val v = (d[i + ch].toInt() and 255).toDouble()
                    val b = (if (ch == 0) br[c] else if (ch == 1) bg[c] else bb[c]).toDouble()
                    d[i + ch] = clampedByte(max(0.0, min(255.0, v + k * (v - b)))).toByte()
                }
            }
            d[i + 3] = clampedByte(jsRound(a * 255).toDouble()).toByte()
        }
    }

    /** The blur that rounds the matte's steps: max(2, round(long side / 200)) px. */
    fun blurRadius(width: Int, height: Int): Int = max(2, jsRound(max(width, height).toDouble() / 200))

    /**
     * A Gaussian blur of a one-byte-per-pixel matte with standard deviation [sigma], the edges
     * padded with their own values (Core Image's clampedToExtent, the canvas filter's padding).
     */
    fun blur(src: ByteArray, w: Int, h: Int, sigma: Double): ByteArray {
        if (sigma <= 0 || w <= 0 || h <= 0) return src.copyOf()
        val r = kotlin.math.ceil(sigma * 3).toInt()
        val kernel = DoubleArray(2 * r + 1) { exp(-((it - r) * (it - r)) / (2 * sigma * sigma)) }
        val sum = kernel.sum()
        for (i in kernel.indices) kernel[i] /= sum
        val tmp = FloatArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var acc = 0.0
                for (k in -r..r) {
                    val xx = if (x + k < 0) 0 else if (x + k >= w) w - 1 else x + k
                    acc += kernel[k + r] * (src[row + xx].toInt() and 255)
                }
                tmp[row + x] = acc.toFloat()
            }
        }
        val out = ByteArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var acc = 0.0
            for (k in -r..r) {
                val yy = if (y + k < 0) 0 else if (y + k >= h) h - 1 else y + k
                acc += kernel[k + r] * tmp[yy * w + x]
            }
            out[y * w + x] = min(255, max(0, jsRound(acc))).toByte()
        }
        return out
    }
}

/**
 * The fallback when the person can't be found (removeBgLocal()): clears the pixels joined to the
 * photo's edge whose colour is within [tolerance] of the average of eight edge points.
 */
object FloodFill {
    const val DEFAULT_TOLERANCE = 55

    fun remove(d: ByteArray, W: Int, H: Int, tolerance: Int) {
        if (W <= 0 || H <= 0 || d.size < W * H * 4) return
        fun ch(x: Int, y: Int, c: Int) = (d[(y * W + x) * 4 + c].toInt() and 255).toDouble()
        val pts = listOf(0 to 0, W - 1 to 0, 0 to H - 1, W - 1 to H - 1, (W shr 1) to 0, (W shr 1) to H - 1, 0 to (H shr 1), W - 1 to (H shr 1))
        // Summed in the same order as the Swift (and SnapForge) for the same rounding.
        var sr = 0.0
        var sg = 0.0
        var sb = 0.0
        for ((x, y) in pts) sr += ch(x, y, 0)
        for ((x, y) in pts) sg += ch(x, y, 1)
        for ((x, y) in pts) sb += ch(x, y, 2)
        val br = sr / 8
        val bgc = sg / 8
        val bb = sb / 8
        val tol2 = (tolerance * tolerance).toDouble()
        val visited = BooleanArray(W * H)
        var stack = IntArray(max(16, W * 4))
        var top = 0
        fun seed(p: Int) {
            if (!visited[p]) {
                visited[p] = true
                if (top == stack.size) stack = stack.copyOf(stack.size * 2)
                stack[top++] = p
            }
        }
        for (x in 0 until W) { seed(x); seed((H - 1) * W + x) }
        for (y in 0 until H) { seed(y * W); seed(y * W + W - 1) }
        while (top > 0) {
            val p = stack[--top]
            val i = p * 4
            val dr = (d[i].toInt() and 255) - br
            val dg = (d[i + 1].toInt() and 255) - bgc
            val db = (d[i + 2].toInt() and 255) - bb
            if (dr * dr + dg * dg + db * db <= tol2) {
                d[i + 3] = 0
                val xx = p % W
                val yy = p / W
                if (xx + 1 < W) seed(p + 1)
                if (xx > 0) seed(p - 1)
                if (yy + 1 < H) seed(p + W)
                if (yy > 0) seed(p - W)
            }
        }
    }
}

// ---- Files

/** SnapForge's JPEG rules (setJpegDpi(), padJpeg(), exportJpeg()). */
object JpegFile {
    /** Writes [dpi] into the JFIF header, adding one if the file has none. */
    fun settingDpi(data: ByteArray, dpi: Int): ByteArray {
        val b = data.copyOf()
        if (b.size < 2 || b[0] != 0xFF.toByte() || b[1] != 0xD8.toByte()) return data
        val hi = (dpi shr 8 and 255).toByte()
        val lo = (dpi and 255).toByte()
        if (b.size >= 10 && b[2] == 0xFF.toByte() && b[3] == 0xE0.toByte() && b[6] == 0x4A.toByte() &&
            b[7] == 0x46.toByte() && b[8] == 0x49.toByte() && b[9] == 0x46.toByte()
        ) {
            for ((k, v) in listOf(13 to 1.toByte(), 14 to hi, 15 to lo, 16 to hi, 17 to lo)) if (k < b.size) b[k] = v
            return b
        }
        val app0 = byteArrayOf(
            0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01, 0x01, 0x01, hi, lo, hi, lo, 0x00, 0x00
        )
        return byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + app0 + b.copyOfRange(2, b.size)
    }

    /**
     * Makes the file at least [size] bytes with a comment block after the JFIF header; the
     * picture doesn't change (some forms reject small files).
     */
    fun padded(data: ByteArray, size: Int): ByteArray {
        if (data.size < 4 || data[0] != 0xFF.toByte() || data[1] != 0xD8.toByte() || data.size >= size) return data
        val at = if (data[2] == 0xFF.toByte() && data[3] == 0xE0.toByte()) 20 else 2
        var extra = max(4, size - data.size)
        val com = java.io.ByteArrayOutputStream()
        // One comment block, as SnapForge writes it; split only past a block's 64 KB limit.
        while (extra > 0) {
            val part = min(extra, 65_537)
            val pad = max(0, part - 4)
            val len = pad + 2
            com.write(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), (len shr 8 and 255).toByte(), (len and 255).toByte()))
            com.write(ByteArray(pad))
            extra -= max(4, part)
        }
        val cut = min(at, data.size)
        return data.copyOfRange(0, cut) + com.toByteArray() + data.copyOfRange(cut, data.size)
    }

    /**
     * The quality steps exportJpeg() tries: 0.92, then 0.08 lower while the file is over the
     * limit and the quality above 0.5.
     */
    fun nextQuality(q: Double): Double = jsRound((q - 0.08) * 100) / 100.0

    /** Encodes with [encode] at 0.92 and lower until under [maxKb], sets the DPI, then pads to [minKb]. */
    fun export(dpi: Int, minKb: Int?, maxKb: Int?, encode: (Double) -> ByteArray): ByteArray {
        var q = 0.92
        while (true) {
            var out = settingDpi(encode(q), dpi)
            if (maxKb != null && out.size > maxKb * 1024 && q > 0.5) {
                q = nextQuality(q)
                continue
            }
            if (minKb != null && out.size < minKb * 1024) out = padded(out, minKb * 1024)
            return out
        }
    }

    /** File names as SnapForge gives them. */
    fun singleName(p: PassportPreset) = "passport-${p.id}-${p.w}x${p.h}.jpg"
    fun sheetName(p: PassportPreset, count: Int) = "passport-sheet-${p.id}-${count}up.jpg"
    fun cutMarksName(p: PassportPreset) = "passport-sheet-cutmarks-" + p.label.filter { it.isAsciiAlnum() } + ".jpg"
    fun pdfName(p: PassportPreset): String {
        val out = StringBuilder()
        var gap = false
        for (ch in p.label) {
            if (ch.isAsciiAlnum()) {
                if (gap && out.isNotEmpty()) out.append('_')
                out.append(ch)
                gap = false
            } else {
                gap = true
            }
        }
        return (if (out.isEmpty()) "passport" else out.toString()) + ".pdf"
    }

    private fun Char.isAsciiAlnum() = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'
}
