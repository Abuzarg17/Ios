package app.printjet

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.printjet.convert.Conversions
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Every few hours: ask the site for a newer build, download it and install it, but only when
 * PrintJet isn't on screen and no print job is running, because installing restarts the app.
 * When it can't or mustn't install alone, a notification says the version is ready.
 */
class UpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        handle(applicationContext, UpdateChecker.check(BuildConfig.VERSION_CODE)) { info ->
            UpdateInstall.quietly(applicationContext, info) { isUsed }
        }
    }

    companion object {
        private const val TAG = "PrintJet"
        private const val NAME = "printjet-auto-update"

        /** Installing closes PrintJet. */
        private val isUsed get() = UpdateChecker.foreground || UpdateInstall.isBusy || PrintRunner.busy || PrintJobs.running || Conversions.running

        /** What to do about [found]; [install] downloads and installs it, and throws when that fails. */
        internal fun handle(ctx: Context, found: UpdateCheck, install: (UpdateInfo) -> Unit): Result {
            val info = when (found) {
                UpdateCheck.Failed -> return Result.success()
                // Maybe installed by hand since: nothing is waiting any more.
                UpdateCheck.UpToDate -> {
                    UpdateNotifications.cancelReady(ctx)
                    UpdateChecker.forget(ctx)
                    return Result.success()
                }
                is UpdateCheck.Newer -> found.info
            }
            val auto = UpdateChecker.autoUpdate(ctx)
            when {
                !auto || UpdateChecker.needsUser(ctx) == info.versionCode -> {
                    Log.i(TAG, "auto-update: ${info.versionName} available, waiting for the user")
                    UpdateNotifications.ready(ctx, info)
                }
                !UpdateChecker.canInstall(ctx) -> {
                    Log.i(TAG, "auto-update: ${info.versionName} available, but installs from PrintJet aren't allowed yet")
                    UpdateChecker.recordResult(ctx, "Version ${info.versionName} is available. Tap Update on Home to allow installing it.")
                    UpdateNotifications.ready(ctx, info)
                }
                isUsed -> {
                    Log.i(TAG, "auto-update: ${info.versionName} available, waiting until PrintJet is idle")
                    return Result.retry()
                }
                else -> {
                    Log.i(TAG, "auto-update: installing ${info.versionName}")
                    UpdateChecker.setInstalling(ctx, info)
                    try {
                        install(info)
                    } catch (e: Exception) {
                        Log.w(TAG, "auto-update failed", e)
                        return Result.retry()
                    }
                }
            }
            return Result.success()
        }

        /** Looks every 6 hours, also with automatic installs off: then it only says so. */
        fun schedule(context: Context) {
            val wm = WorkManager.getInstance(context)
            val request = PeriodicWorkRequestBuilder<UpdateWorker>(6, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .setRequiresBatteryNotLow(true)
                        .build()
                )
                .build()
            wm.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
