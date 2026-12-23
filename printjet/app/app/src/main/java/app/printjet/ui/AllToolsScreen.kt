package app.printjet.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** The tab of the page with all tools that was open last. */
object LastSection {
    private fun prefs(context: Context) = context.getSharedPreferences("printjet-tools", Context.MODE_PRIVATE)

    fun get(context: Context): Section = Section.here(context).let { here ->
        here.firstOrNull { it.name == prefs(context).getString("section", null) } ?: here.first()
    }

    fun set(context: Context, section: Section) = prefs(context).edit().putString("section", section.name).apply()
}

/** Every tool, in tabs, with what it is for; and tips on some of them. */
@Composable
fun AllToolsScreen(section: Section, onSection: (Section) -> Unit, onStart: (Action) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val sections = remember { Section.here(context) }
    val actions = remember(section) { section.actions(context) }
    val tips = remember { Tips(context) }
    // Each tab starts at its top.
    val list = rememberSaveable(section, saver = LazyListState.Saver) { LazyListState() }
    ToolScaffold("All tools", onBack, actions = {
        TextButton(onClick = { tips.show(!tips.anyOpen); list.requestScrollToItem(0) }) { Text(if (tips.anyOpen) "Hide tips" else "Show tips") }
    }) {
        ScrollableTabRow(sections.indexOf(section), containerColor = MaterialTheme.colorScheme.background, edgePadding = 8.dp, divider = {}) {
            sections.forEach { s ->
                Tab(selected = s == section, onClick = { onSection(s) }, text = { Text(s.tab, maxLines = 1) }, unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        key(section) {
            WithSidePadding { side -> LazyColumn(Modifier.fillMaxSize(), list, PaddingValues(horizontal = side, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                tips.of(section).takeIf { it.isNotEmpty() }?.let { t -> item(key = "tips") { TipCard(t, tips::close, onStart) } }
                item(key = "tools") {
                    Panel {
                        actions.forEachIndexed { i, a ->
                            if (i > 0) RowDivider()
                            ToolRow(a, onStart)
                        }
                    }
                }
            } }
        }
    }
}
