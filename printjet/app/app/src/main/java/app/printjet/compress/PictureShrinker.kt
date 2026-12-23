package app.printjet.compress

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.util.Log
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.util.zip.DeflaterOutputStream

/**
 * Gives a picture fewer pixels and packs it as JPEG, one at a time and only if it gets smaller.
 * The values in it are taken and put back as they stand, whatever colours the PDF says they mean.
 */
internal object PictureShrinker {

    /** What a picture's values are: grey or red-green-blue, or numbers into a [palette] of these. */
    private class Colours(val parts: Int, val space: COSBase, val palette: ByteArray? = null)

    /** A picture as it goes back into the PDF. */
    private class Packed(val data: ByteArray, val filter: COSName, val space: COSBase, val parts: Int)

    /**
     * Shrinks a picture in a PDF to [scale] of its pixels each way. Left as they are: masks,
     * pictures with 1 bit for each dot (black and white scans are small already), CMYK and other
     * inks, JPEG 2000 and fax packing, and pictures where one colour stands for "nothing here".
     * What makes a picture see-through is a picture of its own beside it, and stays.
     */
    fun shrink(s: COSStream, scale: Float, quality: Int) {
        try {
            val w = s.getInt(COSName.WIDTH)
            val h = s.getInt(COSName.HEIGHT)
            if (w <= 0 || h <= 0 || s.getBoolean(COSName.IMAGE_MASK, false) || s.getInt(COSName.BITS_PER_COMPONENT) != 8) return
            if (s.getDictionaryObject(COSName.MASK) is COSArray) return
            if ((s.getDictionaryObject(COSName.SMASK) as? COSStream)?.containsKey(COSName.MATTE) == true) return
            val colours = coloursOf(s.getDictionaryObject(COSName.COLORSPACE)) ?: return
            val decode = s.getDictionaryObject(COSName.DECODE) as? COSArray
            if (decode != null && colours.palette != null) return

            val nw = (w * scale).toInt().coerceIn(1, w)
            val nh = (h * scale).toInt().coerceIn(1, h)
            val filters = when (val f = s.filters) {
                is COSArray -> f.toList().map { it as? COSName }
                else -> listOfNotNull(f as? COSName)
            }
            val jpeg = filters.lastOrNull() == COSName.DCT_DECODE
            if (!jpeg && filters.any { it !in PLAIN }) return
            val new = (if (jpeg) fromJpeg(s, colours, w, h, nw, nh, quality) else fromSamples(s, colours, w, h, nw, nh, quality)) ?: return
            // Packed again a picture always loses a little: not for next to nothing.
            if (new.data.size > s.length * 0.95) return

            s.createRawOutputStream().use { it.write(new.data) }
            s.setItem(COSName.FILTER, new.filter)
            s.removeItem(COSName.DECODE_PARMS)
            s.setInt(COSName.WIDTH, nw)
            s.setInt(COSName.HEIGHT, nh)
            s.setItem(COSName.COLORSPACE, new.space)
            if (decode != null && new.parts > colours.parts) {
                s.setItem(COSName.DECODE, COSArray().apply { repeat(new.parts) { decode.forEach(::add) } })
            }
        } catch (e: OutOfMemoryError) {
            Log.w("PrintJet", "picture too big, left as it is")
        } catch (e: Exception) {
            Log.w("PrintJet", "picture left as it is", e)
        }
    }

    /** Null for anything but grey, red-green-blue and a palette of these. */
    private fun coloursOf(space: COSBase?): Colours? {
        val list = space as? COSArray
        return when (space as? COSName ?: list?.getObject(0)) {
            COSName.DEVICEGRAY, COSName.CALGRAY -> Colours(1, space!!)
            COSName.DEVICERGB, COSName.CALRGB -> Colours(3, space!!)
            COSName.ICCBASED -> (list?.getObject(1) as? COSStream)?.getInt(COSName.N)?.takeIf { it == 1 || it == 3 }?.let { Colours(it, list) }
            COSName.INDEXED -> {
                val base = coloursOf(list?.getObject(1))?.takeIf { it.palette == null } ?: return null
                val table = when (val t = list?.getObject(3)) {
                    is COSString -> t.bytes
                    is COSStream -> t.createInputStream().use { it.readBytes() }
                    else -> return null
                }
                Colours(base.parts, base.space, table)
            }
            else -> null
        }
    }

