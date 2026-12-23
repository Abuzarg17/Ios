package app.printjet.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.printjet.Marker
import app.printjet.Markers

/** The marker's colours as they should be drawn: black ink shows light grey on a dark surface. */
@Composable
private fun inkColors(m: Marker): List<Color> {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.3f
    return m.argb.map { Color(it) }.map { c ->
        if (dark && c.luminance() < 0.05f) MaterialTheme.colorScheme.onSurfaceVariant else c
    }
}

/** What the level says in words: "64%", "Low · 7%", "Some left", "Unknown". */
fun levelText(m: Marker): String = when {
    m.level == null && m.someLeft -> "Some left"
    m.level == null -> "Unknown"
    m.isEmpty -> "Empty"
    m.isLow -> "Low · ${m.level}%"
    else -> "${m.level}%"
}

/** A fill of one colour, or side-by-side stripes for a tri-colour cartridge. */
@Composable
private fun InkFill(colors: List<Color>, modifier: Modifier, vertical: Boolean) {
    if (colors.size == 1) {
        Box(modifier.background(colors[0]))
    } else if (vertical) {
        Row(modifier) { colors.forEach { Box(Modifier.weight(1f).fillMaxHeight().background(it)) } }
    } else {
        Column(modifier) { colors.forEach { Box(Modifier.weight(1f).fillMaxWidth().background(it)) } }
    }
}

/**
 * "Ink levels" in the printer details sheet: one row per supply with a bar and its level. [note]
 * replaces the line under them, for ink-tank printers ([app.printjet.InkTanks.note]).
 */
@Composable
fun InkLevelsPanel(markers: List<Marker>, note: String? = null) {
    val toner = markers.filter { it.isColorant }.let { c -> c.isNotEmpty() && c.all { it.isToner } }
    Text(
        if (toner) "Toner levels" else "Ink levels",
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 16.dp, bottom = 8.dp)
    )
    Panel {
        markers.forEachIndexed { i, m ->
            if (i > 0) RowDivider()
            InkRow(m)
        }
    }
    Text(
        note ?: "As reported by the printer. Levels are estimates.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 6.dp, start = 4.dp)
    )
}

@Composable
private fun InkRow(m: Marker) {
    val s = LocalStatusColors.current
    val warn = m.isLow || m.isEmpty
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically
    ) {
        Swatch(inkColors(m), 12.dp)
        Spacer(Modifier.width(10.dp))
        Text(
            m.label,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.width(112.dp)
        )
        LevelBar(m, Modifier.weight(1f).height(8.dp))
        Spacer(Modifier.width(12.dp))
        Text(
            levelText(m),
            style = MaterialTheme.typography.labelMedium,
            color = if (warn) s.warn else MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.End,
            modifier = Modifier.width(64.dp)
        )
    }
}

@Composable
private fun Swatch(colors: List<Color>, size: Dp) {
    InkFill(colors, Modifier.size(size).clip(CircleShape), vertical = true)
}

/** A horizontal track filled to the level; a dashed-looking half fill when only "some left" is known. */
@Composable
private fun LevelBar(m: Marker, modifier: Modifier) {
    val fraction = when {
        m.level != null -> m.level / 100f
        m.someLeft -> 1f
        else -> 0f
    }
    Box(
        modifier
            .clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
    ) {
        if (fraction > 0f) {
            InkFill(
                inkColors(m).map { if (m.level == null) it.copy(alpha = 0.35f) else it },
                Modifier.fillMaxHeight().fillMaxWidth(fraction.coerceIn(0.03f, 1f)).clip(RoundedCornerShape(50)),
                vertical = false
            )
        }
    }
}

/**
 * Small upright cartridges for the Home printer card, like the ones in HP Smart: one per ink
 * or toner, filled to its level.
 */
@Composable
fun InkGlance(markers: List<Marker>, modifier: Modifier = Modifier) {
    val shown = Markers.glance(markers)
    if (shown.isEmpty()) return
    val description = shown.joinToString(", ") { "${it.label} ${levelText(it)}" }
    Row(
        modifier.semantics { contentDescription = description },
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        shown.take(6).forEach { m ->
            val fraction = m.level?.let { it / 100f } ?: if (m.someLeft) 1f else 0f
            val colors = inkColors(m).map { if (m.level == null) it.copy(alpha = 0.35f) else it }
            Box(
                Modifier
                    .size(width = 8.dp, height = 18.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(2.dp)),
                contentAlignment = Alignment.BottomCenter
            ) {
                if (fraction > 0f) {
                    InkFill(colors, Modifier.fillMaxWidth().fillMaxHeight(fraction.coerceIn(0.08f, 1f)), vertical = true)
                }
            }
        }
        // One cartridge alone doesn't say what it is: name it ("Black toner 64%").
        shown.singleOrNull()?.let { m ->
            Text(
                "${m.label} ${levelText(m)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp).align(Alignment.CenterVertically)
            )
        }
    }
}
