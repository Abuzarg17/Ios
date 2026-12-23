package app.printjet.math

import android.content.Context
import android.text.TextUtils
import android.util.Base64
import android.view.View
import app.printjet.word.DocxHtml
import java.util.Locale

/** A solution as a web page: the exercise, the steps, the answer. For the screen and for the PDF. */
internal object SolutionPage {

    /**
     * The inside of the page. [figure] is the JPEG of the exercise, for one that needs it; without
     * [mathMl] the formulas are plain characters.
     */
    fun body(s: Solution, figure: ByteArray?, mathMl: Boolean): String = buildString {
        val rtl = TextUtils.getLayoutDirectionFromLocale(Locale.forLanguageTag(s.language)) == View.LAYOUT_DIRECTION_RTL
        append("<div class=\"page\" lang=\"").append(DocxHtml.escAttr(s.language)).append("\" dir=\"").append(if (rtl) "rtl" else "ltr").append("\">")
        append("<h1>").append(DocxHtml.esc(s.exerciseTitle)).append("</h1>")
        s.exercise.forEach { line(it, mathMl) }
        if (figure != null) append("<img alt=\"").append(DocxHtml.escAttr(s.exerciseTitle)).append("\" src=\"data:image/jpeg;base64,").append(Base64.encodeToString(figure, Base64.NO_WRAP)).append("\">")
        append("<h1>").append(DocxHtml.esc(s.solutionTitle)).append("</h1>")
        s.steps.forEachIndexed { i, step ->
            append("<div class=\"step\"><h2>").append(i + 1).append(". ").append(DocxHtml.esc(step.title)).append("</h2>")
            step.lines.forEach { line(it, mathMl) }
            append("</div>")
        }
        if (s.answer.isNotEmpty()) {
            append("<div class=\"answer\"><h2>").append(DocxHtml.esc(s.answerTitle)).append("</h2>")
            s.answer.forEach { line(it, mathMl) }
            append("</div>")
        }
        append("</div>")
    }

    private fun StringBuilder.line(line: Line, mathMl: Boolean) {
        // A formula alone on its line has room for full-sized fractions.
        val tall = line.all { it is Piece.Formula || it is Piece.Words && it.text.none(Char::isLetter) }
        append(if (tall) "<p class=\"f\">" else "<p>")
        for (piece in line) when (piece) {
            is Piece.Words -> append(DocxHtml.esc(piece.text).replace("\n", "<br>"))
            is Piece.Formula ->
                if (mathMl) append(MathMl.of(piece.term, tall))
                else append("<span class=\"fx\">").append(DocxHtml.esc(MathText.of(piece.term)).replace("\n", "<br>")).append("</span>")
        }
        append("</p>")
    }

    /** CSS for [body], with the font for formulas: Android has none, and without one roots and brackets don't grow. */
    fun style(context: Context): String {
        val font = context.assets.open("math/STIXTwoMath-subset.ttf").use { Base64.encodeToString(it.readBytes(), Base64.NO_WRAP) }
        return "@font-face{font-family:PJMath;src:url(data:font/ttf;base64,$font)}" + MathMl.STYLE +
            "h1{font-size:1.25em;margin:1.2em 0 .4em}h1:first-child{margin-top:0}h2{font-size:1em;margin:1em 0 .3em}h1,h2{break-after:avoid}" +
            "p{margin:.4em 0;line-height:1.5}p.f{margin:.2em 0}p.f .fx>span{padding:.35em 0}.note{font-size:.85em;margin-top:1.4em}img{display:block;max-width:100%;max-height:26em;margin:.8em 0}" +
            ".step p,.step{break-inside:avoid-page}.answer{border:1px solid;border-radius:6px;padding:.7em .9em;margin-top:1.4em;break-inside:avoid}.answer h2{margin-top:0}"
    }

    /** The colours of the screen, as #rrggbb. */
    class Colours(val ground: String, val text: String, val quiet: String)

    /** [body] as a page to read on the screen, which can't run or load anything. */
    fun screen(body: String, style: String, colours: Colours): String =
        "<!DOCTYPE html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1,maximum-scale=5\">" +
            "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; img-src data:; font-src data:; style-src 'unsafe-inline'\">" +
            "<style>$style body{margin:0 auto;padding:16px;max-width:640px;font:16px/1.4 sans-serif;background:${colours.ground};color:${colours.text};overflow-wrap:break-word}" +
            ".answer{border-color:${colours.quiet}}p.f{overflow-x:auto;overflow-y:hidden;padding:.1em .5em;margin-left:-.5em;margin-right:-.5em}</style></head><body>$body<p class=\"note\">$NOTE</p></body></html>"

    const val NOTE = "The AI can make mistakes. Check the solution before you rely on it."
}
