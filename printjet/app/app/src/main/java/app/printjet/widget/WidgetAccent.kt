package app.printjet.widget

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.glance.color.ColorProvider
import androidx.glance.unit.ColorProvider
import app.printjet.Appearance
import app.printjet.AppearanceStore
import app.printjet.R
import app.printjet.ui.AccentSchemes

/**
 * The widgets' accent (the printer badge, the shortcut buttons, "Printing"): the colour chosen
 * in Settings → Appearance, day and night like the rest of the widget. The launcher draws
 * widgets, so the phone's light or dark setting picks the side, not the app's.
 */
internal data class WidgetAccent(
    val primary: ColorProvider,
    val primaryContainer: ColorProvider,
    val onPrimaryContainer: ColorProvider
) {
    companion object {
        fun of(appearance: Appearance, sdk: Int = Build.VERSION.SDK_INT): WidgetAccent {
            if (appearance.usesWallpaper(sdk)) return Wallpaper
            val day = AccentSchemes.light(appearance.accent)
            val night = AccentSchemes.dark(appearance.accent)
            return WidgetAccent(
                ColorProvider(day = day.primary, night = night.primary),
                ColorProvider(day = day.primaryContainer, night = night.primaryContainer),
                ColorProvider(day = day.onPrimaryContainer, night = night.onPrimaryContainer)
            )
        }

        /**
         * The wallpaper's colours: resources pointing at the system's (res/values-v31 and -v34),
         * resolved by the launcher, so a new wallpaper or dark theme shows without a redraw.
         */
        private val Wallpaper = WidgetAccent(
            ColorProvider(R.color.widget_wallpaper_primary),
            ColorProvider(R.color.widget_wallpaper_primary_container),
            ColorProvider(R.color.widget_wallpaper_on_primary_container)
        )
    }
}

/** PrintJet's blue unless [WidgetTheme] says otherwise (tests draw the content without it). */
internal val LocalWidgetAccent = staticCompositionLocalOf { WidgetAccent.of(Appearance()) }

/** The widget content in the accent from Settings → Appearance; recomposes when it changes. */
@Composable
internal fun WidgetTheme(content: @Composable () -> Unit) {
    val appearance by AppearanceStore.state.collectAsState()
    val accent = remember(appearance.accent, appearance.wallpaper) { WidgetAccent.of(appearance) }
    CompositionLocalProvider(LocalWidgetAccent provides accent, content = content)
}
