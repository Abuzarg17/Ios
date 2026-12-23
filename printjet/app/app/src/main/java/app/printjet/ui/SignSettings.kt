package app.printjet.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import app.printjet.sign.SignatureModel

/** Settings: the saved signatures. */
@Composable
fun SignSettings(onOpen: () -> Unit) {
    val model: SignatureModel = viewModel()
    val count = model.saved?.size
    Panel {
        Row2(
            "Signatures", when (count) { null -> null; 0 -> "None saved yet"; 1 -> "1 saved on this phone"; else -> "$count saved on this phone" },
            leading = { Icon(Icons.Outlined.Draw, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
            onClick = onOpen
        )
    }
}

/**
 * The list in place of Settings, and in its place whatever makes a new one. What is being made
 * stays when another tab is opened meanwhile; only Back ends it.
 */
@Composable
fun SignaturesPage(onBack: () -> Unit) {
    val model: SignatureModel = viewModel()
    val pen = rememberPen(model, closes = false)
    LaunchedEffect(Unit) { if (model.making == null) model.listOpened() }
    val leave = { model.close(); onBack() }
    BackHandler(enabled = model.making == null, onBack = leave)
    // The bar with the tabs has made room for Android's own already.
    AdaptiveBox(Modifier.fillMaxSize().consumeWindowInsets(WindowInsets.navigationBars)) { layout ->
        ProvideWindowLayout(layout) {
            val making = model.making
            if (making != null) SignatureMaker(model, making)
            else ToolScaffold("Signatures", leave, model.busy != null) {
                SignatureList(model, onUse = null, onExport = pen.export, onNew = pen.start, Modifier.weight(1f))
            }
        }
    }
}
