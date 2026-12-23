package app.printjet.imports

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import app.printjet.scan.ScanFiles
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import java.io.File

/** Which app opens PDFs on this phone. Android has no screen for that choice: it is made where a PDF is opened. */
sealed interface PdfApp {
    data object Ours : PdfApp
    data object NotChosen : PdfApp
    data class Other(val name: String, val packageName: String) : PdfApp

    companion object {
        private fun view() = Intent(Intent.ACTION_VIEW).addCategory(Intent.CATEGORY_DEFAULT)

        fun now(context: Context): PdfApp {
            val pm = context.packageManager
            val found = pm.resolveActivity(view().setDataAndType(Uri.parse("content://${context.packageName}/any.pdf"), "application/pdf"), 0)?.activityInfo ?: return NotChosen
            val apps = pm.queryIntentActivities(view().setDataAndType(Uri.parse("content://${context.packageName}/any.pdf"), "application/pdf"), 0).map { it.activityInfo.packageName }
            return when (found.packageName) {
                context.packageName -> Ours
                // Android's own list of apps to choose from.
                !in apps -> NotChosen
                else -> Other(found.loadLabel(pm).toString(), found.packageName)
            }
        }

        /** Opens an empty page, so that Android asks which app to use, with "Always". Writes a file: off the main thread. */
        fun question(context: Context): Intent {
            val page = File(File(context.cacheDir, "picked").apply { mkdirs() }, SAMPLE)
            PDDocument().use { it.addPage(PDPage()); it.save(page) }
            return view().setDataAndType(ScanFiles.uriFor(context, page), "application/pdf").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        fun settingsOf(app: Other): Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", app.packageName, null))

        /** The empty page of [question] came back to PrintJet: there is nothing to open. */
        fun isQuestion(context: Context, uri: Uri): Boolean = uri.authority == "${context.packageName}.updates" && uri.lastPathSegment == SAMPLE

        private const val SAMPLE = "Open PDFs with PrintJet.pdf"
    }
}
