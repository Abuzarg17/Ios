package app.printjet.widget

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import app.printjet.QuickAction

/**
 * Quick Settings tiles: "Test page" and "Print photos". A tap opens PrintJet on that action
 * (the test page preview, or the photo picker); nothing prints until Print is tapped there.
 * The subtitle (Android 10+) shows the printer's state from [WidgetStore].
 */
abstract class PrintTileService(private val action: QuickAction) : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        tile.state = Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= 29) tile.subtitle = subtitle(WidgetStore.read(this))
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) unlockAndRun { open() } else open()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun open() {
        val intent = action.intent(this)
        runCatching {
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(
                    PendingIntent.getActivity(this, action.ordinal, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                )
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
        }.onFailure { Log.w("PrintJet", "tile couldn't open PrintJet: ${it.message}") }
    }

    companion object {
        /** "Ready", "Ink low", "No printer": a few words under the tile's label. */
        fun subtitle(s: WidgetSnapshot): String = when {
            s.printerName == null -> "PrintJet"
            s.jobRunning -> "Printing"
            s.state == GlanceState.READY && s.markers.any { it.isLow || it.isEmpty } ->
                if (s.markers.filter { it.isLow || it.isEmpty }.all { it.isToner }) "Toner low" else "Ink low"
            else -> s.state.label
        }
    }
}

class TestPageTileService : PrintTileService(QuickAction.TEST_PAGE)

class PhotosTileService : PrintTileService(QuickAction.PHOTOS)
