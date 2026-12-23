package app.printjet.share

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.graphics.drawable.toBitmap
import app.printjet.eco.Eco
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.imports.Entry
import app.printjet.scan.ScanFiles
import androidx.core.os.bundleOf
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

// Where shared files go: other apps, the gallery, the phone's Downloads.

/** An app that takes the files; its [icon] is null if it has none that can be shown. */
class ShareApp(val component: ComponentName, val label: String, val icon: Bitmap?)

object ShareApps {

    private const val ICON = 144

    /** Android's own print service: printing is PrintJet's, and is among the places already. */
    private const val PRINTS = "com.android.bips"

    /** The apps that take files of this [type], by name, without PrintJet itself. Blocking. */
    fun find(context: Context, type: String, several: Boolean): List<ShareApp> {
        val pm = context.packageManager
        val send = Intent(if (several) Intent.ACTION_SEND_MULTIPLE else Intent.ACTION_SEND).setType(type)
        return pm.queryIntentActivities(send, PackageManager.MATCH_DEFAULT_ONLY)
            .map { it.activityInfo to it }
            .filter { (a, _) -> a.packageName != context.packageName && a.packageName != PRINTS && a.exported && (a.permission == null || ContextCompat.checkSelfPermission(context, a.permission) == PackageManager.PERMISSION_GRANTED) }
            .map { (a, r) -> ShareApp(ComponentName(a.packageName, a.name), r.loadLabel(pm).toString().ifBlank { a.packageName }, runCatching { r.loadIcon(pm).toBitmap(ICON, ICON) }.getOrNull()) }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
    }

    /** The packages that write emails. Others, such as chats, would send the text as a message of its own. */
    private fun mailApps(context: Context): Set<String> =
        context.packageManager.queryIntentActivities(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")), 0).map { it.activityInfo.packageName }.toSet()

    /**
     * Hands [files], which are in the shared folder, to [app], or to one still to be chosen: one is
     * sent as one, several together.
     */
    fun intent(context: Context, files: List<File>, subject: String, app: ComponentName? = null): Intent {
        val uris = files.map { ScanFiles.uriFor(context, it) }
        val send = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        send.type = ShareRules.commonType(files.map { it.extension })
        send.putExtra(Intent.EXTRA_SUBJECT, subject)
        if (app != null && app.packageName in mailApps(context)) send.putExtra(Intent.EXTRA_TEXT, ShareRules.mailText(files))
        send.clipData = ClipData.newUri(context.contentResolver, files[0].name, uris[0]).also { clip -> uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) } }
        return send.setComponent(app).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    /** Android's own share sheet for [send] with [files]; [ShareChosen] hears which app was taken, and counts the [pages] that need no paper. */
    fun chooser(context: Context, send: Intent, files: List<File>, pages: Int, what: String, docs: List<String>): Intent {
        val mailText = bundleOf(Intent.EXTRA_TEXT to ShareRules.mailText(files))
        val heard = Intent(context, ShareChosen::class.java).putExtra(ShareChosen.WHAT, what).putExtra(ShareChosen.DOCS, docs.toTypedArray())
            .putExtra(ShareChosen.FILES, files.map { it.path }.toTypedArray()).putExtra(ShareChosen.PAGES, pages)
        // Android adds the chosen app to it, so it has to be changeable.
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val sender = PendingIntent.getBroadcast(context, 0, heard, flags).intentSender
        val prints = context.packageManager.queryIntentActivities(Intent(send).setPackage(PRINTS), 0).map { ComponentName(it.activityInfo.packageName, it.activityInfo.name) }
        return Intent.createChooser(send, null, sender)
            .putExtra(Intent.EXTRA_REPLACEMENT_EXTRAS, bundleOf(*mailApps(context).map { it to mailText }.toTypedArray()))
            .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(*Entry.components(context), *prints.toTypedArray()))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

/** Notes what was shared with the app chosen in Android's share sheet. */
class ShareChosen : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_CHOSEN_COMPONENT, ComponentName::class.java) ?: return
        Recents.add(context, Recent(intent.getStringExtra(WHAT) ?: return, ShareTarget.APP, app))
        val docs = intent.getStringArrayExtra(DOCS).orEmpty().toList()
        val pages = intent.getIntExtra(PAGES, 0)
        heard.tryEmit(intent.getStringArrayExtra(FILES).orEmpty().map(::File))
        val done = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                markShared(context, docs)
                Eco.count(context, pages)
            } finally {
                // Null when it is called without a broadcast.
                done?.finish()
            }
        }
    }

    internal companion object {
        /** The files that an app was just chosen for. */
        val heard = MutableSharedFlow<List<File>>(extraBufferCapacity = 1)

        const val WHAT = "what"
        const val DOCS = "docs"
        const val FILES = "files"
        const val PAGES = "pages"
    }
}

