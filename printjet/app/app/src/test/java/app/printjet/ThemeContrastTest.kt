package app.printjet

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import app.printjet.ui.AccentSchemes
import app.printjet.ui.Tones
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WCAG 2 contrast of the colours the app really draws with, for every accent, light and dark:
 * 4.5:1 for text, 3:1 for icons, large text and controls (WCAG 1.4.3 and 1.4.11).
 */
class ThemeContrastTest {

    private class Check(val what: String, val min: Double, val fg: (ColorScheme) -> Color, val bg: (ColorScheme) -> Color)

    private val checks = listOf(
        Check("text on primary buttons", 4.5, { it.onPrimary }, { it.primary }),
        Check("primary text on background", 4.5, { it.primary }, { it.background }),
        Check("primary text on surface", 4.5, { it.primary }, { it.surface }),
        Check("primary text on cards and sheets", 4.5, { it.primary }, { it.surfaceContainerLow }),
        Check("primary text on menus", 4.5, { it.primary }, { it.surfaceContainer }),
        Check("primary text on dialogs", 4.5, { it.primary }, { it.surfaceContainerHigh }),
        Check("\"Printing\" pill", 4.5, { it.primary }, { it.primaryContainer }),
        Check("badges and number circles", 4.5, { it.onPrimaryContainer }, { it.primaryContainer }),
        Check("tonal buttons, tab and segment highlight", 4.5, { it.onSecondaryContainer }, { it.secondaryContainer }),
        Check("text on secondary", 4.5, { it.onSecondary }, { it.secondary }),
        Check("text on tertiary", 4.5, { it.onTertiary }, { it.tertiary }),
        Check("text on tertiary container", 4.5, { it.onTertiaryContainer }, { it.tertiaryContainer }),
        Check("snackbar action", 4.5, { it.inversePrimary }, { it.inverseSurface }),
        Check("primary icons on the top bar", 3.0, { it.primary }, { it.surfaceContainerHighest }),
        Check("progress bar on its track", 3.0, { it.primary }, { it.secondaryContainer }),
        Check("ticks and switch thumbs on primary", 3.0, { it.onPrimary }, { it.primary })
    )

    private fun scheme(accent: Accent, dark: Boolean) = AccentSchemes.of(accent, dark)

