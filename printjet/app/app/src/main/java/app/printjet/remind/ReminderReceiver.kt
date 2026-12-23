package app.printjet.remind

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * A reminder's alarm goes off, or alarms have to be set again: Android drops them when the phone
 * restarts, and they may change when PrintJet is updated, the clock or time zone is set, or exact
 * alarms are allowed.
 */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        // Reading the library is disk work: off the main thread.
        val result: PendingResult? = goAsync()
        Thread {
            try {
                val alarm = intent.data?.takeIf { it.scheme == "printjet-reminder" }
                if (alarm != null) Reminders.ring(app, alarm) else Reminders.setAll(app)
            } finally {
                result?.finish()
            }
        }.start()
    }
}
