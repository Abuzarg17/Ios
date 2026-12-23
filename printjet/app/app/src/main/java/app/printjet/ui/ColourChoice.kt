package app.printjet.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Colorize
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import app.printjet.markup.MarkupPrefs
import kotlin.math.roundToInt

/** The colours of a tool, with their names for TalkBack. */
internal enum class Palette(val colours: List<Pair<String, Int>>) {
    MARK_UP(listOf("Yellow" to 0xFFDDF145.toInt(), "Light blue" to 0xFF3DF1FF.toInt(), "Orange" to 0xFFFEA741.toInt(), "Blue" to 0xFF6278FF.toInt())),
    HIDE(listOf("White" to 0xFFFFFFFF.toInt(), "Black" to 0xFF000000.toInt())),
    TEXT(listOf("Black" to 0xFF000000.toInt(), "Dark blue" to 0xFF10269A.toInt(), "Red" to 0xFFCB160D.toInt())),
    SHAPE(listOf("Light grey" to 0xFFDFDFE4.toInt(), "Blue" to 0xFF19B4FF.toInt(), "Black" to 0xFF000000.toInt(), "Green" to 0xFF88E14C.toInt())),
    FORM(listOf("Black" to 0xFF000000.toInt(), "Dark blue" to 0xFF10269A.toInt(), "Red" to 0xFFCB160D.toInt(), "Green" to 0xFF5E9D33.toInt()))
}

/** Lets the user touch the page for the colour it has there; null where there is no page to touch. */
internal val LocalPipette = staticCompositionLocalOf<((onColor: (Int) -> Unit) -> Unit)?> { null }

/**
 * A line of colours to choose from, and one the user mixes, see-through too unless [solid]; the
 * last one stays in the line, by its [key]. With [none], there can also be no colour: null.
 * [mixed]: several objects have different ones.
 */
@Composable
internal fun ColourLine(
    label: String, palette: Palette, color: Int?, key: String, solid: Boolean = false, none: Boolean = false, mixed: Boolean = false, onColor: (Int?) -> Unit
) = Column(Modifier.fillMaxWidth()) {
    Text(label, style = MaterialTheme.typography.bodyMedium)
    Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) { ColourSwatches(label, palette, color, key, solid, none, mixed, onColor) }
}

/** The colours of a [ColourLine], for a row that has other things in it. */
@Composable
internal fun ColourSwatches(
    label: String, palette: Palette, color: Int?, key: String, solid: Boolean = false, none: Boolean = false, mixed: Boolean = false, onColor: (Int?) -> Unit
) {
    var mixing by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val prefs = remember { MarkupPrefs(context) }
    var own by remember(key) { mutableStateOf(prefs.own(key)) }
    val pipette = LocalPipette.current
    val cs = MaterialTheme.colorScheme
    fun mixed(c: Int) {
        own = c
        prefs.keepOwn(key, c)
        onColor(c)
    }
    val nothing = color == null && !mixed
    if (none) Box(
        Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.RadioButton) { onColor(null) }.semantics { contentDescription = "$label: none"; selected = nothing },
        contentAlignment = Alignment.Center
    ) {
        Icon(Icons.Outlined.Block, contentDescription = null, tint = if (nothing) cs.primary else cs.onSurfaceVariant, modifier = Modifier.size(30.dp))
    }
    for ((name, c) in palette.colours) Swatch("$label: $name", c, c == color) { onColor(c) }
    own?.takeIf { c -> palette.colours.none { it.second == c } }?.let { c -> Swatch("$label: own colour", c, c == color) { onColor(c) } }
    // One that something on the page has already.
    color?.takeIf { c -> c != own && palette.colours.none { it.second == c } }?.let { c -> Swatch("$label: present colour", c, true) {} }
    IconButton(onClick = { mixing = true }) { Icon(Icons.Outlined.Palette, contentDescription = "$label: mix a colour", tint = cs.onSurfaceVariant) }
    if (mixing) ColourDialog(
        color ?: own ?: palette.colours.first().second, solid, { mixing = false },
        onPick = pipette?.let { pick -> { mixing = false; pick(::mixed) } }
    ) { mixing = false; mixed(it) }
}

@Composable
private fun Swatch(name: String, color: Int, chosen: Boolean, onClick: () -> Unit) = Box(
    Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.RadioButton, onClick = onClick).semantics { contentDescription = name; selected = chosen },
    contentAlignment = Alignment.Center
) {
    val cs = MaterialTheme.colorScheme
    Box(
        Modifier.size(32.dp).clip(CircleShape).background(Color.White).background(Color(color)).border(1.dp, cs.outline, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        val light = Color(color).copy(alpha = 1f).luminance() > 0.35f || color ushr 24 < 128
        if (chosen) Icon(Icons.Outlined.Check, contentDescription = null, tint = if (light) Color.Black else Color.White, modifier = Modifier.size(20.dp))
    }
}

/** Mixes a colour; [solid] ones can't be see-through. [onPick] takes it from the page instead. */
@Composable
internal fun ColourDialog(color: Int, solid: Boolean, onDismiss: () -> Unit, onPick: (() -> Unit)? = null, onColor: (Int) -> Unit) {
    val hsv = remember { FloatArray(3).also { android.graphics.Color.colorToHSV(color, it) } }
    var hue by remember { mutableFloatStateOf(hsv[0]) }
    // From black or grey, the first slider should show a colour at once.
    var strong by remember { mutableFloatStateOf(if (hsv[1] < 0.05f) 0.8f else hsv[1]) }
    var bright by remember { mutableFloatStateOf(if (hsv[1] < 0.05f) 0.8f else hsv[2]) }
    var opacity by remember { mutableFloatStateOf(if (solid) 1f else (color ushr 24) / 255f) }
    val made = android.graphics.Color.HSVToColor((opacity * 255).roundToInt(), floatArrayOf(hue, strong, bright))
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Colour") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Box(Modifier.fillMaxWidth().height(40.dp).clip(RoundedCornerShape(12.dp)).background(Color.White).background(Color(made)))
                AmountLine("Colour", hue, 0f..360f, null) { hue = it }
                AmountLine("Strength", strong, 0f..1f, null) { strong = it }
                AmountLine("Brightness", bright, 0f..1f, null) { bright = it }
                if (!solid) AmountLine("Opacity", opacity, 0.05f..1f, "${(opacity * 100).roundToInt()} %") { opacity = it }
                if (onPick != null) OutlinedButton(onClick = onPick, Modifier.padding(top = 8.dp)) {
                    Icon(Icons.Outlined.Colorize, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("Take it from the page", Modifier.padding(start = 8.dp))
                }
            }
        },
        confirmButton = { TextButton(onClick = { onColor(made) }) { Text("Use") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/** A slider with its name and what it is set to. */
@Composable
internal fun AmountLine(label: String, value: Float, range: ClosedFloatingPointRange<Float>, shown: String?, onDone: () -> Unit = {}, onChange: (Float) -> Unit) = Column(Modifier.fillMaxWidth()) {
    Row {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        shown?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
    Slider(
        value.coerceIn(range), onChange, onValueChangeFinished = onDone, valueRange = range,
        modifier = Modifier.semantics { contentDescription = label; shown?.let { stateDescription = it } }
    )
}
