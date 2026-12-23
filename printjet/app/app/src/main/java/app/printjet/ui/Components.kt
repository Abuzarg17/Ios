package app.printjet.ui

import android.view.View
import android.view.Window
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.compose.runtime.remember
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import app.printjet.Readiness

/** Label and colours for the printer status pill. */
data class StatusLook(val label: String, val color: Color, val container: Color)

@Composable
fun statusLook(r: Readiness): StatusLook {
    val s = LocalStatusColors.current
    val cs = MaterialTheme.colorScheme
    return when (r) {
        Readiness.READY -> StatusLook("Ready", s.ok, s.okContainer)
        Readiness.BUSY -> StatusLook("Printing", cs.primary, cs.primaryContainer)
        Readiness.ATTENTION -> StatusLook("Needs attention", s.warn, s.warnContainer)
        Readiness.CHECKING -> StatusLook("Checking…", cs.onSurfaceVariant, cs.surfaceContainerHigh)
        Readiness.SEARCHING -> StatusLook("Searching…", cs.onSurfaceVariant, cs.surfaceContainerHigh)
        Readiness.NONE -> StatusLook("Not selected", cs.onSurfaceVariant, cs.surfaceContainerHigh)
        Readiness.OFFLINE -> StatusLook("Not on Wi-Fi", cs.error, cs.errorContainer)
    }
}

@Composable
fun StatusPill(readiness: Readiness, modifier: Modifier = Modifier) {
    val look = statusLook(readiness)
    Row(
        modifier
            .clip(CircleShape)
            .background(look.container)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(look.color))
        Spacer(Modifier.width(6.dp))
        Text(look.label, style = MaterialTheme.typography.labelMedium, color = look.color)
    }
}

/** A rounded square holding an icon, used as the leading visual of cards and rows. */
@Composable
fun IconBadge(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    container: Color = MaterialTheme.colorScheme.primaryContainer,
    content: Color = MaterialTheme.colorScheme.onPrimaryContainer,
    circle: Boolean = false
) {
    Box(
        modifier
            .size(size)
            .clip(if (circle) CircleShape else RoundedCornerShape(size * 0.3f))
            .background(container),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(size * 0.55f))
    }
}

/** The app's logo: the launcher icon's printer on the accent (brand blue by default). */
@Composable
fun AppLogo(size: Dp = 32.dp) {
    IconBadge(
        Icons.Filled.Print, size = size,
        container = LocalBrandColor.current, content = Color.White
    )
}

@Composable
fun SectionHeader(title: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp)
            .padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        action?.invoke()
    }
}

/** A white card with a hairline border, the base container on every screen. */
@Composable
fun Panel(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    val m = modifier
        .fillMaxWidth()
        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
    if (onClick != null) {
        Surface(onClick = onClick, shape = shape, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = m) {
            Column(content = content)
        }
    } else {
        Surface(shape = shape, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = m) {
            Column(content = content)
        }
    }
}

/** A list row: optional leading icon, a headline, supporting text and a trailing slot. */
@Composable
fun Row2(
    headline: String,
    supporting: String? = null,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    /** Lines the headline may take; one more where the text is large. */
    lines: Int = 1,
    trailing: (@Composable () -> Unit)? = null
) {
    // Large text: a setting cut off after three words doesn't say what it is.
    val large = isTextLarge()
    Row(
        modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(headline, style = MaterialTheme.typography.bodyLarge, maxLines = if (large) lines + 1 else lines, overflow = TextOverflow.Ellipsis)
            supporting?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (large) Int.MAX_VALUE else 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(12.dp))
            trailing()
        }
    }
}

@Composable
fun RowDivider() = HorizontalDivider(Modifier.padding(start = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)

@Composable
fun Stepper(value: Int, onChange: (Int) -> Unit, range: IntRange = 1..99) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedIconButton(onClick = { onChange(value - 1) }, enabled = value > range.first, modifier = Modifier.size(36.dp)) {
            Icon(Icons.Filled.Remove, contentDescription = "Fewer copies", modifier = Modifier.size(18.dp))
        }
        Text("$value", style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, modifier = Modifier.width(36.dp))
        OutlinedIconButton(onClick = { onChange(value + 1) }, enabled = value < range.last, modifier = Modifier.size(36.dp)) {
            Icon(Icons.Filled.Add, contentDescription = "More copies", modifier = Modifier.size(18.dp))
        }
    }
}

/** Centered icon, title, text and actions for empty and error states. */
@Composable
fun EmptyState(icon: ImageVector, title: String, body: String, modifier: Modifier = Modifier, actions: @Composable ColumnScope.() -> Unit = {}) {
    Column(modifier.padding(horizontal = 32.dp, vertical = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        IconBadge(
            icon, size = 64.dp,
            container = MaterialTheme.colorScheme.surfaceContainerHigh,
            content = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.size(16.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Spacer(Modifier.size(6.dp))
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        Spacer(Modifier.size(20.dp))
        actions()
    }
}

/**
 * A Material bottom sheet, opened all the way, whose status and navigation bar icons follow the
 * app's light or dark while it's open. The sheet has a window of its own over the bars, and
 * Material sets its icons once, as it opens. MainActivity isn't recreated when the theme
 * changes (it handles uiMode itself), so without this a sheet left open while the phone turns
 * dark at sunset, or the theme is switched, kept dark icons on the dark bars until it closed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrintJetSheet(onDismissRequest: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismissRequest, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        val dark = LocalDarkTheme.current
        val view = LocalView.current
        DisposableEffect(view, dark) {
            view.dialogWindow()?.let { window ->
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            onDispose {}
        }
        // Back goes to the sheet's own window. A BackLayer around it hands on the owner of the
        // screen below, where a BackHandler in the sheet would never hear it.
        val own = remember(view) { view.findViewTreeOnBackPressedDispatcherOwner() }
        if (own == null) content() else CompositionLocalProvider(LocalOnBackPressedDispatcherOwner provides own) { content() }
    }
}

/** The window of the sheet or dialog this view is drawn in, if any. */
internal fun View.dialogWindow(): Window? {
    var v: Any? = this
    while (v is View) {
        if (v is DialogWindowProvider) return v.window
        v = v.parent
    }
    return null
}