    @Test
    fun everyAccentMeetsWcagInLightAndDark() {
        val failures = mutableListOf<String>()
        val table = StringBuilder("accent    mode   ").append(checks.joinToString(" ") { "%5s".format(checks.indexOf(it) + 1) }).append('\n')
        for (accent in Accent.entries) for (dark in listOf(false, true)) {
            val s = scheme(accent, dark)
            table.append("%-9s %-6s ".format(accent.label, if (dark) "dark" else "light"))
            for (c in checks) {
                val ratio = Tones.contrast(c.fg(s), c.bg(s))
                table.append("%5.2f ".format(ratio))
                if (ratio < c.min) failures += "${accent.label} ${if (dark) "dark" else "light"}: ${c.what} is %.2f:1, needs %.1f:1".format(ratio, c.min)
            }
            table.append('\n')
        }
        println(checks.mapIndexed { i, c -> "${i + 1}: ${c.what} (≥ ${c.min})" }.joinToString("\n"))
        println(table)
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    /** The logo's white printer on the accent, in light and dark. */
    @Test
    fun logoIsReadableOnEveryAccent() {
        for (accent in Accent.entries) {
            val ratio = Tones.contrast(Color.White, AccentSchemes.brand(accent))
            assertTrue("${accent.label} logo %.2f".format(ratio), ratio >= 4.5)
        }
    }

    /** Blue is the brand blue from before, unchanged, so the default look stays as it was. */
    @Test
    fun blueIsTheBrandBlue() {
        assertEquals(Color(0xFF1F5EDC), AccentSchemes.light(Accent.BLUE).primary)
        assertEquals(Color(0xFFB0C6FF), AccentSchemes.dark(Accent.BLUE).primary)
        assertEquals(Color(0xFFDCE6FF), AccentSchemes.light(Accent.BLUE).primaryContainer)
        assertEquals(Color(0xFF1F5EDC), AccentSchemes.brand(Accent.BLUE))
    }

    /** The swatches and the logo skip building whole schemes; they must not differ from them. */
    @Test
    fun swatchColoursAreTheSchemesOwn() {
        for (accent in Accent.entries) for (dark in listOf(false, true)) {
            val scheme = AccentSchemes.of(accent, dark)
            assertEquals("$accent dark=$dark", scheme.primary to scheme.onPrimary, AccentSchemes.primary(accent, dark))
        }
        for (accent in Accent.entries) assertEquals(AccentSchemes.light(accent).primary, AccentSchemes.brand(accent))
    }

    /** Each accent looks like its name: the hue of the seed, and distinct from the others. */
    @Test
    fun accentsKeepTheirSeedHue() {
        for (accent in Accent.entries.filter { it != Accent.GRAPHITE }) {
            val seed = Tones.oklch(Color(accent.seed))[2]
            for (dark in listOf(false, true)) {
                val s = scheme(accent, dark)
                for ((role, c) in listOf("primary" to s.primary, "primaryContainer" to s.primaryContainer, "secondaryContainer" to s.secondaryContainer)) {
                    val hue = Tones.oklch(c)[2]
                    val off = Math.abs(((hue - seed + 540) % 360) - 180)
                    assertTrue("${accent.label} ${if (dark) "dark" else "light"} $role hue $hue vs seed $seed", off < 12)
                }
            }
        }
        val lights = Accent.entries.map { scheme(it, false).primary }
        assertEquals("every accent has its own colour", lights.size, lights.toSet().size)
        // Graphite stays grey.
        assertTrue(Tones.oklch(scheme(Accent.GRAPHITE, false).primary)[1] < 0.02)
    }

    /** Backgrounds, text greys, error red and lines are the same whatever the accent. */
    @Test
    fun greysAndErrorsAreSharedByEveryAccent() {
        for (dark in listOf(false, true)) {
            val blue = scheme(Accent.BLUE, dark)
            for (accent in Accent.entries) {
                val s = scheme(accent, dark)
                assertEquals(blue.background, s.background)
                assertEquals(blue.surfaceContainerLow, s.surfaceContainerLow)
                assertEquals(blue.onSurface, s.onSurface)
                assertEquals(blue.onSurfaceVariant, s.onSurfaceVariant)
                assertEquals(blue.outlineVariant, s.outlineVariant)
                assertEquals(blue.error, s.error)
                assertEquals(blue.errorContainer, s.errorContainer)
            }
        }
        // And the launch screen (res/values/colors.xml) is drawn in the same background.
        assertEquals(Color(0xFFF6F7FA), scheme(Accent.GREEN, false).background)
        assertEquals(Color(0xFF111318), scheme(Accent.GREEN, true).background)
    }

    /** The tone solver: exact lightness whatever the hue, chroma reduced only when it must be. */
    @Test
    fun toneSolverHitsTheToneAndStaysInGamut() {
        for (hue in 0 until 360 step 15) for (tone in listOf(5.0, 20.0, 42.0, 50.0, 80.0, 91.0, 98.0)) {
            val c = Tones.color(hue.toDouble(), 0.4, tone)
            assertEquals("hue $hue tone $tone", tone, Tones.tone(c), 0.6)
        }
        // A pale tone can't hold much chroma; a mid tone of the same hue keeps more.
        val pale = Tones.oklch(Tones.color(262.0, 0.2, 95.0))[1]
        val mid = Tones.oklch(Tones.color(262.0, 0.2, 45.0))[1]
        assertTrue("pale $pale mid $mid", pale < mid)
        assertEquals(Color.White, Tones.color(100.0, 0.1, 100.0))
        assertEquals(21.0, Tones.contrast(Color.White, Color.Black), 0.01)
    }
}
