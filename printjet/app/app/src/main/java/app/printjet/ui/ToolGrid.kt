package app.printjet.ui

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.automirrored.outlined.TextSnippet
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Autorenew
import androidx.compose.material.icons.outlined.Badge
import androidx.compose.material.icons.outlined.BlurOn
import androidx.compose.material.icons.outlined.Book
import androidx.compose.material.icons.outlined.BorderColor
import androidx.compose.material.icons.outlined.BrandingWatermark
import androidx.compose.material.icons.outlined.Calculate
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.FormatListNumbered
import androidx.compose.material.icons.outlined.GppMaybe
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MergeType
import androidx.compose.material.icons.outlined.Numbers
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Portrait
import androidx.compose.material.icons.outlined.PostAdd
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.Scanner
import androidx.compose.material.icons.outlined.Recycling
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Slideshow
import androidx.compose.material.icons.outlined.Spellcheck
import androidx.compose.material.icons.outlined.SquareFoot
import androidx.compose.material.icons.outlined.Summarize
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.Title
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.UnfoldLess
import androidx.compose.material.icons.outlined.VerticalAlignBottom
import androidx.compose.material.icons.outlined.ViewCarousel
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.printjet.camera.CameraChoice
import app.printjet.eco.PaperTipModel

val Tool.icon: ImageVector
    get() = when (this) {
        Tool.DOC_SCAN -> Icons.Outlined.DocumentScanner
        Tool.ID_CARD -> Icons.Outlined.Badge
        Tool.QR -> Icons.Outlined.QrCodeScanner
        Tool.MEASURE -> Icons.Outlined.SquareFoot
        Tool.COUNT -> Icons.Outlined.Numbers
        Tool.MATH -> Icons.Outlined.Calculate
        Tool.SCAN -> Icons.Outlined.Scanner
        Tool.COPY -> Icons.Outlined.ContentCopy
        Tool.EDIT -> Icons.Outlined.EditNote
        Tool.PAGES -> Icons.Outlined.ViewCarousel
        Tool.SIGN -> Icons.Outlined.Draw
        Tool.WATERMARK -> Icons.Outlined.BrandingWatermark
        Tool.MERGE -> Icons.Outlined.MergeType
        Tool.SPLIT -> Icons.Outlined.ContentCut
        Tool.COMPRESS -> Icons.Outlined.Compress
        Tool.PROTECT -> Icons.Outlined.Lock
        Tool.CONVERT -> Icons.Outlined.SwapHoriz
        Tool.TEXT -> Icons.Outlined.TextFields
        Tool.LISTEN -> Icons.AutoMirrored.Outlined.VolumeUp
        Tool.ZIP -> Icons.Outlined.FolderZip
        Tool.WEB -> Icons.Outlined.Language
        Tool.RECEIPT -> Icons.AutoMirrored.Outlined.ReceiptLong
        Tool.ASK -> Icons.Outlined.AutoAwesome
        Tool.TRANSLATE -> Icons.Outlined.Translate
        Tool.SHARE -> Icons.Outlined.Share
    }

private val Shortcut.icon: ImageVector
    get() = when (this) {
        Shortcut.PASSPORT -> Icons.Outlined.Book
        Shortcut.ADD_TEXT -> Icons.Outlined.Title
        Shortcut.ADD_IMAGE -> Icons.Outlined.AddPhotoAlternate
        Shortcut.MARK_UP -> Icons.Outlined.BorderColor
        Shortcut.HIDE -> Icons.Outlined.VisibilityOff
        Shortcut.BLUR -> Icons.Outlined.BlurOn
        Shortcut.SHAPES -> Icons.Outlined.Category
        Shortcut.FORMS -> Icons.Outlined.Checklist
        Shortcut.ADD_PAGE -> Icons.Outlined.PostAdd
        Shortcut.FOOTER -> Icons.Outlined.VerticalAlignBottom
        Shortcut.NUMBERING -> Icons.Outlined.FormatListNumbered
        Shortcut.TO_TEXT -> Icons.AutoMirrored.Outlined.TextSnippet
        Shortcut.TO_EXCEL -> Icons.Outlined.TableChart
        Shortcut.TO_WORD -> Icons.Outlined.Description
        Shortcut.TO_PDF -> Icons.Outlined.PictureAsPdf
        Shortcut.TO_SLIDES -> Icons.Outlined.Slideshow
        Shortcut.TO_JPG -> Icons.Outlined.Image
        Shortcut.SUMMARISE -> Icons.Outlined.Summarize
        Shortcut.FINISH_WRITING -> Icons.Outlined.DriveFileRenameOutline
        Shortcut.MAKE_SHORTER -> Icons.Outlined.UnfoldLess
        Shortcut.SIMPLIFY -> Icons.Outlined.Lightbulb
        Shortcut.CHECK_LOGIC -> Icons.Outlined.AccountTree
        Shortcut.CHECK_GRAMMAR -> Icons.Outlined.Spellcheck
        Shortcut.SOLVE_TASKS -> Icons.Outlined.School
        Shortcut.FIND_MISLEADING -> Icons.Outlined.GppMaybe
        Shortcut.REWRITE -> Icons.Outlined.Autorenew
    }

