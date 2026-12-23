package app.printjet.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import app.printjet.AppearanceStore
import app.printjet.MainActivity
import app.printjet.Marker
import app.printjet.Markers
import app.printjet.QuickAction
import app.printjet.R
import app.printjet.ui.levelText

/*
 * Two Home Screen widgets, drawn with Jetpack Glance from [WidgetStore]:
 *  - "Printer status" (2×2): the printer's state, what needs doing, and its ink.
 *  - "Print shortcuts" (4×2): the same header, then Photos, Docs, Test page and Scan.
 * The look follows the app: white card (dark grey at night), its accent colour, the system font.
 */

/** The app's colours for widgets, day and night (ui/Theme.kt's light and dark schemes). */
internal object WidgetColors {
    val text = ColorProvider(day = Color(0xFF1A1C21), night = Color(0xFFE2E2E9))
    val muted = ColorProvider(day = Color(0xFF5A5F6B), night = Color(0xFFC4C6D0))
    // The accent from Settings → Appearance (WidgetAccent.kt); PrintJet's blue by default.
    val primary: ColorProvider @Composable get() = LocalWidgetAccent.current.primary
    val primaryContainer: ColorProvider @Composable get() = LocalWidgetAccent.current.primaryContainer
    val onPrimaryContainer: ColorProvider @Composable get() = LocalWidgetAccent.current.onPrimaryContainer
    val ok = ColorProvider(day = Color(0xFF1B7F3B), night = Color(0xFF7DD99A))
    val warn = ColorProvider(day = Color(0xFF9A5B00), night = Color(0xFFF5C26B))
    val error = ColorProvider(day = Color(0xFFBA1A1A), night = Color(0xFFFFB4AB))
    val idle = ColorProvider(day = Color(0xFF8A8F9B), night = Color(0xFF8E9099))
    val track = ColorProvider(day = Color(0xFFE9EBF0), night = Color(0xFF33353A))

    @Composable
    fun state(s: GlanceState): ColorProvider = when (s) {
        GlanceState.READY -> ok
        GlanceState.PRINTING -> primary
        GlanceState.ATTENTION -> warn
        GlanceState.NOT_RESPONDING, GlanceState.NOT_ON_WIFI -> error
        GlanceState.NO_PRINTER -> idle
    }

    /** An ink's own colour; black ink is drawn light grey on the dark card. */
    fun ink(argb: Int, faded: Boolean): ColorProvider {
        val c = Color(argb).let { if (faded) it.copy(alpha = 0.35f) else it }
        val night = if (Color(argb).luminance() < 0.05f) Color(0xFFC4C6D0).copy(alpha = c.alpha) else c
        return ColorProvider(day = c, night = night)
    }
}

/**
 * The white (night: dark grey) rounded card. A drawable keeps the corners round on Android 8-11,
 * where Glance's cornerRadius does nothing; on 12+ cornerRadius also clips the content.
 */
private fun GlanceModifier.cardBackground(): GlanceModifier =
    cornerRadius(20.dp).background(ImageProvider(R.drawable.widget_card))

/** Opens PrintJet as it was. */
private fun openApp(context: Context): Intent =
    Intent(context, MainActivity::class.java)
        .setAction(Intent.ACTION_MAIN)
        .addCategory(Intent.CATEGORY_LAUNCHER)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)

/** "Ready", or what the job is doing, or why there's nothing to show. */
internal fun statusLine(s: WidgetSnapshot): String = when {
    s.jobRunning && s.job != null -> s.job
    else -> s.state.label
}

/** The second line: what needs doing, else the last job's outcome. */
internal fun detailLine(s: WidgetSnapshot): String? = when {
    s.printerName == null -> "Open PrintJet to choose one"
    s.state == GlanceState.NOT_ON_WIFI -> "Join your printer's Wi-Fi"
    s.detail != null -> s.detail
    !s.jobRunning && s.job != null -> s.job
    else -> null
}

/**
 * The header's second line when there's no room for a third (the shortcuts widget two rows
 * short): what needs doing ("Out of paper") says more than "Needs attention".
 */
internal fun shortStatusLine(s: WidgetSnapshot): String = when {
    s.jobRunning && s.job != null -> s.job
    s.state == GlanceState.NOT_ON_WIFI || s.printerName == null -> s.state.label
    s.detail != null -> s.detail
    else -> s.state.label
}

/**
 * How much the widget has room for. Launchers give a 2×2 anything from the provider's 110dp
 * minimum (dense grids) to about 200dp; the layouts drop what doesn't fit instead of clipping.
 */
internal data class WidgetRoom(val width: Dp, val height: Dp) {
    /** Room for the printer badge beside the name. */
    val badge: Boolean get() = width >= 150.dp
    /** Room for two lines of detail and the percentages under the ink. */
    val tall: Boolean get() = height >= 150.dp
}

