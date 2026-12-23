package app.printjet.ui

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Slideshow
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.printjet.files.Doc
import app.printjet.files.DocThumbs
import app.printjet.files.DocTree
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.files.Reminder
import app.printjet.remind.left

// How documents and folders look in lists: My files, the recent documents on Home.

fun Kind.icon(): ImageVector = when (this) {
    Kind.PDF -> Icons.Outlined.PictureAsPdf
    Kind.PICTURE -> Icons.Outlined.Image
    Kind.WORD, Kind.TEXT -> Icons.AutoMirrored.Outlined.Article
    Kind.EXCEL -> Icons.Outlined.TableChart
    Kind.SLIDES -> Icons.Outlined.Slideshow
    Kind.ARCHIVE -> Icons.Outlined.FolderZip
    Kind.MEDIA -> Icons.Outlined.PlayCircle
    Kind.OTHER -> Icons.AutoMirrored.Outlined.InsertDriveFile
}

/** The picture of the name it was made with, or a plain folder. */
private fun Doc.folderLook(): ImageVector = if (icon == null) Icons.Filled.Folder else folderIcon(icon)

/** Text so large that what usually stands side by side needs a line of its own. */
@Composable
internal fun isTextLarge(): Boolean = LocalDensity.current.fontScale > 1.3f

/** "3 pages" for a scan, "PDF" for another file, "2 items" for a folder. [long]: where there is room for both. */
fun Doc.detail(tree: DocTree, long: Boolean = false): String {
    val type = extension.uppercase().ifEmpty { Kind.OTHER.label }
    val count = if (pages == 1) "1 page" else "$pages pages"
    return when {
        isFolder -> tree.items(this).let { if (it == 0) "No items" else if (it == 1) "1 item" else "$it items" }
        scanned && pages > 0 -> count
        long && pages > 0 -> "$type · $count"
        else -> type
    }
}

/**
 * A list holds on to the item it shows first, so something new before that would come in out of
 * sight. When [first] is another one and the list stood at its start ([atStart]), it goes there again.
 */
@Composable
internal fun StayAtStart(first: String?, atStart: () -> Boolean, toStart: () -> Unit) {
    val before = remember { arrayOf(first) }
    // After composing, before the list is laid out with its new items.
    SideEffect {
        if (before[0] != first && atStart()) toStart()
        before[0] = first
    }
}

/** The small picture of a document as soon as there is one. */
@Composable
private fun rememberThumb(doc: Doc, library: Library): Bitmap? {
    val thumbs = remember(library) { DocThumbs.of(library) }
    val picture by produceState(thumbs.ready(doc), doc.id, doc.changed, doc.lock) { value = thumbs.of(doc) }
    return picture.takeIf { thumbs.has(doc) }
}

/** What stands for a document or folder: its first page, a folder's first contents, or an icon. Nothing of what is locked. */
@Composable
fun DocPicture(doc: Doc, tree: DocTree, library: Library, modifier: Modifier = Modifier, icon: Dp = 40.dp) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(if (icon > 30.dp) 12.dp else 8.dp)
    val inside = if (doc.isFolder && doc.lock == null) remember(tree, doc.id) { tree.children(doc.id).take(4) } else emptyList()
    val thumb = if (doc.isFolder) null else rememberThumb(doc, library)
    Box(
        modifier.clip(shape).background(if (doc.isFolder) colors.surfaceContainerHigh else colors.surfaceContainer).border(1.dp, colors.outlineVariant, shape),
        contentAlignment = Alignment.Center
    ) {
        when {
            thumb != null -> Image(
                thumb.asImageBitmap(), contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
                alignment = if (doc.kind == Kind.PDF) Alignment.TopCenter else Alignment.Center
            )
            inside.isNotEmpty() -> Column(Modifier.fillMaxSize().padding(icon / 5), Arrangement.spacedBy(icon / 10)) {
                for (row in 0..1) Row(Modifier.weight(1f), Arrangement.spacedBy(icon / 10)) {
                    for (column in 0..1) Box(Modifier.weight(1f).fillMaxSize()) { inside.getOrNull(row * 2 + column)?.let { Preview(it, library, icon / 2) } }
                }
            }
            else -> Icon(
                if (doc.isFolder) doc.folderLook() else doc.kind.icon(), contentDescription = null, Modifier.size(icon),
                tint = if (doc.isFolder) colors.primary else colors.onSurfaceVariant
            )
        }
    }
}

