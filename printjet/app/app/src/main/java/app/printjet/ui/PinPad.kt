package app.printjet.ui

import android.content.Context
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Backspace
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.printjet.lock.Locks
import app.printjet.lock.Pins
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What has been typed on a [PinPad]. */
@Stable
internal class PinEntry {
    var typed by mutableStateOf("")

    /** The fourth digit is in: it is being checked, and more digits don't count. */
    var checking by mutableStateOf(false)

    /** What was wrong with the last one. */
    var problem by mutableStateOf<String?>(null)
    var misses by mutableIntStateOf(0)
}

/**
 * Four dots and PrintJet's own number keys, below [title] and [note]. After the fourth digit
 * [check] gets the PIN; it answers what is wrong with it, or null, and then [onRight] is called.
 * [onFingerprint] adds a key for the phone's prompt. [below] stands under the keys. Tries are
 * counted under [key], and too many wrong ones bring a wait ([Locks.tried]).
 */
@Composable
internal fun PinPad(
    title: String,
    note: String?,
    entry: PinEntry,
    check: suspend (String) -> String?,
    onRight: (String) -> Unit,
    modifier: Modifier = Modifier,
    key: String? = null,
    onFingerprint: (() -> Unit)? = null,
    keySize: Dp = 60.dp,
    below: @Composable ColumnScope.() -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latestCheck by rememberUpdatedState(check)
    val latestRight by rememberUpdatedState(onRight)
    val shake = remember { Animatable(0f) }
    val locks = remember { Locks.of(context) }
    fun waits() = key?.let(locks::waits) ?: 0
    var left by remember(key) { mutableLongStateOf(waits()) }

    // Also when a wait shows up that another window brought.
    LaunchedEffect(key, entry.misses, left > 0) {
        left = waits()
        while (left > 0) {
            delay(minOf(left, 1000))
            left = waits()
        }
    }
    LaunchedEffect(entry.misses) {
        if (entry.misses == 0) return@LaunchedEffect
        shake.animateTo(0f, keyframes {
            durationMillis = 400
            listOf(-14f, 14f, -10f, 10f, -5f).forEachIndexed { i, x -> x at 65 * (i + 1) }
        })
    }

    fun type(digit: Char) {
        if (entry.checking || left > 0 || entry.typed.length >= Pins.LENGTH) return
        entry.typed += digit
        entry.problem = null
        if (entry.typed.length < Pins.LENGTH) return
        entry.checking = true
        scope.launch(Dispatchers.Main.immediate) {
            try {
                val pin = entry.typed
                // Time to see the last dot.
                delay(200)
                // Another window may have used up the tries.
                left = waits()
                if (left > 0) return@launch
                val problem = latestCheck(pin)
                if (key != null) withContext(NonCancellable) { locks.tried(key, right = problem == null) }
                entry.typed = ""
                entry.problem = problem
                if (problem == null) latestRight(pin) else {
                    entry.misses++
                    buzz(context)
                }
            } finally {
                entry.typed = ""
                entry.checking = false
            }
        }
    }

    val head: @Composable () -> Unit = {
        Column(Modifier.widthIn(max = 320.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
            note?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            }
            Spacer(Modifier.height(20.dp))
            Dots(entry.typed.length, Modifier.offset { IntOffset(shake.value.dp.toPx().roundToInt(), 0) })
            // Its line is there from the start, so the keys don't move when it is used.
            Text(
                if (left > 0) "Too many wrong PINs. Try again in ${about(left)}." else entry.problem.orEmpty(),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center,
                modifier = Modifier.padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Assertive }
            )
        }
    }
    // Number pads run from left to right in every language.
    val keys: @Composable () -> Unit = { CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (row in listOf("123", "456", "789")) Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                for (d in row) DigitKey(d, keySize, left == 0L) { type(d) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                Box(Modifier.size(keySize), contentAlignment = Alignment.Center) {
                    if (onFingerprint != null) IconButton(onClick = onFingerprint, enabled = !entry.checking, modifier = Modifier.size(keySize)) {
                        Icon(Icons.Outlined.Fingerprint, contentDescription = "Use fingerprint or face", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(30.dp))
                    }
                }
                DigitKey('0', keySize, left == 0L) { type('0') }
                Box(Modifier.size(keySize), contentAlignment = Alignment.Center) {
                    if (entry.typed.isNotEmpty()) IconButton(onClick = { if (!entry.checking) entry.typed = entry.typed.dropLast(1) }, modifier = Modifier.size(keySize)) {
                        Icon(Icons.AutoMirrored.Outlined.Backspace, contentDescription = "Delete the last digit")
                    }
                }
            }
        }
    } }

    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        // A phone on its side: the keys stand beside the dots.
        if (maxWidth > maxHeight && maxWidth >= 480.dp) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                head()
                below()
            }
            Box(Modifier.verticalScroll(rememberScrollState())) { keys() }
        } else Column(Modifier.verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
            head()
            keys()
            below()
        }
    }
}

@Composable
private fun Dots(filled: Int, modifier: Modifier) {
    Row(
        modifier.clearAndSetSemantics {
            contentDescription = "$filled of ${Pins.LENGTH} digits entered"
            liveRegion = LiveRegionMode.Polite
        },
        horizontalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        repeat(Pins.LENGTH) { i ->
            val dot = Modifier.size(14.dp).clip(CircleShape)
            Box(if (i < filled) dot.background(MaterialTheme.colorScheme.primary) else dot.border(1.5.dp, MaterialTheme.colorScheme.outline, CircleShape))
        }
    }
}

@Composable
private fun DigitKey(digit: Char, size: Dp, enabled: Boolean, onClick: () -> Unit) {
    Surface(onClick = onClick, enabled = enabled, shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.size(size).alpha(if (enabled) 1f else 0.4f).semantics { role = Role.Button }) {
        Box(contentAlignment = Alignment.Center) { Text("$digit", style = MaterialTheme.typography.headlineSmall, maxLines = 1) }
    }
}

/** [ms] in words that change seldom: TalkBack reads them out each time they do. */
private fun about(ms: Long): String {
    val seconds = (ms + 999) / 1000
    val minutes = (seconds + 59) / 60
    return if (seconds > 60) "$minutes minutes" else if (seconds > 50) "1 minute" else "${(seconds + 9) / 10 * 10} seconds"
}

private fun buzz(context: Context) {
    runCatching { context.getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createOneShot(300, VibrationEffect.DEFAULT_AMPLITUDE)) }
}
