// Writes sample PWG and Apple raster files with the Android app's own encoder
// (printjet/app/.../Raster.kt), for run.sh to compare byte for byte with the Swift port.
// The pages match samplePages() in main.swift.
import app.printjet.Raster
import app.printjet.RasterPage
import app.printjet.RasterSheet
import java.io.File
import java.util.Random

fun samplePage(p: Int, color: Boolean): RasterPage {
    val w = 301
    val h = 401
    val bpp = if (color) 3 else 1
    return RasterPage(w, h, 72, color) { y, into ->
        val rnd = Random((p * 10_000 + y).toLong())
        for (x in 0 until w) {
            for (k in 0 until bpp) {
                into[x * bpp + k] = when {
                    y < 120 -> 255
                    y < 200 -> if ((x / 37 + k + p) % 2 == 0) 0 else 200
                    y < 300 -> rnd.nextInt(256)
                    else -> (x * 255 / w + k * 60 + p * 30) and 0xff
                }.toByte()
            }
        }
    }
}

/// More than 256 equal rows (the repeat limit), odd widths, and runs at the 128 limit.
fun edgePage(color: Boolean): RasterPage {
    val w = 389
    val bpp = if (color) 3 else 1
    return RasterPage(w, 700, 150, color) { y, into ->
        for (x in 0 until w) for (k in 0 until bpp) {
            into[x * bpp + k] = when {
                y < 600 -> if (x < 128) 10 else if (x < 257) 20 else (x and 1) * 255
                else -> ((x * 7 + y * 13 + k) % 5) * 60
            }.toByte()
        }
    }
}

fun main(args: Array<String>) {
    val dir = File(args[0]).apply { mkdirs() }
    for (color in listOf(true, false)) {
        val pages = listOf(samplePage(0, color), samplePage(1, color), edgePage(color))
        val tag = if (color) "rgb" else "gray"
        for ((sheet, name) in listOf(
            RasterSheet(288, 432, "na_index-4x6_4x6in") to "simplex",
            RasterSheet(595, 842, "iso_a4_210x297mm", duplex = true, tumble = true) to "tumble",
        )) {
            File(dir, "$tag-$name.pwg").outputStream().use { Raster.writePwg(it, sheet, pages) }
            File(dir, "$tag-$name.urf").outputStream().use { Raster.writeUrf(it, sheet, pages) }
        }
    }
}