/** One of the things in a folder, very small. */
@Composable
private fun Preview(doc: Doc, library: Library, icon: Dp) {
    val thumb = if (doc.isFolder) null else rememberThumb(doc, library)
    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(4.dp)).background(MaterialTheme.colorScheme.surfaceContainerLow), contentAlignment = Alignment.Center) {
        if (thumb != null) Image(thumb.asImageBitmap(), contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alignment = Alignment.TopCenter)
        else Icon(
            if (doc.lock != null) Icons.Filled.Lock else if (doc.isFolder) doc.folderLook() else doc.kind.icon(), contentDescription = null,
            Modifier.size(icon), tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** What a tile or row of a list does, and how it stands there. */
class DocLook(
    val onOpen: () -> Unit,
    val menu: () -> List<DocAction>,
    /** Null where nothing can be starred. */
    val onStar: (() -> Unit)?,
    /** Null while nothing is being selected. */
    val marked: Boolean? = null,
    val onMark: () -> Unit = {},
    /** Something is held over it that can be dropped here. */
    val target: Boolean = false,
    /** A tap opens the menu: in the bin nothing can be opened. */
    val tapIsMenu: Boolean = false
)

/** A document or folder in the grid: picture, name, pages or type, star and menu. */
@Composable
fun DocTile(doc: Doc, tree: DocTree, library: Library, look: DocLook, modifier: Modifier = Modifier) {
    val menu = remember { mutableStateOf(false) }
    TileFrame(look.target, look.marked, modifier.tap(look, menu::value::set)) {
        Box(Modifier.fillMaxWidth().aspectRatio(0.92f)) {
            DocPicture(doc, tree, library, Modifier.fillMaxSize())
            Marks(doc, Modifier.align(Alignment.BottomStart).padding(6.dp))
            if (look.marked != null) Mark(look.marked, Modifier.align(Alignment.TopStart).padding(6.dp))
            else if (!doc.isFolder) look.onStar?.let { StarButton(doc, it, Modifier.align(Alignment.TopEnd)) }
        }
        TileText(docTitle(doc), doc.detail(tree)) { if (look.marked == null) DocMenuButton(doc, look.menu, menu) }
    }
}

/** The Safe or the bin, among the tiles. */
@Composable
fun PlaceTile(name: String, detail: String, icon: ImageVector, onOpen: () -> Unit, modifier: Modifier = Modifier, target: Boolean = false, menu: (@Composable () -> Unit)? = null) {
    TileFrame(target, null, modifier.clickable(onClick = onOpen)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(0.92f).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center
        ) { Icon(icon, contentDescription = null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        TileText(name, detail) { menu?.invoke() }
    }
}

@Composable
private fun TileFrame(target: Boolean, marked: Boolean?, modifier: Modifier, content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(16.dp), color = if (target || marked == true) colors.primaryContainer else Color.Transparent,
        border = if (target) BorderStroke(2.dp, colors.primary) else null
    ) { Column(Modifier.clip(RoundedCornerShape(16.dp)).then(modifier).padding(4.dp)) { content() } }
}

@Composable
private fun TileText(name: String, detail: String, menu: @Composable () -> Unit) {
    Text(name, style = MaterialTheme.typography.bodyMedium.asWritten, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 6.dp))
    // Beside the menu there is no room for large text: then it stands above it.
    val large = isTextLarge()
    @Composable
    fun Detail(modifier: Modifier) = Text(
        detail, modifier, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = if (large) 2 else 1, overflow = TextOverflow.Ellipsis
    )
    if (large) Detail(Modifier.padding(start = 4.dp))
    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(start = 4.dp), Arrangement.End, Alignment.CenterVertically) {
        if (!large) Detail(Modifier.weight(1f))
        // A little narrower than usual; touching beside it still counts.
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 40.dp) { menu() }
    }
}

/** A document or folder as a row of a list. [detail] takes the place of the pages and type. */
@Composable
fun DocRow(doc: Doc, tree: DocTree, library: Library, look: DocLook, modifier: Modifier = Modifier, detail: (@Composable () -> Unit)? = null) {
    val menu = remember { mutableStateOf(false) }
    PlaceRow(
        docTitle(doc), doc.detail(tree, long = true), modifier.tap(look, menu::value::set), look.marked == true || look.target, detail,
        picture = {
            Box {
                DocPicture(doc, tree, library, Modifier.size(48.dp, 56.dp), icon = 24.dp)
                if (look.marked != null) Mark(look.marked, Modifier.align(Alignment.Center))
            }
        }
    ) {
        Marks(doc)
        if (look.marked == null) {
            if (!doc.isFolder) look.onStar?.let { StarButton(doc, it) }
            DocMenuButton(doc, look.menu, menu)
        }
    }
}

