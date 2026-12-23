package app.printjet.imports

import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import app.printjet.AppearanceStore
import app.printjet.R
import app.printjet.files.Doc
import app.printjet.files.Library
import app.printjet.scan.ScanFiles
import app.printjet.systemBars
import app.printjet.ui.AppLock
import app.printjet.ui.PickScreen
import app.printjet.ui.PrintJetTheme
import java.io.File
import java.util.UUID

/**
 * PrintJet as a source of files: another app asks for one ("Attach a document"), the user takes it
 * from My files, and that app may read this one file and nothing else.
 */
class PickActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val look = AppearanceStore.read(this)
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        look.isDark(night).let { systemBars(it, getColor(if (it) R.color.window_dark else R.color.window_light)) }
        val types = wanted(intent)
        val several = intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)
        setContent {
            val dark = look.isDark(isSystemInDarkTheme())
            PrintJetTheme(darkTheme = dark, accent = look.accent, wallpaper = look.wallpaper) {
                val background = MaterialTheme.colorScheme.background
                SideEffect { systemBars(dark, background.toArgb()) }
                Surface(Modifier.fillMaxSize(), color = background) {
                    AppLock { PickScreen(fits = { fits(it, types) }, several = several, onCancel = ::finish, onFiles = ::give) }
                }
            }
        }
    }

    private fun give(files: List<File>) {
        setResult(RESULT_OK, answer(this, files))
        finish()
    }

    companion object {
        /** The types the other app asks for; it may name several, or only a group such as image. */
        fun wanted(intent: Intent): List<String> =
            intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.filterNotNull()?.takeIf { it.isNotEmpty() } ?: listOf(intent.type ?: "*/*")

        fun fits(doc: Doc, types: List<String>): Boolean = types.any { ClipDescription.compareMimeTypes(doc.mime, it) }

        /**
         * Copies for the other app, which reads them when it likes: a document may be changed or
         * deleted here meanwhile, and nothing in My files itself can be reached. Blocking.
         */
        fun copies(context: Context, library: Library, docs: List<Doc>): List<File> {
            clearOld(context)
            val dir = File(context.cacheDir, "picked")
            val made = mutableListOf<File>()
            try {
                return docs.map { doc ->
                    val folder = File(dir, UUID.randomUUID().toString()).apply { mkdirs() }
                    made += folder
                    library.fileOf(doc).copyTo(File(folder, doc.fileName))
                }
            } catch (e: Exception) {
                made.forEach { it.deleteRecursively() }
                throw e
            }
        }

        /** Nobody reads a file any more that was handed out a day ago. Blocking. */
        fun clearOld(context: Context) {
            File(context.cacheDir, "picked").listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > DAY }?.forEach { it.deleteRecursively() }
        }

        private const val DAY = 24 * 60 * 60 * 1000L

        /** The answer to the other app: the files' addresses, to read only. */
        fun answer(context: Context, files: List<File>): Intent {
            val uris: List<Uri> = files.map { ScanFiles.uriFor(context, it) }
            val clip = ClipData.newUri(context.contentResolver, files.first().name, uris.first())
            uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
            return Intent().apply {
                if (uris.size == 1) setDataAndType(uris.single(), context.contentResolver.getType(uris.single()))
                clipData = clip
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }
}
