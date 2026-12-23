package app.printjet.docscan

import android.content.Context
import android.graphics.Bitmap
import app.printjet.scan.PageText
import app.printjet.scan.TextLine
import app.printjet.text.Languages
import app.printjet.text.PageLayout
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.TimeUnit

/** The writing to look for. Each of the others also reads Latin letters. */
enum class OcrScript(val label: String, val examples: String) {
    LATIN("Latin", "English, French, Spanish…"),
    DEVANAGARI("Devanagari", "Hindi, Marathi, Nepali"),
    CHINESE("Chinese", "Simplified and traditional"),
    JAPANESE("Japanese", "Kana and kanji"),
    KOREAN("Korean", "Hangul");

    /** Whether [c] is a sign of this writing alone: what tells it from the others when it isn't known. */
    fun owns(c: Char): Boolean = when (this) {
        LATIN -> false
        DEVANAGARI -> c in '\u0900'..'\u097F'
        CHINESE -> c in '\u4E00'..'\u9FFF'
        JAPANESE -> c in '\u3041'..'\u30FF'
        KOREAN -> c in '\uAC00'..'\uD7A3'
    }

    /** For tools that ask for a script. One choice for the whole app, with the languages of Get text. */
    companion object {
        fun chosen(context: Context): OcrScript = wanted(context) ?: LATIN

        /** Null if the writing is to be found out page by page. */
        fun wanted(context: Context): OcrScript? = Languages.of(context).script

        fun choose(context: Context, script: OcrScript) = Languages.choose(context, script)
    }
}

/** Reads the text on an upright page picture. Blocking: call off the main thread. */
fun interface TextReader {
    fun read(picture: Bitmap, script: OcrScript): PageText

    /**
     * Google's on-device recogniser. Play services delivers each script's model, so the first
     * call for a script on a phone can fail while that downloads.
     */
    object MlKit : TextReader {
        override fun read(picture: Bitmap, script: OcrScript): PageText {
            val recognizer = TextRecognition.getClient(
                when (script) {
                    OcrScript.LATIN -> TextRecognizerOptions.DEFAULT_OPTIONS
                    OcrScript.DEVANAGARI -> DevanagariTextRecognizerOptions.Builder().build()
                    OcrScript.CHINESE -> ChineseTextRecognizerOptions.Builder().build()
                    OcrScript.JAPANESE -> JapaneseTextRecognizerOptions.Builder().build()
                    OcrScript.KOREAN -> KoreanTextRecognizerOptions.Builder().build()
                }
            )
            try {
                val found = Tasks.await(recognizer.process(InputImage.fromBitmap(picture, 0)), 60, TimeUnit.SECONDS)
                val lines = PageLayout.ordered(found.textBlocks.map { block -> block.lines.mapNotNull { line ->
                    val box = line.boundingBox ?: return@mapNotNull null
                    TextLine(line.text, box.left.toFloat(), box.top.toFloat(), box.right.toFloat(), box.bottom.toFloat(), line.confidence)
                } })
                return PageText(picture.width, picture.height, lines)
            } finally {
                recognizer.close()
            }
        }
    }
}