    private fun fromJpeg(s: COSStream, colours: Colours, w: Int, h: Int, nw: Int, nh: Int, quality: Int): Packed? {
        if (colours.palette != null || s.getDictionaryObject(COSName.DECODE_PARMS).let { it is COSDictionary || it is COSArray && it.any { p -> p is COSDictionary } }) return null
        val jpeg = PDStream(s).createInputStream(listOf(COSName.DCT_DECODE.name)).use { it.readBytes() }
        val plain = Jpeg.of(jpeg)?.takeIf { it.parts == colours.parts && it.width == w && it.height == h } ?: return null
        val sample = BitmapFactory.Options().apply {
            inSampleSize = 1
            while (w / (inSampleSize * 2) >= nw && h / (inSampleSize * 2) >= nh) inSampleSize *= 2
        }
        val picture = BitmapFactory.decodeByteArray(plain.bytes, 0, plain.bytes.size, sample) ?: return null
        return Packed(picture.scaled(nw, nh).toJpeg(quality), COSName.DCT_DECODE, if (colours.parts == 3) colours.space else COSName.DEVICERGB, 3)
    }

    /** From a stream of plain values, a row at a time: the picture is never in memory in its full size. */
    private fun fromSamples(s: COSStream, colours: Colours, w: Int, h: Int, nw: Int, nh: Int, quality: Int): Packed {
        val pixels = s.createInputStream().use { averaged(it, w, h, colours.parts, colours.palette, nw, nh) }
        val picture = Bitmap.createBitmap(pixels, nw, nh, Bitmap.Config.ARGB_8888)
        val jpeg = Packed(picture.toJpeg(quality), COSName.DCT_DECODE, if (colours.parts == 3) colours.space else COSName.DEVICERGB, 3)
        if (colours.parts != 1) return jpeg
        // Clean grey pages, mostly white paper, can be smaller as they are, and sharper.
        val grey = ByteArrayOutputStream()
        val row = ByteArray(nw)
        DeflaterOutputStream(grey).use { out ->
            for (y in 0 until nh) {
                for (x in 0 until nw) row[x] = pixels[y * nw + x].toByte()
                out.write(row)
            }
        }
        return if (grey.size() < jpeg.data.size) Packed(grey.toByteArray(), COSName.FLATE_DECODE, colours.space, 1) else jpeg
    }

    /**
     * The picture in [nw] x [nh] pixels: each new pixel is the average of what it covers of the old
     * ones, parts of pixels counted as parts.
     */
    internal fun averaged(from: InputStream, w: Int, h: Int, parts: Int, palette: ByteArray?, nw: Int, nh: Int): IntArray {
        val out = IntArray(nw * nh)
        val bytes = ByteArray(w * if (palette != null) 1 else parts)
        var sums = FloatArray(nw * 3)
        var next = FloatArray(nw * 3)
        val row = FloatArray(nw * 3)
        for (y in 0 until h) {
            from.readFully(bytes)
            row.fill(0f)
            for (x in 0 until w) {
                val at = if (palette != null) (bytes[x].toInt() and 0xFF) * parts else x * parts
                val values = palette ?: bytes
                val left = x.toDouble() * nw / w
                val right = (x + 1.0) * nw / w
                val to = left.toInt()
                val over = (right - to - 1).coerceAtLeast(0.0).toFloat()
                val here = (right - left).toFloat() - over
                for (c in 0..2) {
                    val v = values.getOrElse(at + if (parts == 3) c else 0) { 0 }.toInt() and 0xFF
                    row[to * 3 + c] += v * here
                    if (over > 0 && to + 1 < nw) row[(to + 1) * 3 + c] += v * over
                }
            }
            val top = y.toDouble() * nh / h
            val bottom = (y + 1.0) * nh / h
            val to = top.toInt()
            val over = (bottom - to - 1).coerceAtLeast(0.0).toFloat()
            val here = (bottom - top).toFloat() - over
            for (i in row.indices) {
                sums[i] += row[i] * here
                next[i] += row[i] * over
            }
            if (bottom >= to + 1) {
                for (x in 0 until nw) {
                    fun v(c: Int) = (sums[x * 3 + c] + 0.5f).toInt().coerceIn(0, 255)
                    out[to * nw + x] = (0xFF shl 24) or (v(0) shl 16) or (v(1) shl 8) or v(2)
                }
                sums = next.also { next = sums }
                next.fill(0f)
            }
        }
        return out
    }