@Composable
private fun Header(s: WidgetSnapshot, context: Context, badge: Dp?, status: String = statusLine(s), warn: Boolean = false) {
    Row(
        GlanceModifier.fillMaxWidth().clickable(actionStartActivity(openApp(context))),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (badge != null) {
            Box(
                GlanceModifier.size(badge).cornerRadius(10.dp).background(WidgetColors.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Image(
                    ImageProvider(R.drawable.ic_stat_print),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(WidgetColors.onPrimaryContainer),
                    modifier = GlanceModifier.size(if (badge < 32.dp) 16.dp else 20.dp)
                )
            }
            Spacer(GlanceModifier.width(10.dp))
        }
        Column(GlanceModifier.defaultWeight()) {
            Text(
                s.printerName ?: "PrintJet",
                maxLines = 1,
                style = TextStyle(color = WidgetColors.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                // A drawable dot: Glance's cornerRadius does nothing before Android 12.
                Image(
                    ImageProvider(R.drawable.widget_dot),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(WidgetColors.state(s.state)),
                    modifier = GlanceModifier.size(7.dp)
                )
                Spacer(GlanceModifier.width(5.dp))
                Text(
                    status,
                    maxLines = 1,
                    style = TextStyle(
                        color = when {
                            s.jobRunning -> WidgetColors.primary
                            warn -> WidgetColors.warn
                            else -> WidgetColors.state(s.state)
                        },
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                )
            }
        }
    }
}

/** Width of one cartridge with its percentage under it ("100%" at 10sp). */
private val LABELLED_SLOT = 26.dp

/** Glance keeps at most 10 children in a row, so the gaps are padding, not Spacers. */
private const val MAX_BARS = 6

/**
 * Upright cartridges filled to their level, like the app's Home card. With [labels] and room
 * for them, each has its percentage under it; a lone cartridge says what it is.
 */
@Composable
private fun InkBars(markers: List<Marker>, room: Dp, barHeight: Dp, labels: Boolean) {
    val shown = Markers.glance(markers).take(MAX_BARS)
    if (shown.isEmpty()) return
    val lone = shown.singleOrNull()
    if (labels && lone != null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            InkBar(lone, 12.dp, barHeight)
            Spacer(GlanceModifier.width(8.dp))
            Text(
                "${lone.label} · ${levelText(lone)}",
                maxLines = 1,
                style = TextStyle(color = if (lone.isLow || lone.isEmpty) WidgetColors.warn else WidgetColors.muted, fontSize = 11.sp)
            )
        }
        return
    }
    val n = shown.size
    val labelled = labels && LABELLED_SLOT * n + 4.dp * (n - 1) <= room
    val barWidth = if (labelled || 10.dp * n + 5.dp * (n - 1) <= room) 10.dp else 8.dp
    Row(verticalAlignment = Alignment.Bottom) {
        shown.forEachIndexed { i, m ->
            if (labelled) {
                val gap = if (i == 0) 0.dp else 4.dp
                Column(
                    GlanceModifier.width(LABELLED_SLOT + gap).padding(start = gap),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    InkBar(m, 12.dp, barHeight)
                    Text(
                        m.level?.let { "$it%" } ?: "–",
                        maxLines = 1,
                        style = TextStyle(
                            color = if (m.isLow || m.isEmpty) WidgetColors.warn else WidgetColors.muted,
                            fontSize = 10.sp
                        )
                    )
                }
            } else {
                val gap = if (i == 0) 0.dp else if (barWidth > 8.dp) 5.dp else 4.dp
                Box(GlanceModifier.padding(start = gap)) { InkBar(m, barWidth, barHeight) }
            }
        }
    }
}

@Composable
private fun InkBar(m: Marker, w: Dp, h: Dp) {
    val fraction = m.level?.let { it / 100f } ?: if (m.someLeft) 1f else 0f
    val fill = if (fraction <= 0f) 0.dp else h * fraction.coerceIn(0.08f, 1f)
    Box(
        GlanceModifier.size(w, h).cornerRadius(3.dp).background(WidgetColors.track),
        contentAlignment = Alignment.BottomCenter
    ) {
        if (fill > 0.dp) {
            val colors = m.argb
            Row(GlanceModifier.size(w, fill).cornerRadius(3.dp)) {
                colors.forEach { c ->
                    Box(GlanceModifier.size(w / colors.size, fill).background(WidgetColors.ink(c, m.level == null))) {}
                }
            }
        }
    }
}

/** "Printer status", 2×2. */
@Composable
fun StatusWidgetContent(s: WidgetSnapshot, context: Context) {
    val room = LocalSize.current.let { WidgetRoom(it.width, it.height) }
    val pad = if (room.badge && room.tall) 14.dp else 12.dp
    Column(
        GlanceModifier.fillMaxSize().cardBackground().padding(pad)
            .clickable(actionStartActivity(openApp(context)))
    ) {
        Header(s, context, badge = if (room.badge) 28.dp else null)
        detailLine(s)?.let {
            Spacer(GlanceModifier.height(if (room.tall) 8.dp else 4.dp))
            Text(
                it,
                // Without a printer nothing goes below it, so the hint can wrap.
                maxLines = if (room.tall || s.printerName == null) 2 else 1,
                style = TextStyle(color = if (s.detail != null) WidgetColors.warn else WidgetColors.muted, fontSize = 12.sp)
            )
        }
        Spacer(GlanceModifier.defaultWeight())
        if (Markers.glance(s.markers).isNotEmpty()) {
            InkBars(s.markers, room = room.width - pad * 2, barHeight = if (room.tall) 32.dp else 20.dp, labels = room.tall)
        } else if (s.printerName != null) {
            Text(
                if (room.badge) "Ink level not known" else "Ink unknown",
                maxLines = 1,
                style = TextStyle(color = WidgetColors.muted, fontSize = 11.sp)
            )
        }
    }
}

/** "Print shortcuts", 4×2. Short of room, the detail joins the header and the buttons shrink. */
@Composable
fun ActionsWidgetContent(s: WidgetSnapshot, context: Context) {
    val size = LocalSize.current
    val roomy = size.height >= 165.dp
    Column(
        GlanceModifier.fillMaxSize().cardBackground()
            .padding(horizontal = 14.dp, vertical = if (roomy) 14.dp else 10.dp)
    ) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(GlanceModifier.defaultWeight()) {
                if (roomy) Header(s, context, badge = 36.dp)
                else Header(s, context, badge = 28.dp, status = shortStatusLine(s), warn = s.detail != null && !s.jobRunning)
            }
            Spacer(GlanceModifier.width(8.dp))
            InkBars(s.markers, room = size.width / 3, barHeight = if (roomy) 24.dp else 20.dp, labels = false)
        }
        if (roomy) {
            detailLine(s)?.let {
                Spacer(GlanceModifier.height(4.dp))
                Text(
                    it,
                    maxLines = 1,
                    style = TextStyle(color = if (s.detail != null) WidgetColors.warn else WidgetColors.muted, fontSize = 12.sp),
                    modifier = GlanceModifier.padding(start = 46.dp)
                )
            }
        }
        Spacer(GlanceModifier.defaultWeight())
        Row(GlanceModifier.fillMaxWidth()) {
            ActionButton(QuickAction.PHOTOS, R.drawable.ic_widget_photo, context, roomy)
            ActionButton(QuickAction.DOCUMENTS, R.drawable.ic_widget_doc, context, roomy)
            ActionButton(QuickAction.TEST_PAGE, R.drawable.ic_widget_test, context, roomy)
            ActionButton(QuickAction.SCAN, R.drawable.ic_widget_scan, context, roomy)
        }
    }
}

