package app.printjet.widget

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.printjet.InkTanks
import app.printjet.IppPrinter
import app.printjet.PrintJobs
import app.printjet.PrinterNames
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Asks the remembered printer for its state and ink (one IPP Get-Printer-Attributes, no Wi-Fi
 * scan) and redraws the widgets. Runs every 30 minutes while a widget is placed, and once a few
 * seconds after each job. Retrying isn't needed: the next run asks again.
 */
class WidgetWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        val snap = WidgetStore.read(ctx)
        val host = snap.host
        when {
            host == null -> WidgetStore.update(ctx) { it.withoutStaleJob(PrintJobs.running) }
            !onLocalNetwork(ctx) -> WidgetStore.update(ctx) { it.withoutStaleJob(PrintJobs.running).copy(state = GlanceState.NOT_ON_WIFI) }
            else -> {
                val facts = runCatching { IppPrinter.lookup(host, snap.port, snap.pathHint) }.getOrNull()
                    ?.let { it.copy(markers = InkTanks.withoutFalseFull(it.markers, listOf(snap.printerModel))) }
                Log.i(TAG, "widget status: ${snap.printerName} -> ${facts?.state ?: "no answer"}, ${facts?.markers?.size ?: 0} supplies")
                WidgetStore.update(ctx) { s ->
                    // The printer changed while this ran; that change wins.
                    if (s.printerKey != snap.printerKey) s
                    else s.withoutStaleJob(PrintJobs.running).nowAnsweredBy(facts, PrinterNames(ctx)::ofUuid).withFacts(facts)
                }
            }
        }
        PrinterWidgets.renderNow(ctx)
        Result.success()
    }

    companion object {
        private const val TAG = "PrintJet"
        internal const val PERIODIC = "printjet-widget-status"
        internal const val SOON = "printjet-widget-status-now"

        /** Wi-Fi or Ethernet: where a home printer can be reached. */
        fun onLocalNetwork(context: Context): Boolean {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
            return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        }

        /**
         * Every 30 minutes while a widget is on the Home Screen.
         *
         * Neither request has a network constraint, on purpose: WorkManager's CONNECTED means a
         * *validated* internet connection (JobScheduler's rule too), so a home Wi-Fi whose
         * internet is down would never be checked, and with no network at all the widget would
         * keep saying Ready. The printer is on the LAN, and [doWork] says "Not on Wi-Fi" itself.
         */
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<WidgetWorker>(30, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
        }

        /** Once, shortly: after a job, or when a widget is first placed. */
        fun refreshSoon(context: Context, delaySeconds: Long = 8) {
            if (!PrinterWidgets.anyPlaced(context)) return
            val request = OneTimeWorkRequestBuilder<WidgetWorker>()
                .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(SOON, ExistingWorkPolicy.REPLACE, request)
        }
    }
}
