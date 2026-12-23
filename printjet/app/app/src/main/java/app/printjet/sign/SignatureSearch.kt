package app.printjet.sign

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import app.printjet.ai.AiException
import app.printjet.ai.AiPictures
import app.printjet.ai.Claude
import app.printjet.scan.ScanPage
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/** Looking for signatures in a picture: on the phone (SignatureFinder), or by the AI when the user asks for it. */
object SignatureSearch {

    /** A picture with a side shorter than this has no signature worth using. */
    const val SMALLEST = 50

    /** The size limits; what is wrong with the picture in [file], or null. Large ones are scaled down as they are read. */
    fun problem(file: File): String? {
        val o = BitmapFactory.Options().also { it.inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, o)
        return when {
            o.outWidth <= 0 || o.outHeight <= 0 -> "This picture can't be read. Choose another one."
            o.outWidth < SMALLEST || o.outHeight < SMALLEST -> "This picture is too small. Choose one of at least $SMALLEST by $SMALLEST pixels."
            else -> null
        }
    }

    suspend fun onPhone(picture: Bitmap): List<Rect> = withContext(Dispatchers.Default) { SignatureFinder.find(picture) }

    /**
     * Sends [picture] to Claude, which tries twice more when it can't be reached; boxes in the
     * picture's pixels, with space around, as the AI's may be a little off. Cancelling ends it.
     * [dir] is for the file that is sent; it goes afterwards.
     */
    suspend fun withAi(picture: Bitmap, dir: File): List<Rect> = withTimeoutOrNull(AI_TIME) {
        coroutineScope {
            val claude = Claude.create()
            val stop = launch(Dispatchers.IO, CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    // Breaks the connection, so the answer isn't waited for.
                    claude.stop()
                }
            }
            try {
                withContext(Dispatchers.IO) {
                    try {
                        dir.mkdirs()
                        val file = File(dir, "page.jpg")
                        // On a full phone it doesn't throw, it only says so: the search would be in a part of the page.
                        check(FileOutputStream(file).use { picture.compress(Bitmap.CompressFormat.JPEG, 92, it) }) { "The page couldn't be prepared. The phone may be full." }
                        val sent = AiPictures.of(ScanPage("signature", file), dir)
                        // Cancelled while that was made ready: then nothing is sent.
                        ensureActive()
                        val answer = claude.extract(PROMPT, listOf(sent.attachment), SCHEMA) ?: return@withContext emptyList()
                        boxes(answer, sent.width, sent.height, picture.width, picture.height)
                    } finally {
                        dir.deleteRecursively()
                    }
                }
            } finally {
                stop.cancel()
            }
        }
    } ?: throw AiException("The search took too long. Try again, or put the frame around the signature yourself.")

    /** The boxes of [answer], given on a picture of [w] x [h], on one of [toW] x [toH]; what can't be one is left out. */
    internal fun boxes(answer: JSONObject, w: Int, h: Int, toW: Int, toH: Int): List<Rect> {
        val list = answer.getJSONArray("signatures")
        return (0 until list.length()).mapNotNull { i ->
            val o = list.getJSONObject(i)
            val left = o.getInt("left").coerceIn(0, w)
            val top = o.getInt("top").coerceIn(0, h)
            val right = o.getInt("right").coerceIn(0, w)
            val bottom = o.getInt("bottom").coerceIn(0, h)
            if (right - left < 8 || bottom - top < 8) return@mapNotNull null
            val space = max(8f, max((right - left) * 0.06f, (bottom - top) * 0.15f))
            val kx = toW.toFloat() / w
            val ky = toH.toFloat() / h
            Rect(
                ((left - space) * kx).roundToInt().coerceAtLeast(0), ((top - space) * ky).roundToInt().coerceAtLeast(0),
                ((right + space) * kx).roundToInt().coerceAtMost(toW), ((bottom + space) * ky).roundToInt().coerceAtMost(toH)
            )
        }.take(SignatureFinder.MOST)
    }

    /** An answer takes the AI longer than a search made only for signatures; Cancel is always there. */
    private const val AI_TIME = 60_000L

    private const val PROMPT =
        "Find every handwritten signature in this picture of a document or a piece of paper. A signature is a person's name or mark written by hand, " +
            "usually on or near a line for it. Leave out printed names, print in a handwriting font used as a heading, logos, stamps, seals, and handwriting that only fills in a form. " +
            "For each one give the box that holds all of its strokes, in pixels of the picture, from the left upper corner. " +
            "In reading order. An empty list if there is none."

    private val SCHEMA: JSONObject = run {
        val sides = listOf("left", "top", "right", "bottom")
        val box = JSONObject().put("type", "object").put("additionalProperties", false).put("required", JSONArray(sides))
            .put("properties", JSONObject().also { p -> sides.forEach { p.put(it, JSONObject().put("type", "integer")) } })
        JSONObject().put("type", "object").put("additionalProperties", false).put("required", JSONArray(listOf("signatures")))
            .put("properties", JSONObject().put("signatures", JSONObject().put("type", "array").put("items", box)))
    }
}
