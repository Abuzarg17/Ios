package app.printjet.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import app.printjet.Accent
import java.util.EnumMap
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Colour maths for the accent schemes.
 *
 * A colour is asked for by hue, chroma and tone. Tone is CIE L* (Material's "tone"): it fixes
 * the relative luminance, so WCAG contrast between two tones is the same whatever their hues.
 * Hue and chroma are OKLCH (Björn Ottosson's Oklab), which keeps a hue looking like itself from
 * light to dark (CIELAB's blues drift to purple). When the chroma asked for doesn't fit in sRGB
 * at that tone, the most that fits is used: the tone, and so the contrast, never gives way.
 */
internal object Tones {

    /** The sRGB colour of [tone] (0-100) at OKLCH [hueDeg] with [chroma], or the most chroma that fits. */
    fun color(hueDeg: Double, chroma: Double, tone: Double): Color {
        if (tone >= 100.0) return Color.White
        if (tone <= 0.0) return Color.Black
        val y = yFromLstar(tone)
        val h = Math.toRadians(hueDeg)
        val ca = cos(h)
        val sa = sin(h)
        var best = solve(0.0, ca, sa, y)
        val full = solve(chroma, ca, sa, y)
        if (fits(full, y)) {
            best = full
        } else {
            var lo = 0.0
            var hi = chroma
            repeat(24) {
                val mid = (lo + hi) / 2
                val rgb = solve(mid, ca, sa, y)
                if (fits(rgb, y)) {
                    lo = mid
                    best = rgb
                } else {
                    hi = mid
                }
            }
        }
        return Color(encode(best[0]), encode(best[1]), encode(best[2]))
    }

    /** OKLCH lightness, chroma and hue (degrees) of [c]. */
    fun oklch(c: Color): DoubleArray {
        val r = decode(c.red)
        val g = decode(c.green)
        val b = decode(c.blue)
        val l = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
        val m = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
        val s = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
        val okL = 0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s
        val okA = 1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s
        val okB = 0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s
        val hue = Math.toDegrees(atan2(okB, okA)).let { if (it < 0) it + 360 else it }
        return doubleArrayOf(okL, hypot(okA, okB), hue)
    }

    /** WCAG 2 relative luminance. */
    fun luminance(c: Color): Double = 0.2126 * decode(c.red) + 0.7152 * decode(c.green) + 0.0722 * decode(c.blue)

    /** WCAG 2 contrast ratio, 1 to 21. */
    fun contrast(a: Color, b: Color): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    /** CIE L* (tone) of [c]. */
    fun tone(c: Color): Double = lstarFromY(luminance(c))

    fun yFromLstar(l: Double): Double = if (l > 8.0) ((l + 16.0) / 116.0).pow(3) else l / (24389.0 / 27.0)

    fun lstarFromY(y: Double): Double = if (y > 216.0 / 24389.0) 116.0 * cbrt(y) - 16.0 else y * (24389.0 / 27.0)

    /** Linear sRGB at chroma [c] along (ca, sa) whose luminance is [y]: Oklab L by bisection. */
    private fun solve(c: Double, ca: Double, sa: Double, y: Double): DoubleArray {
        val a = c * ca
        val b = c * sa
        var lo = 0.0
        var hi = 1.0
        repeat(36) {
            val mid = (lo + hi) / 2
            if (lum(linear(mid, a, b)) < y) lo = mid else hi = mid
        }
        return linear((lo + hi) / 2, a, b)
    }

    /** In the sRGB gamut, and really at the luminance asked for (not stopped at Oklab L = 1). */
    private fun fits(rgb: DoubleArray, y: Double): Boolean =
        rgb.all { it >= -1e-7 && it <= 1 + 1e-7 } && abs(lum(rgb) - y) < 1e-5

    private fun lum(rgb: DoubleArray) = 0.2126 * rgb[0] + 0.7152 * rgb[1] + 0.0722 * rgb[2]

    private fun linear(okL: Double, a: Double, b: Double): DoubleArray {
        val l = (okL + 0.3963377774 * a + 0.2158037573 * b).let { it * it * it }
        val m = (okL - 0.1055613458 * a - 0.0638541728 * b).let { it * it * it }
        val s = (okL - 0.0894841775 * a - 1.2914855480 * b).let { it * it * it }
        return doubleArrayOf(
            4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s,
            -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s,
            -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s
        )
    }

    private fun decode(v: Float): Double {
        val c = v.toDouble()
        return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    private fun encode(v: Double): Float {
        val c = v.coerceIn(0.0, 1.0)
        return (if (c <= 0.0031308) c * 12.92 else 1.055 * c.pow(1 / 2.4) - 0.055).toFloat()
    }
}

/**
 * Light and dark schemes for each accent. Blue is PrintJet's hand-tuned scheme (Theme.kt). The
 * others take it and replace the accent roles with the seed's hue at the same tones as Blue's:
 *
 * | role                          | light          | dark          |
 * |-------------------------------|----------------|---------------|
 * | primary / onPrimary           | 42 / white     | 80 / 20       |
 * | primaryContainer / on…        | 91 / 11        | 27 / 91       |
 * | secondary(Container) / on…    | 40, 90 / 10    | 80, 30 / 20, 90 (little chroma) |
 * | tertiary: hue + 50°           | as secondary   | as secondary  |
 * | inversePrimary                | 80             | 40            |
 *
 * Greys (backgrounds, cards, text, lines), error red and the status colours are shared by every
 * accent, so photos, ink colours and the Ready / Needs attention pills look the same, and the
 * launch screen's background (window_light and window_dark in res/values/colors.xml) always
 * matches. Built on first use and kept.
 */
internal object AccentSchemes {
    private val light = EnumMap<Accent, ColorScheme>(Accent::class.java)
    private val dark = EnumMap<Accent, ColorScheme>(Accent::class.java)
    private val primaries = HashMap<Pair<Accent, Boolean>, Pair<Color, Color>>()

    fun of(accent: Accent, darkTheme: Boolean): ColorScheme = if (darkTheme) dark(accent) else light(accent)

    @Synchronized
    fun light(accent: Accent): ColorScheme = light.getOrPut(accent) { if (accent == Accent.BLUE) BlueLight else build(accent, false) }

    @Synchronized
    fun dark(accent: Accent): ColorScheme = dark.getOrPut(accent) { if (accent == Accent.BLUE) BlueDark else build(accent, true) }

    /**
     * Only [accent]'s primary and onPrimary, light or dark: for the swatches in Settings and the
     * logo, without building seven whole schemes. The same colours as in the scheme.
     */
    @Synchronized
    fun primary(accent: Accent, darkTheme: Boolean): Pair<Color, Color> = primaries.getOrPut(accent to darkTheme) {
        if (accent == Accent.BLUE) (if (darkTheme) BlueDark else BlueLight).let { it.primary to it.onPrimary }
        else Seed(accent).let { it.primary(darkTheme) to it.onPrimary(darkTheme) }
    }

    /** The accent at full strength (the light theme's primary): the logo, in light and dark. */
    fun brand(accent: Accent): Color = primary(accent, darkTheme = false).first

    /** [accent]'s hue and chroma, and its colours at a tone. */
    private class Seed(private val accent: Accent) {
        private val chroma: Double
        private val hue: Double

        init {
            val (_, c, h) = Tones.oklch(Color(accent.seed))
            chroma = c
            hue = h
        }

        fun p(tone: Double, cap: Double = chroma) = Tones.color(hue, min(chroma, cap), tone)
        fun s(tone: Double) = Tones.color(hue, min(chroma, 0.032), tone)
        fun t(tone: Double) = Tones.color((hue + 50) % 360, min(chroma, 0.06), tone)
        fun primary(darkTheme: Boolean) = if (darkTheme) p(80.0, 0.085) else p(accent.lightTone)
        fun onPrimary(darkTheme: Boolean) = if (darkTheme) p(20.0, 0.14) else Color.White
    }

    private fun build(accent: Accent, darkTheme: Boolean): ColorScheme {
        val seed = Seed(accent)
        val primary = seed.primary(darkTheme)
        val onPrimary = seed.onPrimary(darkTheme)
        return with(seed) {
            if (!darkTheme) {
                BlueLight.copy(
                    primary = primary, onPrimary = onPrimary,
                    primaryContainer = p(91.0, 0.045), onPrimaryContainer = p(11.0, 0.11),
                    inversePrimary = p(80.0, 0.085), surfaceTint = primary,
                    secondary = s(40.0), onSecondary = Color.White,
                    secondaryContainer = s(90.0), onSecondaryContainer = s(10.0),
                    tertiary = t(40.0), onTertiary = Color.White,
                    tertiaryContainer = t(90.0), onTertiaryContainer = t(10.0)
                )
            } else {
                BlueDark.copy(
                    primary = primary, onPrimary = onPrimary,
                    primaryContainer = p(27.0, 0.11), onPrimaryContainer = p(91.0, 0.045),
                    inversePrimary = p(40.0), surfaceTint = primary,
                    secondary = s(80.0), onSecondary = s(20.0),
                    secondaryContainer = s(30.0), onSecondaryContainer = s(90.0),
                    tertiary = t(80.0), onTertiary = t(20.0),
                    tertiaryContainer = t(30.0), onTertiaryContainer = t(90.0)
                )
            }
        }
    }
}