/** What the part of the tool is for, where there is room to say it. */
private val Shortcut.hint: String
    get() = when (this) {
        Shortcut.PASSPORT -> "The open passport, in its real size"
        Shortcut.ADD_TEXT -> "Write on a page"
        Shortcut.ADD_IMAGE -> "Put a picture on a page"
        Shortcut.MARK_UP -> "Pen and highlighter"
        Shortcut.HIDE -> "Cover private details"
        Shortcut.BLUR -> "Make details unreadable"
        Shortcut.SHAPES -> "Arrows, boxes, ticks"
        Shortcut.FORMS -> "Type into the fields of a PDF"
        Shortcut.ADD_PAGE -> "More pages in a document"
        Shortcut.FOOTER -> "A line at the foot of each page"
        Shortcut.NUMBERING -> "A number on each page"
        Shortcut.TO_TEXT -> "Only the words"
        Shortcut.TO_EXCEL -> "Tables for Excel"
        Shortcut.TO_WORD -> "Text to edit in Word"
        Shortcut.TO_PDF -> "From pictures and Office files"
        Shortcut.TO_SLIDES -> "Slides for PowerPoint"
        Shortcut.TO_JPG -> "A picture of each page"
        Shortcut.SUMMARISE -> "The main points of a text"
        Shortcut.FINISH_WRITING -> "Carry on a text you started"
        Shortcut.MAKE_SHORTER -> "The same in fewer words"
        Shortcut.SIMPLIFY -> "In plain language"
        Shortcut.CHECK_LOGIC -> "Gaps and contradictions"
        Shortcut.CHECK_GRAMMAR -> "Spelling, grammar, commas"
        Shortcut.SOLVE_TASKS -> "Exercises, with the way there"
        Shortcut.FIND_MISLEADING -> "Claims to be careful with"
        Shortcut.REWRITE -> "The same in other words"
    }

/** What a tile starts. */
sealed interface Action {
    val title: String
    val hint: String
    val icon: ImageVector

    data class Whole(val tool: Tool) : Action {
        override val title get() = tool.title
        override val hint get() = tool.hint
        override val icon get() = tool.icon
    }

    /** A part of a tool. */
    data class Part(val shortcut: Shortcut) : Action {
        override val title get() = shortcut.title
        override val hint get() = shortcut.hint
        override val icon get() = shortcut.icon
    }

    /** What PrintJet does outside its tools. */
    enum class Other(override val title: String, override val hint: String, override val icon: ImageVector) : Action {
        PRINT("Print", "A PDF, a picture or a Word file", Icons.Outlined.Print),
        PIN("Set PIN", "Lock a document of My files", Icons.Outlined.Password),
        PASSPORT_PHOTO("Passport photo", "Auto-fit, plain background, 6×4 in sheet", Icons.Outlined.Portrait),
        WORD("Word to PDF", "Ready to print, save or share", Icons.AutoMirrored.Outlined.Article),
        PAPER("Keep the paper?", "A guess for one document", Icons.Outlined.Recycling)
    }
}

/**
 * The groups of Home and of the page with all tools: what is in them, the most used first. Home
 * shows the first few. Every [Tool] is in one of them. The entries are tools, their shortcuts, and
 * [Action.Other].
 */
enum class Section(val title: String, val tab: String, private vararg val all: Any) {
    SCAN(
        "Scan", "Scan",
        Tool.DOC_SCAN, Tool.SCAN, Tool.ID_CARD, Tool.COPY, Tool.QR, Tool.MEASURE, Tool.COUNT, Tool.MATH, Shortcut.PASSPORT, Tool.RECEIPT, Action.Other.PASSPORT_PHOTO
    ),
    EDIT(
        "Edit documents", "Edit",
        Shortcut.ADD_PAGE, Tool.TEXT, Tool.COMPRESS, Shortcut.MARK_UP, Shortcut.HIDE, Tool.SIGN, Shortcut.ADD_TEXT, Tool.MERGE,
        Shortcut.ADD_IMAGE, Tool.SPLIT, Tool.WATERMARK, Action.Other.PIN, Shortcut.SHAPES, Shortcut.BLUR, Shortcut.FOOTER, Shortcut.NUMBERING,
        Shortcut.FORMS, Tool.EDIT, Tool.PAGES, Tool.PROTECT, Tool.LISTEN, Action.Other.PRINT, Tool.SHARE
    ),
    CONVERT(
        "Convert", "Convert",
        Shortcut.TO_TEXT, Shortcut.TO_EXCEL, Shortcut.TO_WORD, Shortcut.TO_PDF, Shortcut.TO_SLIDES, Shortcut.TO_JPG, Tool.WEB, Tool.ZIP, Tool.CONVERT, Action.Other.WORD
    ),
    AI(
        "AI", "AI",
        Tool.ASK, Shortcut.SUMMARISE, Shortcut.FINISH_WRITING, Shortcut.MAKE_SHORTER, Shortcut.SIMPLIFY, Tool.TRANSLATE,
        Shortcut.CHECK_LOGIC, Shortcut.CHECK_GRAMMAR, Shortcut.SOLVE_TASKS, Shortcut.FIND_MISLEADING, Shortcut.REWRITE, Action.Other.PAPER
    );