    private fun InputStream.readFully(into: ByteArray) {
        var at = 0
        while (at < into.size) {
            val n = read(into, at, into.size - at)
            if (n < 0) throw EOFException("the picture ends too early")
            at += n
        }
    }

    /**
     * Makes the picture of a scan's page smaller in bytes, not in pixels: it is drawn small, then
     * large again. Its EXIF turn stays. Left as it is if that fails or gains nothing.
     */
    fun shrinkPage(file: File, level: Level) {
        val part = File(file.path + ".part")
        try {
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, size)
            val w = size.outWidth
            val h = size.outHeight
            if (w <= 0 || h <= 0) return
            val picture = BitmapFactory.decodeFile(file.path) ?: return
            val small = picture.scaled((w * level.scale).toInt().coerceAtLeast(1), (h * level.scale).toInt().coerceAtLeast(1))
            part.writeBytes(small.scaled(w, h).toJpeg(level.jpeg))
            if (part.length() >= file.length() * 0.95) return
            val turn = ExifInterface(file.path).getAttribute(ExifInterface.TAG_ORIENTATION)
            if (turn != null && turn != "0" && turn != "1") ExifInterface(part.path).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, turn)
                saveAttributes()
            }
            part.renameTo(file)
        } catch (e: OutOfMemoryError) {
            Log.w("PrintJet", "page picture too big, left as it is")
        } catch (e: Exception) {
            Log.w("PrintJet", "page picture left as it is", e)
        } finally {
            part.delete()
        }
    }

    /** In this size; this one is gone afterwards. */
    private fun Bitmap.scaled(w: Int, h: Int): Bitmap =
        if (width == w && height == h) this else try { Bitmap.createScaledBitmap(this, w, h, true) } finally { recycle() }

    private fun Bitmap.toJpeg(quality: Int): ByteArray =
        try { ByteArrayOutputStream().also { compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray() } finally { recycle() }

    /** Packings that hold plain values. */
    private val PLAIN = setOf(
        COSName.FLATE_DECODE, COSName.FLATE_DECODE_ABBREVIATION, COSName.LZW_DECODE, COSName.LZW_DECODE_ABBREVIATION,
        COSName.RUN_LENGTH_DECODE, COSName.RUN_LENGTH_DECODE_ABBREVIATION, COSName.ASCII85_DECODE, COSName.ASCII_HEX_DECODE
    )
}

/** A JPEG without its colour profile: a PDF says itself what its colours are, and Android would apply this one. */
internal class Jpeg(val bytes: ByteArray, val width: Int, val height: Int, val parts: Int) {
    companion object {
        /** Null if it isn't one that can be read. */
        fun of(b: ByteArray): Jpeg? {
            fun at(i: Int) = b[i].toInt() and 0xFF
            fun two(i: Int) = (at(i) shl 8) or at(i + 1)
            if (b.size < 4 || two(0) != 0xFFD8) return null
            val out = ByteArrayOutputStream(b.size)
            out.write(b, 0, 2)
            var frame = 0
            var i = 2
            while (i + 4 <= b.size) {
                if (at(i) != 0xFF) return null
                val marker = at(i + 1)
                if (marker == 0xFF) { i++; continue }
                if (marker == 0xDA) {
                    out.write(b, i, b.size - i)
                    return if (frame == 0) null else Jpeg(out.toByteArray(), two(frame + 7), two(frame + 5), at(frame + 9))
                }
                val length = 2 + two(i + 2)
                if (i + length > b.size) return null
                if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) frame = i
                if (marker != 0xE2) out.write(b, i, length)
                i += length
            }
            return null
        }
    }
}
