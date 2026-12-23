package app.printjet.ui

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.lifecycle.LifecycleOwner

/** True while another screen lies over this one ([BackLayer]), or the app's lock screen: what plays or asks something here waits. */
val LocalCovered = compositionLocalOf { false }

/**
 * One of PrintJet's screens that lie over each other: the tabs, the passport maker, a tool, the
 * print screen. While another one lies over it ([covered]), no `BackHandler` inside it hears Back.
 *
 * Android gives Back to the handler added last. That is usually the screen on top, but not after
 * Android restarted PrintJet: then all of them are added at once, a folder of My files after the
 * tool that covers it.
 */
@Composable
fun BackLayer(covered: Boolean, content: @Composable () -> Unit) {
    val owner = checkNotNull(LocalOnBackPressedDispatcherOwner.current)
    val nobody = remember(owner) {
        object : OnBackPressedDispatcherOwner, LifecycleOwner by owner {
            override val onBackPressedDispatcher = OnBackPressedDispatcher(null)
        }
    }
    CompositionLocalProvider(
        LocalOnBackPressedDispatcherOwner provides if (covered) nobody else owner,
        LocalCovered provides (covered || LocalCovered.current),
        content = content
    )
}
