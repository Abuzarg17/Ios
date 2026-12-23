package app.printjet.scan

import android.content.Context

/** How good the pictures in saved PDFs and JPEGs are; chosen in Settings. */
enum class PictureQuality(val title: String, val hint: String, /** For Bitmap.compress. */ val jpeg: Int) {
    /** Also enlarges a page smaller than its paper to 300 dots an inch. */
    HD("HD", "For printing", 100),
    HIGH("High", "For important documents", 100),
    MEDIUM("Medium", "For sending in messengers", 90),
    LOW("Low", "Small files, for email", 70);

    companion object {
        fun chosen(context: Context): PictureQuality =
            context.getSharedPreferences("printjet-files", 0).getString("quality", null)?.let { s -> entries.firstOrNull { it.name == s } } ?: HIGH

        fun choose(context: Context, quality: PictureQuality) =
            context.getSharedPreferences("printjet-files", 0).edit().putString("quality", quality.name).apply()
    }
}
