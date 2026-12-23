package app.printjet

import android.content.Context
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.net.Uri
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import app.printjet.ai.Claude
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

data class UpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val apkUrl: String,
    val notes: String
)

/** What the download site said. */
sealed interface UpdateCheck {
    data class Newer(val info: UpdateInfo) : UpdateCheck
    data object UpToDate : UpdateCheck

    /** No answer: offline, or the site is down. */
    data object Failed : UpdateCheck
}

/**
 * Checks the download site for a newer build. PrintJet isn't on Play, so the prompt downloads
 * the APK and opens Android's installer, which always asks the user to confirm.
 */
object UpdateChecker {

    const val SITE = "https://printjet-sable.vercel.app"
    private const val TAG = "PrintJet"

    /**
     * Blocking. Asks [site] whether there is a newer release than [currentVersionCode]. A build
     * with the AI key never updates from the site: the builds there have no key, so Ask AI would
     * disappear.
     */
    fun check(currentVersionCode: Int, site: String = SITE): UpdateCheck = if (Claude.available) UpdateCheck.UpToDate else runCatching {
        val conn = URL("$site/version.json").openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 5_000
            conn.readTimeout = 5_000
            conn.useCaches = false
            parse(conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
        } finally {
            conn.disconnect()
        }
    }.fold(
        onSuccess = {
            Log.i(TAG, "update check: site has ${it.versionCode}, installed $currentVersionCode")
            if (it.versionCode > currentVersionCode) UpdateCheck.Newer(it) else UpdateCheck.UpToDate
        },
        onFailure = {
            Log.w(TAG, "update check failed", it)
            UpdateCheck.Failed
        }
    )

    fun parse(json: String): UpdateInfo {
        val j = JSONObject(json)
        val apk = j.getString("apk")
        return UpdateInfo(
            versionCode = j.getInt("versionCode"),
            versionName = j.getString("versionName"),
            apkUrl = if (apk.startsWith("https://")) apk else "$SITE/${apk.trimStart('/')}",
            notes = j.optString("notes", "")
        )
    }

    private fun folder(context: Context) = File(context.cacheDir, "updates")

    /** Blocking. Downloads the APK into the app cache, reporting percent done. One that is there already is taken as it is. */
    fun download(context: Context, info: UpdateInfo, onProgress: (Int) -> Unit): File {
        val dir = folder(context).apply { mkdirs() }
        val out = File(dir, "printjet-${info.versionName}-${info.versionCode}.apk")
        if (out.exists()) return out
        dir.listFiles()?.forEach { it.delete() }
        // Under another name until it is whole.
        val part = File(dir, "${out.name}.part")
        val conn = URL(info.apkUrl).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 30_000
            // As it is: the length wouldn't be known otherwise.
            conn.setRequestProperty("Accept-Encoding", "identity")
            val total = conn.contentLengthLong
            var done = 0L
            conn.inputStream.use { input ->
                part.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        done += n
                        if (total > 0) onProgress((done * 100 / total).toInt())
                    }
                }
            }
            if (total > 0 && done != total) throw IOException("the connection broke off")
        } finally {
            conn.disconnect()
        }
        // The login page of a Wi-Fi also answers.
        if (part.inputStream().use { it.read() != 'P'.code || it.read() != 'K'.code }) throw IOException("something else came. Does this Wi-Fi want you to log in?")
        if (!part.renameTo(out)) throw IOException("the file couldn't be kept")
        return out
    }

    /** Deletes what was downloaded: it is installed, or can't be. */
    fun forget(context: Context) {
        folder(context).listFiles()?.forEach { it.delete() }
    }

    /** Android 8+ requires the user to allow installs from PrintJet once. */
    fun canInstall(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

    fun openInstallPermission(context: Context) {
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
        )
    }

    /**
     * Installs [apk] over this app with a PackageInstaller session. On Android 12+ no prompt is
     * shown when PrintJet installed the current version itself (it is the installer of record);
     * otherwise Android asks once, and [UpdateReceiver] shows that screen. [onSession] gets the
     * session's number before any answer about it can come.
     */
    fun installSession(context: Context, apk: File, onSession: (Int) -> Unit = {}) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        onSession(id)
        // Earlier ones, which wait for an answer that nobody gave.
        runCatching { installer.mySessions.filter { it.sessionId != id }.forEach { runCatching { installer.abandonSession(it.sessionId) } } }
        installer.openSession(id).use { session ->
            session.openWrite("printjet.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val status = Intent(context, UpdateReceiver::class.java).setAction(UpdateReceiver.ACTION)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            session.commit(PendingIntent.getBroadcast(context, id, status, flags).intentSender)
        }
        Log.i(TAG, "update session $id committed (${apk.length()} bytes)")
    }

    // ---- automatic updates ----

    /** True while a PrintJet screen is visible; background installs wait until it isn't. */
    @Volatile
    var foreground = false

    private fun prefs(context: Context) = context.getSharedPreferences("printjet-updates", Context.MODE_PRIVATE)

    fun autoUpdate(context: Context): Boolean = prefs(context).getBoolean("auto", true)

    fun setAutoUpdate(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("auto", on).apply()
        UpdateWorker.schedule(context)
    }

    /** Keeps [info] while it is installed: the result arrives in [UpdateReceiver], often in a new process. */
    fun setInstalling(context: Context, info: UpdateInfo) {
        val json = JSONObject().put("versionCode", info.versionCode).put("versionName", info.versionName)
            .put("apk", info.apkUrl).put("notes", info.notes)
        prefs(context).edit().putString("installing", json.toString()).commit()
    }

    fun installing(context: Context): UpdateInfo? =
        prefs(context).getString("installing", null)?.let { runCatching { parse(it) }.getOrNull() }

    /** The version code of the last "is ready" notification, so each version is announced once. */
    fun announced(context: Context): Int = prefs(context).getInt("announced", 0)

    fun setAnnounced(context: Context, versionCode: Int) = prefs(context).edit().putInt("announced", versionCode).apply()

    /** A version that didn't install in the background: it waits for the user, and isn't downloaded again every few hours. */
    fun needsUser(context: Context): Int = prefs(context).getInt("needsUser", 0)

    fun setNeedsUser(context: Context, versionCode: Int) = prefs(context).edit().putInt("needsUser", versionCode).apply()

    /** Outcome of the last install session, shown in Settings. */
    fun recordResult(context: Context, message: String) = prefs(context).edit().putString("last", message).apply()

    fun lastResult(context: Context): String? = prefs(context).getString("last", null)

    fun install(context: Context, apk: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apk)
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        )
    }
}
