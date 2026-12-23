package app.printjet

import android.content.Context
import android.content.Intent

/**
 * What a Home Screen widget button or a Quick Settings tile asks PrintJet to do when it opens.
 * They are explicit intents to [MainActivity] with one of these actions, so the manifest needs no
 * intent filter. Another app could still send one (MainActivity is exported as the launcher), but
 * each only opens a picker or a preview that the user then confirms, so nothing prints unasked.
 */
enum class QuickAction(val action: String, val label: String) {
    PHOTOS("app.printjet.action.QUICK_PHOTOS", "Photos"),
    DOCUMENTS("app.printjet.action.QUICK_DOCUMENTS", "Docs"),
    TEST_PAGE("app.printjet.action.QUICK_TEST_PAGE", "Test page"),
    SCAN("app.printjet.action.QUICK_SCAN", "Scan");

    /**
     * CLEAR_TOP with SINGLE_TOP: PrintJet's one activity gets the action in onNewIntent even
     * when a picker it opened is still on top, instead of a second PrintJet (and a second
     * AppModel) starting over the picker.
     */
    fun intent(context: Context): Intent =
        Intent(context, MainActivity::class.java)
            .setAction(action)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    companion object {
        fun from(intent: Intent?): QuickAction? = intent?.action?.let { a -> entries.firstOrNull { it.action == a } }
    }
}
