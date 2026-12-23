package app.printjet.ui

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.view.ViewGroup
import android.view.textclassifier.TextClassifier
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.printjet.Paper
import app.printjet.web.WebLink
import app.printjet.web.WebPageModel
import app.printjet.web.WebState
import java.io.File

/**
 * Print a web page: an address (filled in from the clipboard when it holds a link), Simplify
 * page, Pictures and Paper, then Preview, which opens the normal print screen with the pages.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WebPageScreen(web: WebPageModel, onBack: () -> Unit, onPrintFile: (File) -> Unit) {
    val address = web.address
    val options by web.options.collectAsState()
    val state by web.state.collectAsState()
    val view by web.view.collectAsState()
    val context = LocalContext.current
    var clipLink by remember { mutableStateOf<String?>(null) }
    val working = state is WebState.Working

    // A link on the clipboard: filled in when Android already knows it is a link (no paste
    // notice for a guess), otherwise offered as a Paste chip.
    LaunchedEffect(Unit) {
        if (web.address.isBlank()) {
            when (val c = clipboardLink(context, readNow = true)) {
                is Clip.Link -> web.address = c.url
                Clip.Maybe -> clipLink = ""
                Clip.None -> {}
            }
        }
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        TopAppBar(
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
            title = { Text("Web page", style = MaterialTheme.typography.titleLarge) },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
        )
        Box(Modifier.fillMaxWidth().height(3.dp)) {
            (state as? WebState.Working)?.let { w ->
                if (w.progress in 1..99) LinearProgressIndicator(progress = { w.progress / 100f }, modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        ToolBody(Modifier.weight(1f)) {
            (state as? WebState.Failed)?.let { MessageCard(it.message, web::clearError) }
            OutlinedTextField(
                value = address,
                onValueChange = { web.address = it; web.clearError() },
                label = { Text("Web address") },
                placeholder = { Text("example.com/page") },
                leadingIcon = { Icon(Icons.Outlined.Language, contentDescription = null) },
                trailingIcon = if (address.isNotEmpty() && !working) {
                    { IconButton(onClick = { web.address = "" }) { Icon(Icons.Outlined.Close, contentDescription = "Clear") } }
                } else null,
                singleLine = true,
                enabled = !working,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go, autoCorrectEnabled = false),
                keyboardActions = KeyboardActions(onGo = { web.render(onPrintFile) }),
                modifier = Modifier.fillMaxWidth()
            )
            if (clipLink != null && address.isBlank()) {
                AssistChip(
                    onClick = {
                        when (val c = clipboardLink(context, readNow = true, force = true)) {
                            is Clip.Link -> web.address = c.url
                            else -> clipLink = null
                        }
                    },
                    label = { Text("Paste link") },
                    leadingIcon = { Icon(Icons.Outlined.ContentPaste, contentDescription = null, modifier = Modifier.size(AssistChipDefaults.IconSize)) }
                )
            }
            Panel {
                Row2(
                    headline = "Simplify page",
                    supporting = "Only the article: no menus, ads or comments",
                    leading = { Icon(Icons.AutoMirrored.Outlined.Article, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                ) {
                    Switch(checked = options.simplify, onCheckedChange = { web.update(options.copy(simplify = it)) }, enabled = !working)
                }
                RowDivider()
                Row2(
                    headline = "Print pictures",
                    supporting = if (options.images) "Pictures are printed" else "Text only, saves ink",
                    leading = { Icon(Icons.Outlined.Image, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                ) {
                    Switch(checked = options.images, onCheckedChange = { web.update(options.copy(images = it)) }, enabled = !working)
                }
                RowDivider()
                OptionLine(Icons.Outlined.Description, "Paper size") {
                    MenuChoice(listOf(Paper.A4, Paper.LETTER, Paper.LEGAL, Paper.A5).map { it to it.label }, options.paper) {
                        web.update(options.copy(paper = it))
                    }
                }
            }
            Text(
                "The page is laid out on this paper the way your browser would print it, with a 1.3 cm (0.5 in) margin.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }
        ToolFooter(
            title = (state as? WebState.Working)?.stage?.let { "$it…" }
                ?: WebLink.normalize(address)?.let { WebLink.host(it) }
                ?: "No address yet",
            subtitle = listOfNotNull(options.paper.label, if (options.simplify) "Simplified" else null, if (!options.images) "No pictures" else null).joinToString(" · ")
        ) {
            if (working) {
                OutlinedButton(onClick = web::stop) { Text("Stop") }
            } else {
                Button(onClick = { web.render(onPrintFile) }, enabled = WebLink.normalize(address) != null) { Text("Preview") }
            }
        }
    }

    // The page being rendered, attached but outside the window: scripts and pictures run as for
    // a visible page, and nothing shows.
    view?.let { w ->
        Box(Modifier.offset(x = (-2000).dp).requiredSize(412.dp, 900.dp)) {
            AndroidView(
                factory = { (w.parent as? ViewGroup)?.removeView(w); w },
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

private sealed class Clip {
    data class Link(val url: String) : Clip()
    /** Text is on the clipboard, but Android hasn't said it's a link; reading it shows a notice. */
    data object Maybe : Clip()
    data object None : Clip()
}

/**
 * The link on the clipboard. On Android 12+ reading the clipboard shows "PrintJet pasted from
 * your clipboard", so it is read without a tap only when the system already classified the text
 * as a link; otherwise [Clip.Maybe] (show a Paste chip). [force] reads it (the chip was tapped).
 */
private fun clipboardLink(context: Context, readNow: Boolean, force: Boolean = false): Clip = runCatching {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val desc = cm.primaryClipDescription ?: return Clip.None
    if (!desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) && !desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_URILIST) &&
        !desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML)
    ) return Clip.None
    val knownLink = Build.VERSION.SDK_INT >= 31 &&
        desc.classificationStatus == ClipDescription.CLASSIFICATION_COMPLETE &&
        desc.getConfidenceScore(TextClassifier.TYPE_URL) >= 0.5f
    if (!force && Build.VERSION.SDK_INT >= 31 && !knownLink) return Clip.Maybe
    if (!readNow) return Clip.Maybe
    val text = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
    WebLink.normalize(text)?.let { Clip.Link(it) } ?: Clip.None
}.getOrDefault(Clip.None)