    /** What this build and this phone can do; empty if that is nothing. */
    fun actions(context: Context): List<Action> = all.mapNotNull {
        when (it) {
            is Tool -> Action.Whole(it).takeIf { _ -> it.runsHere(context) }
            is Shortcut -> Action.Part(it).takeIf { _ -> it.tool.runsHere(context) }
            else -> (it as Action.Other).takeIf { a -> a != Action.Other.PAPER || PaperTipModel.on(context) }
        }
    }

    companion object {
        fun here(context: Context): List<Section> = entries.filter { it.actions(context).isNotEmpty() }
    }
}

/** Scan document needs a camera, and Google's scanner 1.7 GB of memory; the other tools run on every phone, those with AI in builds that have it. */
private fun Tool.runsHere(context: Context): Boolean = this in Tool.all && (this != Tool.DOC_SCAN || run {
    val memory = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.totalMem
    context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) &&
        (memory !in 1 until 1_700_000_000 || CameraChoice.chosen(context) == CameraChoice.OWN)
})

/** The most columns in which the longest word of [titles] still fits, in cells with [padding] left and right in all. */
@Composable
private fun BoxWithConstraintsScope.columns(titles: List<String>, style: TextStyle, padding: Dp, most: Int): Int {
    val measurer = rememberTextMeasurer()
    val room = constraints.maxWidth
    val edge = with(LocalDensity.current) { padding.roundToPx() }
    return remember(measurer, titles, style, room, edge, most) {
        val widest = titles.flatMap { it.split(' ') }.distinct().maxOfOrNull { measurer.measure(it, style, softWrap = false, maxLines = 1).size.width } ?: 0
        (most downTo 2).firstOrNull { most % it == 0 && room / it - edge > widest } ?: 1
    }
}

/** Small squares, four in a row, each one tap away; fewer in a row when the text is large. */
@Composable
fun ToolGrid(actions: List<Action>, onStart: (Action) -> Unit) = Panel {
    BoxWithConstraints(Modifier.padding(vertical = 8.dp, horizontal = 4.dp)) {
        val style = MaterialTheme.typography.labelMedium
        val columns = columns(actions.map { it.title }, style, 4.dp, if (maxWidth < 560.dp) 4 else 8)
        Column {
            actions.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth()) {
                    row.forEach { a ->
                        Column(
                            Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(role = Role.Button) { onStart(a) }
                                .semantics { contentDescription = "${a.title}, ${a.hint}" }
                                .padding(vertical = 10.dp, horizontal = 2.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            IconBadge(a.icon, size = 44.dp)
                            Spacer(Modifier.height(6.dp))
                            Text(a.title, style = style, textAlign = TextAlign.Center)
                        }
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

/** One large card of [ToolCards]. */
class ToolCard(val icon: ImageVector, val title: String, val hint: String, val onClick: () -> Unit)

/** Large cards with a line on what each is for, two in a row; one, when the text is large. */
@Composable
fun ToolCards(cards: List<ToolCard>) = BoxWithConstraints {
    val style = MaterialTheme.typography.titleMedium
    val columns = columns(cards.map { it.title }, style, 40.dp, 2)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        cards.chunked(columns).forEach { row ->
            Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { c ->
                    Panel(Modifier.weight(1f).fillMaxHeight(), onClick = c.onClick) {
                        if (columns == 1) Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            IconBadge(c.icon, size = 44.dp)
                            Spacer(Modifier.width(14.dp))
                            NameAndHint(c.title, c.hint)
                        } else Column(Modifier.padding(16.dp)) {
                            IconBadge(c.icon, size = 44.dp)
                            Spacer(Modifier.height(14.dp))
                            NameAndHint(c.title, c.hint)
                        }
                    }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** One tool in a list, with what it is for. */
@Composable
fun ToolRow(action: Action, onStart: (Action) -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(role = Role.Button) { onStart(action) }.padding(horizontal = 16.dp, vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically
) {
    IconBadge(action.icon, size = 40.dp)
    Spacer(Modifier.width(14.dp))
    NameAndHint(action.title, action.hint, MaterialTheme.typography.bodyLarge)
}

/** In full, however large the text is. */
@Composable
private fun NameAndHint(title: String, hint: String, style: TextStyle = MaterialTheme.typography.titleMedium) = Column {
    Text(title, style = style)
    Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
