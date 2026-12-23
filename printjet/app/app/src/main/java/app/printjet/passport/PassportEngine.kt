package app.printjet.passport

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceContour
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenter
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A photo as straight (not premultiplied) RGBA bytes, for SnapForge's pixel maths, and as a
 * bitmap for drawing. Made off the main thread.
 */
class PassportImage(val pixels: ByteArray, val width: Int, val height: Int, val bitmap: Bitmap) {
    val size: SizeD get() = SizeD(width.toDouble(), height.toDouble())

    companion object {
        fun of(pixels: ByteArray, width: Int, height: Int): PassportImage =
            PassportImage(pixels, width, height, PassportEngine.bitmap(pixels, width, height))
    }
}

/**
 * The passport maker's work with Android's graphics and ML Kit, all on the phone. The numbers come
 * from SnapForge (PassportModel.kt); only the face and person models differ. Everything here is
 * blocking: call it off the main thread.
 */
object PassportEngine {

    private const val TAG = "PrintJet"

    // ---- Input

    /**
     * The photo upright, shrunk to 1600 px on the long side like SnapForge (handleFile()). Big
     * photos are decoded at a power-of-two fraction first, so a 48 MP picture never sits in memory
     * at full size.
     */
    fun prepare(context: Context, uri: Uri): PassportImage? =
        runCatching { decode(context, uri)?.let { prepare(it) } }
            .onFailure { Log.w(TAG, "passport: couldn't load $uri", it) }
            .getOrNull()

    /** [image] shrunk to 1600 px on the long side; [image] may be recycled. */
    fun prepare(image: Bitmap): PassportImage {
        val sd = min(1.0, Passport.MAX_SOURCE / max(image.width, image.height))
        val w = max(1, jsRound(image.width * sd))
        val h = max(1, jsRound(image.height * sd))
        var src = if (image.config == Bitmap.Config.ARGB_8888) image
        else (image.copy(Bitmap.Config.ARGB_8888, false) ?: error("Couldn't convert the picture")).also { image.recycle() }
        // Halve first so the last, bilinear step never shrinks by more than half (no aliasing).
        while (src.width / 2 >= w && src.height / 2 >= h && src.width / 2 > 0 && src.height / 2 > 0) {
            val half = Bitmap.createScaledBitmap(src, src.width / 2, src.height / 2, true)
            if (half !== src) src.recycle()
            src = half
        }
        val out = if (src.width == w && src.height == h) src
        else Bitmap.createScaledBitmap(src, w, h, true).also { if (it !== src) src.recycle() }
        return PassportImage(straightRGBA(out), w, h, out)
    }