@Composable
private fun androidx.glance.layout.RowScope.ActionButton(action: QuickAction, icon: Int, context: Context, roomy: Boolean) {
    Column(
        GlanceModifier.defaultWeight().cornerRadius(14.dp).clickable(actionStartActivity(action.intent(context)))
            .padding(vertical = if (roomy) 4.dp else 0.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            GlanceModifier.size(if (roomy) 44.dp else 34.dp).cornerRadius(if (roomy) 14.dp else 11.dp).background(WidgetColors.primaryContainer),
            contentAlignment = Alignment.Center
        ) {
            Image(
                ImageProvider(icon),
                contentDescription = action.label,
                colorFilter = ColorFilter.tint(WidgetColors.onPrimaryContainer),
                modifier = GlanceModifier.size(if (roomy) 22.dp else 18.dp)
            )
        }
        Spacer(GlanceModifier.height(if (roomy) 4.dp else 2.dp))
        Text(action.label, maxLines = 1, style = TextStyle(color = WidgetColors.text, fontSize = if (roomy) 12.sp else 11.sp))
    }
}

class StatusWidget : GlanceAppWidget() {
    /** Composed for the size it's really shown at, so small grids get the compact layout. */
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        WidgetStore.read(context)
        AppearanceStore.read(context)
        provideContent {
            val s = WidgetStore.state.collectAsState().value ?: WidgetSnapshot()
            WidgetTheme { StatusWidgetContent(s, context) }
        }
    }
}

class ActionsWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        WidgetStore.read(context)
        AppearanceStore.read(context)
        provideContent {
            val s = WidgetStore.state.collectAsState().value ?: WidgetSnapshot()
            WidgetTheme { ActionsWidgetContent(s, context) }
        }
    }
}

/** Starts the status checks with the first widget and stops them with the last. */
abstract class PrintJetWidgetReceiver : GlanceAppWidgetReceiver() {
    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        WidgetWorker.schedule(context)
        WidgetWorker.refreshSoon(context, delaySeconds = 0)
    }

    /**
     * Every redraw the launcher asks for (boot, app update, a new widget) makes sure the
     * 30-minute check exists: clearing PrintJet's data drops it while the widgets stay placed.
     * KEEP makes this a no-op when it's already scheduled.
     */
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        WidgetWorker.schedule(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        if (!PrinterWidgets.anyPlaced(context)) WidgetWorker.cancel(context)
    }
}

class StatusWidgetReceiver : PrintJetWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = StatusWidget()
}

class ActionsWidgetReceiver : PrintJetWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ActionsWidget()
}