/** A row of the list with [picture] before the name; the Safe and the bin are drawn with it too. */
@Composable
fun PlaceRow(
    name: String, detail: String, modifier: Modifier = Modifier, marked: Boolean = false, content: (@Composable () -> Unit)? = null,
    picture: @Composable () -> Unit, end: @Composable () -> Unit
) = Surface(shape = RoundedCornerShape(12.dp), color = if (marked) MaterialTheme.colorScheme.primaryContainer else Color.Transparent) {
    Row(Modifier.clip(RoundedCornerShape(12.dp)).then(modifier).fillMaxWidth().padding(start = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        picture()
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge.asWritten, maxLines = 2, overflow = TextOverflow.Ellipsis)
            content?.invoke() ?: Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = if (isTextLarge()) 2 else 1, overflow = TextOverflow.Ellipsis)
        }
        end()
    }
}

private fun Modifier.tap(look: DocLook, showMenu: (Boolean) -> Unit): Modifier =
    if (look.marked != null) toggleable(look.marked, role = Role.Checkbox) { look.onMark() }
    else clickable { if (look.tapIsMenu) showMenu(true) else look.onOpen() }

/** A lock and a reminder show as small signs. */
@Composable
private fun Marks(doc: Doc, modifier: Modifier = Modifier) {
    if (doc.lock == null && doc.reminder == null) return
    Row(modifier, Arrangement.spacedBy(4.dp)) {
        if (doc.lock != null) Sign(Icons.Filled.Lock, "Locked")
        doc.reminder?.let { ReminderSign(it) }
    }
}

/** Red once the reminder has passed. Looks again when the user comes back to PrintJet: it may have rung meanwhile. */
@Composable
private fun ReminderSign(reminder: Reminder) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LifecycleResumeEffect(Unit) {
        now = System.currentTimeMillis()
        onPauseOrDispose {}
    }
    if (reminder.left(now) != null) Sign(Icons.Outlined.Alarm, "Has a reminder")
    else Sign(Icons.Outlined.Alarm, "Its reminder has passed", MaterialTheme.colorScheme.error)
}

@Composable
private fun Sign(icon: ImageVector, what: String, color: Color = MaterialTheme.colorScheme.onSurface) = Box(
    Modifier.size(24.dp).background(MaterialTheme.colorScheme.surface, CircleShape), contentAlignment = Alignment.Center
) { Icon(icon, contentDescription = what, Modifier.size(15.dp), tint = color) }

@Composable
private fun Mark(marked: Boolean, modifier: Modifier) = Box(modifier.size(26.dp).background(MaterialTheme.colorScheme.surface, CircleShape), contentAlignment = Alignment.Center) {
    Icon(
        if (marked) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked, contentDescription = null, Modifier.size(24.dp),
        tint = if (marked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun StarButton(doc: Doc, onStar: () -> Unit, modifier: Modifier = Modifier) = IconButton(onClick = onStar, modifier) {
    Box(Modifier.size(28.dp).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f), CircleShape), contentAlignment = Alignment.Center) {
        Icon(
            if (doc.starred) Icons.Filled.Star else Icons.Outlined.StarOutline,
            contentDescription = if (doc.starred) "Take the star off ${doc.name}" else "Star ${doc.name}", Modifier.size(20.dp),
            tint = if (doc.starred) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun DocMenuButton(doc: Doc, menu: () -> List<DocAction>, open: MutableState<Boolean>) = Box {
    IconButton(onClick = { open.value = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "Menu of ${doc.name}", Modifier.size(20.dp)) }
    ActionMenu(open.value, { open.value = false }, menu)
}

/** The entries of rememberDocActions as a menu. */
@Composable
fun ActionMenu(open: Boolean, onDismiss: () -> Unit, menu: () -> List<DocAction>) {
    DropdownMenu(expanded = open, onDismissRequest = onDismiss) {
        for (a in remember(menu) { menu() }) DropdownMenuItem(
            text = { Text(a.title) }, leadingIcon = { Icon(a.icon, contentDescription = null) }, onClick = { onDismiss(); a.run() }
        )
    }
}
