package app.printjet.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.printjet.files.FilesModel

/** Home: the documents used last, with their menu, and the way to all of them. Nothing while there are none. */
@Composable
fun RecentDocs(model: FilesModel, host: ToolHost, onAll: () -> Unit) {
    val recent by model.recent.collectAsState()
    val actions = rememberDocActions(model, host)
    val (tree, docs) = recent ?: return
    if (docs.isEmpty()) return
    Column {
        SectionHeader("Recent documents") {
            TextButton(onClick = { model.show(null); model.search(null); model.openFolder(FilesModel.RECENT); onAll() }) { Text("See all") }
        }
        val row = rememberLazyListState()
        StayAtStart(docs.first().id, { !row.canScrollBackward }) { row.requestScrollToItem(0) }
        LazyRow(state = row, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(docs, key = { it.id }) { doc ->
                DocTile(
                    doc, tree, model.library,
                    DocLook(onOpen = { host.show(doc.id) }, menu = { actions.menu(listOf(doc)) }, onStar = { model.star(doc) }), Modifier.width(112.dp)
                )
            }
        }
    }
}
