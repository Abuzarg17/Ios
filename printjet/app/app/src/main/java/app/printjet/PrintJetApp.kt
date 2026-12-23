package app.printjet

import android.app.Application
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader

/** Lets the PDF library find its fonts and tables before anything uses it: a screen, a service or a job in the background. */
class PrintJetApp : Application() {
    override fun onCreate() {
        super.onCreate()
        PDFBoxResourceLoader.init(this)
    }
}
