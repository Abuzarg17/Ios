package app.printjet.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Contrast
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.printjet.Accent
import app.printjet.Appearance
import app.printjet.ThemeMode

/**
 * Settings → Appearance: light or dark, and the colour (the wallpaper's on Android 12+, or one
 * of the accents). Every change shows at once, everywhere. [wallpaperAvailable] is false before
 * Android 12: the wallpaper switch stays off and says why.
 */
@Composable
fun AppearancePanel(
    appearance: Appearance,
    onChange: (Appearance) -> Unit,
    wallpaperAvailable: Boolean = Appearance.wallpaperColorsAvailable()
) {
    Panel {
        GroupLabel("Theme")
        Column(Modifier.selectableGroup()) {
            ThemeMode.entries.forEach { mode ->
                ModeRow(mode, selected = appearance.mode == mode) { onChange(appearance.copy(mode = mode)) }
            }
        }
        RowDivider()
        GroupLabel("Colour")
        WallpaperRow(
            on = appearance.wallpaper && wallpaperAvailable,
            available = wallpaperAvailable,
            onChange = { onChange(appearance.copy(wallpaper = it)) }
        )
        AccentRow(appearance, wallpaperOn = appearance.wallpaper && wallpaperAvailable) { accent ->
            // A colour tapped while the wallpaper's colours are on means "this one instead".
            onChange(appearance.copy(accent = accent, wallpaper = false))
        }
    }
}

@Composable
private fun GroupLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 2.dp)
            .semantics { heading() }
    )
}

private val ThemeMode.icon: ImageVector
    get() = when (this) {
        ThemeMode.SYSTEM -> Icons.Outlined.Contrast
        ThemeMode.LIGHT -> Icons.Outlined.LightMode
        ThemeMode.DARK -> Icons.Outlined.DarkMode
    }

/** One of System default / Light / Dark: the whole row is the radio button. */
@Composable
private fun ModeRow(mode: ThemeMode, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(mode.icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(mode.label, style = MaterialTheme.typography.bodyLarge)
            if (mode == ThemeMode.SYSTEM) {
                Text(
                    "Light or dark, as your phone is set",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(12.dp))
    }
}

@Composable
private fun WallpaperRow(on: Boolean, available: Boolean, onChange: (Boolean) -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = on, enabled = available, role = Role.Switch, onValueChange = onChange)
            .heightIn(min = 56.dp)
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            Icons.Outlined.Wallpaper,
            contentDescription = null,
            tint = if (available) MaterialTheme.colorScheme.onSurfaceVariant else muted
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "Wallpaper colours",
                style = MaterialTheme.typography.bodyLarge,
                color = if (available) MaterialTheme.colorScheme.onSurface else muted
            )
            Text(
                if (available) "Match the colours of your wallpaper" else "Needs Android 12 or later",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = on, onCheckedChange = null, enabled = available)
    }
}

/**
 * The accent swatches, each drawn in the colour it gives in the theme showing now. With the
 * wallpaper's colours on, none is ticked; tapping one switches to it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccentRow(appearance: Appearance, wallpaperOn: Boolean, onPick: (Accent) -> Unit) {
    val dark = isSystemInDarkTheme() // the app's own choice inside PrintJetTheme
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 4.dp, bottom = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Palette, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text("Accent colour", style = MaterialTheme.typography.bodyLarge)
                Text(
                    if (wallpaperOn) "From your wallpaper. Tap a colour to use it instead." else appearance.accent.label,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        FlowRow(
            Modifier.fillMaxWidth().padding(top = 8.dp).selectableGroup(),
            horizontalArrangement = Arrangement.Start
        ) {
            Accent.entries.forEach { accent ->
                val (color, check) = AccentSchemes.primary(accent, dark)
                Swatch(
                    accent,
                    color = color,
                    check = check,
                    selected = !wallpaperOn && appearance.accent == accent,
                    onClick = { onPick(accent) }
                )
            }
        }
    }
}

/** A 48 dp target holding the colour's circle; the chosen one is ringed and ticked. */
@Composable
private fun Swatch(accent: Accent, color: Color, check: Color, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .size(48.dp)
            .clip(CircleShape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = accent.label },
        contentAlignment = Alignment.Center
    ) {
        if (selected) Box(Modifier.size(46.dp).border(2.dp, MaterialTheme.colorScheme.onSurface, CircleShape))
        Box(
            Modifier.size(if (selected) 34.dp else 38.dp).clip(CircleShape).background(color),
            contentAlignment = Alignment.Center
        ) {
            if (selected) Icon(Icons.Filled.Check, contentDescription = null, tint = check, modifier = Modifier.size(20.dp))
        }
    }
}
