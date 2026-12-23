package app.printjet

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log

/** Receives the result of [UpdateChecker.installSession]. */
class UpdateReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        Log.i(TAG, "update session status $status ${message.orEmpty()}")
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                // Android wants a confirmation. Show it only while PrintJet is on screen;
                // in the background the Update card asks again next time the app opens.
                @Suppress("DEPRECATION")
                val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                else intent.getParcelableExtra(Intent.EXTRA_INTENT)
                if (confirm != null && UpdateChecker.foreground) {
                    runCatching { context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                } else {
                    UpdateChecker.recordResult(context, "Downloaded. Open PrintJet and tap Update to finish.")
                    waitForUser(context)
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                UpdateChecker.recordResult(context, "Updated automatically.")
                UpdateChecker.installing(context)?.let { UpdateNotifications.updated(context, it) }
            }
            else -> {
                UpdateChecker.recordResult(context, "The last update didn't install: ${message ?: "status $status"}.")
                // On screen the user is there already, and may have said no.
                if (!UpdateChecker.foreground) waitForUser(context)
            }
        }
    }

    private fun waitForUser(context: Context) {
        val info = UpdateChecker.installing(context)?.takeIf { it.versionCode > BuildConfig.VERSION_CODE } ?: return
        UpdateChecker.setNeedsUser(context, info.versionCode)
        UpdateNotifications.ready(context, info)
    }

    companion object {
        const val ACTION = "app.printjet.UPDATE_STATUS"
        private const val TAG = "PrintJet"
    }
}
