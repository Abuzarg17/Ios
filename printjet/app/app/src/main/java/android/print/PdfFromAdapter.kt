package android.print

import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor

/**
 * Drives a PrintDocumentAdapter (WebView's) without the system print dialog, writing its PDF
 * to [out]. LayoutResultCallback and WriteResultCallback have constructors that are public on
 * the device but hidden from the SDK, so this file sits in their package to reach them. The
 * caller catches LinkageError in case a device refuses that.
 *
 * [done] runs on the main thread with null on success, or the reason it failed.
 */
object PdfFromAdapter {

    fun write(
        adapter: PrintDocumentAdapter,
        attributes: PrintAttributes,
        out: ParcelFileDescriptor,
        cancel: CancellationSignal,
        done: (String?) -> Unit
    ) {
        var finished = false
        val finish = { error: String? ->
            if (!finished) {
                finished = true
                runCatching { adapter.onFinish() }
                done(error)
            }
        }
        // Both callbacks are made here, before anything starts: if the device refuses their
        // constructors, the LinkageError reaches the caller now rather than crashing a callback.
        val written = object : PrintDocumentAdapter.WriteResultCallback() {
            override fun onWriteFinished(pages: Array<out PageRange>?) = finish(null)
            override fun onWriteFailed(error: CharSequence?) = finish(error?.toString() ?: "the page couldn't be written")
            override fun onWriteCancelled() = finish("cancelled")
        }
        val laidOut = object : PrintDocumentAdapter.LayoutResultCallback() {
            override fun onLayoutFinished(info: PrintDocumentInfo?, changed: Boolean) {
                try {
                    adapter.onWrite(arrayOf(PageRange.ALL_PAGES), out, cancel, written)
                } catch (e: Exception) {
                    finish(e.message ?: "the page couldn't be written")
                }
            }

            override fun onLayoutFailed(error: CharSequence?) = finish(error?.toString() ?: "the page couldn't be laid out")
            override fun onLayoutCancelled() = finish("cancelled")
        }
        adapter.onStart()
        adapter.onLayout(null, attributes, cancel, laidOut, Bundle())
    }
}