/** My files can be filtered by what was shared, and has it among the recent documents. A failure here must not look like one of sharing. */
internal suspend fun markShared(context: Context, docs: List<String>) {
    val library = Library.of(context)
    for (id in docs) runCatching { library.update(id) { it.copy(shared = true, used = System.currentTimeMillis()) } }
}

/** Something that was shared before: [what] is as ShareRules.what says it, "ZIP with PDF"; [app] for ShareTarget.APP. */
data class Recent(val what: String, val target: ShareTarget, val app: ComponentName? = null)

/** The last targets, the newest first, and whether the share screen shows them. */
object Recents {

    private const val MOST = 3

    private fun prefs(context: Context) = context.getSharedPreferences("printjet-share", 0)

    fun all(context: Context): List<Recent> = runCatching {
        val a = JSONArray(prefs(context).getString("recent", "[]"))
        (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
            Recent(o.getString("what"), ShareTarget.valueOf(o.getString("target")), o.optString("app").ifEmpty { null }?.let(ComponentName::unflattenFromString))
        }
    }.getOrDefault(emptyList())

    fun add(context: Context, recent: Recent) {
        val now = (listOf(recent) + (all(context) - recent)).take(MOST)
        prefs(context).edit().putString("recent", JSONArray(now.map { JSONObject().put("what", it.what).put("target", it.target.name).putOpt("app", it.app?.flattenToString()) }).toString()).apply()
    }

    fun shown(context: Context): Boolean = prefs(context).getBoolean("show-recent", true)

    fun show(context: Context, on: Boolean) = prefs(context).edit().putBoolean("show-recent", on).apply()
}

/** A place on the phone that takes files without asking where: on Android 10 and later no permission is needed. */
enum class Shelf(private val folder: String, /** In it, a folder of PrintJet's own. */ private val album: String?, val title: String) {
    GALLERY(Environment.DIRECTORY_PICTURES, "PrintJet", "the album PrintJet"),
    DOWNLOADS(Environment.DIRECTORY_DOWNLOADS, null, "Downloads");

    /** Copies [files] there, all or none. Names that are taken get a number. Blocking. */
    suspend fun keep(context: Context, files: List<File>) {
        val undo = mutableListOf<() -> Unit>()
        try {
            for (f in files) {
                currentCoroutineContext().ensureActive()
                if (Build.VERSION.SDK_INT >= 29) insert(context, f, undo) else copy(context, f, undo)
            }
        } catch (e: Throwable) {
            undo.forEach { runCatching(it) }
            throw e
        }
    }

    @RequiresApi(29)
    private fun insert(context: Context, file: File, undo: MutableList<() -> Unit>) {
        val all: Uri = if (this == GALLERY) MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) else MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val cr = context.contentResolver
        val entry = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, Kind.mime(file.extension))
            put(MediaStore.MediaColumns.RELATIVE_PATH, listOfNotNull(folder, album).joinToString("/"))
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = cr.insert(all, entry) ?: error("The phone didn't take ${file.name}.")
        undo += { cr.delete(uri, null, null) }
        ScanFiles.copyTo(context, file, uri, paper = false)
        cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
    }

    @Suppress("DEPRECATION")
    private fun copy(context: Context, file: File, undo: MutableList<() -> Unit>) {
        val dir = Environment.getExternalStoragePublicDirectory(folder).let { if (album == null) it else File(it, album) }
        dir.mkdirs()
        val to = File(dir, ShareRules.free(file.name) { File(dir, it).exists() })
        undo += { to.delete() }
        file.copyTo(to)
        MediaScannerConnection.scanFile(context, arrayOf(to.path), arrayOf(Kind.mime(file.extension)), null)
    }
}