    private fun decode(context: Context, uri: Uri): Bitmap? {
        val cr = context.contentResolver
        if (Build.VERSION.SDK_INT >= 28) {
            // ImageDecoder turns the picture upright from its EXIF orientation by itself. It refuses
            // some files BitmapFactory still opens (a picture cut short, say), so those go on below.
            runCatching {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(cr, uri)) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                    decoder.setTargetSampleSize(sampleSize(info.size.width, info.size.height))
                }
            }.onSuccess { return it }
                .onFailure { Log.w(TAG, "passport: ImageDecoder couldn't open $uri, trying BitmapFactory", it) }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bmp = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null
        val rotation = runCatching {
            cr.openInputStream(uri)?.use { s ->
                when (ExifInterface(s).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270
                    else -> 0
                }
            } ?: 0
        }.getOrDefault(0)
        if (rotation == 0) return bmp
        val turned = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rotation.toFloat()) }, true)
        if (turned !== bmp) bmp.recycle()
        return turned
    }

    /** The largest power of two that keeps the long side at 1600 px or more. */
    fun sampleSize(width: Int, height: Int): Int {
        var sample = 1
        while (max(width, height) / (sample * 2) >= Passport.MAX_SOURCE) sample *= 2
        return sample
    }

    // ---- Face

    /**
     * The largest face (SnapForge keeps the biggest BlazeFace box): the eye centres and the bottom
     * of the face. ML Kit's face landmarks and contour first; Android's older FaceDetector, which
     * only finds the eyes, if ML Kit can't run.
     */
    fun findFace(photo: PassportImage): FaceMarks? {
        val ml = runCatching { findFaceMlKit(photo.bitmap) }
            .onFailure { Log.w(TAG, "passport: ML Kit face detection failed", it) }
        if (ml.isSuccess) return ml.getOrNull()
        return runCatching { findFaceAndroid(photo.bitmap) }
            .onFailure { Log.w(TAG, "passport: FaceDetector failed", it) }
            .getOrNull()
    }

    private fun faceDetector(): FaceDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
            .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
            .setContourMode(FaceDetectorOptions.CONTOUR_MODE_ALL)
            .build()
    )

    private fun personSegmenter(): SubjectSegmenter = SubjectSegmentation.getClient(
        SubjectSegmenterOptions.Builder().enableForegroundConfidenceMask().build()
    )

    /**
     * Asks Google Play services to fetch the face and person models now, when the passport maker
     * opens, so they are there by the time Auto-fit or Remove background is tapped. Without Play
     * services (or offline) nothing happens and the fallbacks are used.
     */
    fun fetchModels(context: Context) {
        runCatching {
            val face = faceDetector()
            val person = personSegmenter()
            ModuleInstall.getClient(context)
                .installModules(ModuleInstallRequest.newBuilder().addApi(face).addApi(person).build())
                .addOnCompleteListener { face.close(); person.close() }
        }.onFailure { Log.w(TAG, "passport: couldn't ask for the ML Kit models", it) }
    }

    private fun findFaceMlKit(bitmap: Bitmap): FaceMarks? {
        val detector = faceDetector()
        try {
            val faces = Tasks.await(detector.process(InputImage.fromBitmap(bitmap, 0)), 30, TimeUnit.SECONDS)
            val face = faces.maxByOrNull { it.boundingBox.width().toLong() * it.boundingBox.height() } ?: return null
            fun centre(points: List<android.graphics.PointF>?) =
                points?.takeIf { it.isNotEmpty() }?.let { p -> android.graphics.PointF(p.map { it.x }.average().toFloat(), p.map { it.y }.average().toFloat()) }
            val left = face.getLandmark(FaceLandmark.LEFT_EYE)?.position ?: centre(face.getContour(FaceContour.LEFT_EYE)?.points) ?: return null
            val right = face.getLandmark(FaceLandmark.RIGHT_EYE)?.position ?: centre(face.getContour(FaceContour.RIGHT_EYE)?.points) ?: return null
            val chin = face.getContour(FaceContour.FACE)?.points?.maxOfOrNull { it.y } ?: face.boundingBox.bottom.toFloat()
            return FaceMarks(
                eyeX = (left.x + right.x) / 2.0, eyeY = (left.y + right.y) / 2.0,
                rY = right.y.toDouble(), lY = left.y.toDouble(), chinY = chin.toDouble()
            )
        } finally {
            detector.close()
        }
    }

    /**
     * android.media.FaceDetector: the point between the eyes and their distance. The chin is put
     * two eye-distances below the eyes (eyes to chin is about 2× the distance between the pupils).
     */
    private fun findFaceAndroid(bitmap: Bitmap): FaceMarks? {
        val w = bitmap.width and 1.inv()
        if (w < 2 || bitmap.height < 2) return null
        val rgb = Bitmap.createBitmap(w, bitmap.height, Bitmap.Config.RGB_565)
        Canvas(rgb).apply {
            drawColor(Color.WHITE)
            drawBitmap(bitmap, 0f, 0f, null)
        }
        try {
            val found = arrayOfNulls<android.media.FaceDetector.Face>(4)
            val n = android.media.FaceDetector(w, bitmap.height, found.size).findFaces(rgb, found)
            val face = found.take(n).filterNotNull().maxByOrNull { it.eyesDistance() } ?: return null
            val mid = android.graphics.PointF()
            face.getMidPoint(mid)
            val eyes = face.eyesDistance().toDouble()
            return FaceMarks(mid.x.toDouble(), mid.y.toDouble(), mid.y.toDouble(), mid.y.toDouble(), mid.y + eyes * 2.0)
        } finally {
            rgb.recycle()
        }
    }

    // ---- Background

    /**
     * "Remove background" (removeBgAI()): ML Kit's subject matte (the person), its steps
     * rounded with a blur of max(2, long side / 200) px over edge-padded pixels, then SnapForge's
     * smoothstep and edge clean-up (Matte.apply). Null when no person is found or the model can't run.
     */
    fun removeBackgroundAI(photo: PassportImage): PassportImage? {
        val mask = runCatching { personMask(photo) }
            .onFailure { Log.w(TAG, "passport: selfie segmentation failed", it) }
            .getOrNull() ?: return null
        if (mask.none { (it.toInt() and 255) > 128 }) return null // nobody in the photo
        val blurred = Matte.blur(mask, photo.width, photo.height, Matte.blurRadius(photo.width, photo.height).toDouble())
        val d = photo.pixels.copyOf()
        Matte.apply(d, blurred, photo.width, photo.height)
        return PassportImage.of(d, photo.width, photo.height)
    }

    /** The person matte, 0-255 per photo pixel (ML Kit gives it at the photo's size). */
    private fun personMask(photo: PassportImage): ByteArray? {
        val segmenter = personSegmenter()
        try {
            val result = Tasks.await(segmenter.process(InputImage.fromBitmap(photo.bitmap, 0)), 60, TimeUnit.SECONDS)
            val floats = result.foregroundConfidenceMask ?: return null
            floats.rewind()
            val n = photo.width * photo.height
            if (floats.remaining() < n) return null
            return ByteArray(n) { min(255, max(0, (floats.get(it) * 255).roundToInt())).toByte() }
        } finally {
            segmenter.close()
        }
    }

    /** The fallback when no person is found (removeBgLocal()), with the Edge sensitivity value. */
    fun removeBackgroundFlood(photo: PassportImage, tolerance: Int): PassportImage {
        val d = photo.pixels.copyOf()
        FloodFill.remove(d, photo.width, photo.height, tolerance)
        return PassportImage.of(d, photo.width, photo.height)
    }

    // ---- Lighting

    fun lit(photo: PassportImage, lighting: Lighting): PassportImage {
        if (!lighting.isOn) return photo
        val d = photo.pixels.copyOf()
        lighting.apply(d)
        return PassportImage.of(d, photo.width, photo.height)
    }

    // ---- Drawing

    /**
     * The frame as SnapForge paints it at any size (renderComposite()): the background colour, then
     * the photo, everything scaled by width / frame width.
     */
    fun composite(image: Bitmap, fit: PhotoFit, frame: SizeD, color: PassportColor, width: Int, height: Int): Bitmap {
        val out = Bitmap.createBitmap(max(1, width), max(1, height), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(0xFF000000.toInt() or color.rgb)
        val f = width / frame.width
        drawScaled(canvas, image, fit.offX * f, fit.offY * f, fit.scale * f)
        return out
    }

    /**
     * Draws [image] at [scale] with its top-left at ([x], [y]). Shrinking by more than half is done
     * in halving steps first, so the photo stays smooth (Core Graphics' high-quality interpolation).
     */
    private fun drawScaled(canvas: Canvas, image: Bitmap, x: Double, y: Double, scale: Double) {
        val targetW = image.width * scale
        val targetH = image.height * scale
        var src = image
        while (src.width / 2 >= targetW && src.height / 2 >= targetH && src.width >= 4 && src.height >= 4) {
            val half = Bitmap.createScaledBitmap(src, src.width / 2, src.height / 2, true)
            if (src !== image) src.recycle()
            src = half
        }
        val dst = RectF(x.toFloat(), y.toFloat(), (x + targetW).toFloat(), (y + targetH).toFloat())
        canvas.drawBitmap(src, null, dst, filter())
        if (src !== image) src.recycle()
    }

    /**
     * The photo check's measurements, taken on the frame as shown, leaving the head out of the
     * wall's sample once the face has been found.
     */
    fun stats(image: Bitmap, fit: PhotoFit, frame: SizeD, color: PassportColor, face: FaceMarks?): PhotoStats? {
        val w = Math.rint(frame.width).toInt()
        val h = Math.rint(frame.height).toInt()
        val shot = composite(image, fit, frame, color, w, h)
        val d = straightRGBA(shot)
        shot.recycle()
        // The composite is drawn at the frame's size, so frame pixels are its pixels.
        return PhotoStats.measure(d, w, h, face?.let { PhotoStats.headArea(it, fit) })
    }

    /**
     * "Download print sheet" (composeSheet()): the photos on white, each with a dark 2.5 px border
     * to cut along.
     */
    fun printSheet(photo: Bitmap, cell: SizeD): Pair<Bitmap, SheetPlan> {
        val (layout, plan) = SheetLayout.printSheet(cell)
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
            color = Color.argb(jsRound(0.95 * 255), 30, 30, 30)
        }
        val image = sheet(layout) { c, o ->
            c.drawBitmap(photo, null, RectF(o.x.toFloat(), o.y.toFloat(), (o.x + cell.width).toFloat(), (o.y + cell.height).toFloat()), filter())
            c.drawRect((o.x + 1).toFloat(), (o.y + 1).toFloat(), (o.x + cell.width - 1).toFloat(), (o.y + cell.height - 1).toFloat(), border)
        }
        return image to plan
    }

    /** "Sheet with cut marks" (composeEnhancedSheet()): corner marks and a faint cut line. */
    fun cutMarksSheet(photo: Bitmap, cell: SizeD): Bitmap {
        val layout = SheetLayout.cutMarksSheet(cell)
        val t = layout.markLength.toFloat()
        val pw = cell.width.toFloat()
        val ph = cell.height.toFloat()
        val marks = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.5f
            color = Color.argb(jsRound(0.65 * 255), 0, 0, 0)
        }
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 0.5f
            color = Color.argb(jsRound(0.5 * 255), 180, 180, 180)
        }
        return sheet(layout) { c, o ->
            val x = o.x.toFloat()
            val y = o.y.toFloat()
            c.drawBitmap(photo, null, RectF(x, y, x + pw, y + ph), filter())
            for (corner in listOf(
                listOf(x to y + t, x to y, x + t to y),
                listOf(x + pw - t to y, x + pw to y, x + pw to y + t),
                listOf(x to y + ph - t, x to y + ph, x + t to y + ph),
                listOf(x + pw - t to y + ph, x + pw to y + ph, x + pw to y + ph - t)
            )) {
                c.drawPath(Path().apply {
                    moveTo(corner[0].first, corner[0].second)
                    lineTo(corner[1].first, corner[1].second)
                    lineTo(corner[2].first, corner[2].second)
                }, marks)
            }
            c.drawRect(x + 0.5f, y + 0.5f, x + pw - 0.5f, y + ph - 0.5f, line)
        }
    }

    // A new Paint each time: these run on several threads at once.
    private fun filter() = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    private fun sheet(layout: SheetLayout, draw: (Canvas, PointD) -> Unit): Bitmap {
        val out = Bitmap.createBitmap(layout.size.width.toInt(), layout.size.height.toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(Color.WHITE)
        for (o in layout.origins) draw(c, o)
        return out
    }

    // ---- Files

    /**
     * A JPEG the way exportJpeg() makes it: quality 0.92, lowered by 0.08 while over [maxKb], the
     * DPI in the header, padded to [minKb].
     */
    fun jpeg(image: Bitmap, dpi: Int, minKb: Int? = null, maxKb: Int? = null): ByteArray =
        JpegFile.export(dpi, minKb, maxKb) { q -> encodeJpeg(image, q) }

    private fun encodeJpeg(image: Bitmap, quality: Double): ByteArray {
        val out = ByteArrayOutputStream()
        image.compress(Bitmap.CompressFormat.JPEG, min(100, max(0, jsRound(quality * 100))), out)
        return out.toByteArray()
    }

    /**
     * "Photo as PDF": one page the photo's print size (pixels / DPI, to the nearest point), the
     * photo as a 0.95 JPEG.
     */
    fun pdf(photo: Bitmap, preset: PassportPreset): ByteArray {
        val (pageW, pageH) = pdfPage(preset)
        val jpeg = encodeJpeg(photo, 0.95)
        val picture = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: photo
        val doc = PdfDocument()
        try {
            val page = doc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, 1).create())
            page.canvas.drawBitmap(picture, null, RectF(0f, 0f, pageW.toFloat(), pageH.toFloat()), filter())
            doc.finishPage(page)
            return ByteArrayOutputStream().also { doc.writeTo(it) }.toByteArray()
        } finally {
            doc.close()
            if (picture !== photo) picture.recycle()
        }
    }

    /** The PDF page in points: the digital size at its DPI (PdfDocument takes whole points). */
    fun pdfPage(preset: PassportPreset): Pair<Int, Int> =
        max(1, jsRound(preset.w.toDouble() / preset.dpi * 72)) to max(1, jsRound(preset.h.toDouble() / preset.dpi * 72))

    // ---- Pixels

    /** Straight RGBA8, rows top to bottom. */
    fun straightRGBA(bitmap: Bitmap): ByteArray {
        val w = bitmap.width
        val h = bitmap.height
        val out = ByteArray(w * h * 4)
        val row = IntArray(w)
        var o = 0
        for (y in 0 until h) {
            // getPixels gives un-premultiplied ARGB in sRGB.
            bitmap.getPixels(row, 0, w, 0, y, w, 1)
            for (px in row) {
                out[o++] = (px shr 16).toByte()
                out[o++] = (px shr 8).toByte()
                out[o++] = px.toByte()
                out[o++] = (px ushr 24).toByte()
            }
        }
        return out
    }

    /** A bitmap from straight RGBA8 (Android premultiplies it). */
    fun bitmap(px: ByteArray, width: Int, height: Int): Bitmap {
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        out.setHasAlpha(true)
        val row = IntArray(width)
        var i = 0
        for (y in 0 until height) {
            for (x in 0 until width) {
                row[x] = ((px[i + 3].toInt() and 255) shl 24) or ((px[i].toInt() and 255) shl 16) or
                    ((px[i + 1].toInt() and 255) shl 8) or (px[i + 2].toInt() and 255)
                i += 4
            }
            out.setPixels(row, 0, width, 0, y, width, 1)
        }
        return out
    }
}
