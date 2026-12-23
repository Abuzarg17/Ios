package app.printjet.ui

import android.content.Context
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

private fun hints(context: Context) = context.getSharedPreferences("printjet-hints", Context.MODE_PRIVATE)

/** The user has found what the [Hint] with this [key] is about: it isn't shown again. */
fun closeHint(context: Context, key: String) = hints(context).edit().putBoolean(key, true).apply()

/**
 * A line that helps the first time on a screen, until it is closed; then never again. [key] is
 * its name in the preferences. Close stands at the left, where no round + can lie over it.
 */
@Composable
fun Hint(key: String, text: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var open by remember(key) { mutableStateOf(!hints(context).getBoolean(key, false)) }
    if (open) Panel(modifier) {
        Row(Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp)) {
            Icon(Icons.Outlined.Info, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
        TextButton(onClick = { closeHint(context, key); open = false }, modifier = Modifier.padding(start = 36.dp)) {
            Text("Close", Modifier.semantics { contentDescription = "Close hint" })
        }
    }
}
