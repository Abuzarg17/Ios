package app.printjet.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.CropSquare
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.printjet.pages.Crop
import app.printjet.pages.PagesEdit
import app.printjet.pages.PagesModel
import app.printjet.pages.Place
import app.printjet.pages.turned
import app.printjet.scan.Corners
import app.printjet.scan.PaperFinder
import app.printjet.scan.straightened
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Crop: a frame on the whole page, as turned. Several pages can be done in one go; nothing
 * changes before Done. The model keeps each page's steps, in points of the page as its file has it.
 */
@Composable
internal fun PageCrop(model: PagesModel, edit: PagesEdit, id: Long, busy: Boolean, message: String?) {
    val frames by model.frames.collectAsState()
    val index = edit.at(id).coerceAtLeast(0)
    val page = edit.pages[index]
    val whole = remember(page.part, page.turn) { page.copy(crop = null, size = null, fit = false, back = null) }
    val (w, h) = whole.shown
    val steps = frames[page.id].orEmpty()
    val start = page.crop?.corners ?: Corners.all(page.part.width, page.part.height)
    // While a finger drags, the frame isn't a step yet.
    var dragged by remember(page.id) { mutableStateOf<Corners?>(null) }
    val frame = dragged ?: (steps.lastOrNull() ?: start).turned(page.turn, page.part.width, page.part.height)
    val picture = rememberPicture(model, whole, LARGE)
    var preview by rememberSaveable { mutableStateOf(false) }
    var leaving by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    // A value and not a fun: Compose keeps a lambda that calls a local fun, with the steps of its first time.
    val step = { shown: Corners ->
        dragged = null
        // To the steps there are by then: Auto may have searched while a frame was drawn.
        model.framed(page.id, shown.turned((360 - page.turn) % 360, w, h))
    }
    val back = { if (frames.values.any { it.isNotEmpty() }) leaving = true else model.go(Place.One(page.id)) }
    BackHandler { back() }

    ToolScaffold("Crop", back, busy, actions = {
        TextButton(
            onClick = { model.crop(frames.filterValues { it.isNotEmpty() }.mapValues { it.value.last() }) { model.go(Place.One(page.id)) } },
            enabled = !busy && frames.values.any { it.isNotEmpty() }
        ) { Text("Done") }
    }) {
        message?.let { Box(Modifier.centredColumn().padding(horizontal = 16.dp, vertical = 4.dp)) { MessageCard(it) { model.say(null) } } }
        PagePanes(
            steps = { PageSteps(index, edit.pages.size) { model.see(edit.pages[it].id) } },
            page = { m ->
                Box(m) {
                    if (picture != null && preview) {
                        val cut by produceState<ImageBitmap?>(null, picture, frame) {
                            value = onMain { withContext(Dispatchers.Default) { runCatching { picture.asAndroidBitmap().straightened(frame.scaled(picture.width / w)).asImageBitmap() }.getOrNull() } }
                        }
                        cut?.let { ZoomPicture(it, "Page ${index + 1}, cropped", Modifier.fillMaxSize(), margin = 16.dp) }
                    } else if (picture != null) CropFrame(
                        picture, frame, { dragged = it }, Modifier.semantics { customActions = nudges(frame, w, h) { step(it) } },
                        "Page ${index + 1} with a frame", Size(w, h), onDone = { dragged?.let(step) }
                    )
                }
            }
        ) { beside ->
            val straight = Crop.isStraight(frame)
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when {
                        !straight -> "This frame is tilted: the page is straightened and becomes a picture. Its text can't be selected any more."
                        frame.takesAll(w, h) -> "Drag the corners or the sides."
                        else -> "What is outside the frame is hidden, not deleted from the file."
                    },
                    Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            ActionRow(beside) {
                ActionButton(Icons.Outlined.Fullscreen, "Expand", !busy && !frame.takesAll(w, h)) { step(Corners.all(w, h)) }
                ActionButton(Icons.Outlined.AutoFixHigh, "Auto", !busy && picture != null) {
                    scope.launch(Dispatchers.Main.immediate) {
                        val bitmap = picture?.asAndroidBitmap() ?: return@launch
                        val found = withContext(Dispatchers.Default) { runCatching { PaperFinder.find(bitmap) }.getOrNull() }
                        if (found == null) model.say("No edges of a sheet were found. Drag the frame by hand.") else step(found.scaled(w / bitmap.width))
                    }
                }
                ActionButton(Icons.AutoMirrored.Outlined.Undo, "Undo", !busy && steps.isNotEmpty()) { model.frames.value += page.id to steps.dropLast(1) }
                if (!straight) ActionButton(Icons.Outlined.CropSquare, "Make straight", !busy) { step(Crop.straight(frame)) }
                if (preview) ActionButton(Icons.Outlined.Edit, "Frame", !busy) { preview = false }
                else ActionButton(Icons.Outlined.Visibility, "Preview", !busy) { preview = true }
            }
        }
    }
    if (leaving) Ask("Leave without cropping?", "The frames you drew are lost.", "Leave", { leaving = false }, dismiss = "Stay") { model.leaveCrop(page.id) }
}

private fun Corners.takesAll(w: Float, h: Float) = all.zip(Corners.all(w, h).all).all { (a, b) -> (a - b).getDistance() < 1f }

/** What dragging does, for TalkBack: each side in or out by a twentieth of the page. */
private fun nudges(frame: Corners, w: Float, h: Float, onFrame: (Corners) -> Unit): List<CustomAccessibilityAction> =
    listOf(Grip.TOP to "top", Grip.BOTTOM to "bottom", Grip.LEFT to "left", Grip.RIGHT to "right").flatMap { (grip, name) ->
        val inwards = when (grip) {
            Grip.TOP -> Offset(0f, h / 20)
            Grip.BOTTOM -> Offset(0f, -h / 20)
            Grip.LEFT -> Offset(w / 20, 0f)
            else -> Offset(-w / 20, 0f)
        }
        listOf("Cut more at the $name" to inwards, "Cut less at the $name" to -inwards).map { (label, by) ->
            CustomAccessibilityAction(label) { onFrame(frame.pulled(grip, by, Size(w, h), minOf(w, h) / 20)); true }
        }
    }
