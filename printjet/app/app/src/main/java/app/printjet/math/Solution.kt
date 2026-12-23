package app.printjet.math

import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** Part of a line: words, or a formula. */
internal sealed interface Piece {
    data class Words(val text: String) : Piece
    data class Formula(val term: Term) : Piece
}

internal typealias Line = List<Piece>

/** One step of a solution: what is done, and how. */
internal class Step(val title: String, val lines: List<Line>)

/** A solved exercise, as the AI gave it. */
internal class Solution(
    /** The language it is written in, as a tag such as "pt-BR". */
    val language: String,
    val exerciseTitle: String,
    val exercise: List<Line>,
    /** Its picture belongs to it: a figure, a graph, a table. */
    val figure: Boolean,
    val solutionTitle: String,
    val steps: List<Step>,
    val answerTitle: String,
    val answer: List<Line>
) {
    companion object {

        /** What the AI is asked; the picture shows only what was in the frame. */
        fun prompt(locale: Locale): String {
            val language = "${locale.getDisplayName(Locale.ENGLISH)} (${locale.toLanguageTag()})"
            return """
                The picture is an exercise that somebody photographed: mathematics, or another subject that is worked out with numbers. Read it and solve it step by step, so that a pupil can follow and learn how it is done.

                Set "recognised" to false if there is no exercise in the picture, or if you can't read a part of it that matters; then leave the other texts and lists empty. Never make up a number or a sign.

                - Write everything in $language, whatever the language of the exercise, with the names and the notation taught at school there.
                - "exercise": the exercise as it is given, translated if need be, line by line.
                - "figure": true if a drawing, a graph or a table in the picture is needed to understand it.
                - "steps": what is done, one thing at a time and nothing left out. "title" says it in a few words, without a number. "lines" explain it in short sentences and show the calculation, each line of it on a line of its own. If there are several exercises, solve all of them and name in the title which one it is.
                - "answer": only the result, with its unit. If there is no solution, say so.
                - "headings": the words "Exercise", "Solution" and "Answer" in that language.

                A line is plain text without Markdown. Write every formula, number with a unit or single variable in it as LaTeX between \( and \). Use only common commands, no packages. In a formula, words go into \text{}, and a comma in a number is written {,}. Put a long calculation on several lines, not in one.

                Check the result before you answer, for example by putting it into the exercise.
            """.trimIndent()
        }

        val schema: JSONObject = run {
            val text = JSONObject().put("type", "string")
            val texts = JSONObject().put("type", "array").put("items", text)
            fun thing(vararg keys: Pair<String, JSONObject>) = JSONObject().put("type", "object").put("additionalProperties", false)
                .put("properties", JSONObject().apply { for ((k, v) in keys) put(k, v) }).put("required", JSONArray(keys.map { it.first }))
            val yes = JSONObject().put("type", "boolean")
            thing(
                "recognised" to yes,
                "headings" to thing("exercise" to text, "solution" to text, "answer" to text),
                "exercise" to texts,
                "figure" to yes,
                "steps" to JSONObject().put("type", "array").put("items", thing("title" to text, "lines" to texts)),
                "answer" to texts
            )
        }

        /** The AI's answer; null if it recognised no exercise. */
        fun of(json: JSONObject, language: String): Solution? {
            if (!json.optBoolean("recognised")) return null
            val headings = json.optJSONObject("headings")
            fun heading(key: String, otherwise: String) = headings?.optString(key)?.trim()?.ifEmpty { null } ?: otherwise
            val steps = json.optJSONArray("steps")
            return Solution(
                language,
                heading("exercise", "Exercise"), lines(json.optJSONArray("exercise")), json.optBoolean("figure"),
                heading("solution", "Solution"),
                (0 until (steps?.length() ?: 0)).mapNotNull { steps?.optJSONObject(it) }.map { Step(plain(it.optString("title")), lines(it.optJSONArray("lines"))) },
                heading("answer", "Answer"), lines(json.optJSONArray("answer"))
            ).takeIf { it.steps.isNotEmpty() || it.answer.isNotEmpty() }
        }

        private fun lines(a: JSONArray?): List<Line> = (0 until (a?.length() ?: 0)).map { line(a!!.optString(it)) }.filter { it.isNotEmpty() }

        /** A title has no formulas; if one is there all the same, in plain characters. */
        private fun plain(text: String) = line(text).joinToString("") { if (it is Piece.Formula) MathText.of(it.term) else (it as Piece.Words).text }.trim()

        /** How a formula starts and ends: as asked, or in one of the other ways that are common. */
        private val MARKS = listOf("\\(" to "\\)", "\\[" to "\\]", "$$" to "$$", "$" to "$")

        /** Where the formula that starts at [from] ends, or -1. A mark in braces is one of a formula within its words: \text{if \(x > 0\)}. */
        private fun endOf(text: String, from: Int, mark: String): Int {
            var open = 0
            var i = from
            while (i < text.length) {
                if (open <= 0 && text.startsWith(mark, i)) return i
                when (text[i]) {
                    // Not after \\, so that \\( and \\) are taken for \( and \) too.
                    '\\' -> if (text.getOrNull(i + 1) != '\\') i++
                    '{' -> open++
                    '}' -> open--
                }
                i++
            }
            return text.indexOf(mark, from)
        }

        /** $5 and $6 are prices: a formula has no space inside its dollar signs, and no digit after them. */
        private fun isPrice(text: String, from: Int, end: Int) = text[from].isWhitespace() || text[end - 1].isWhitespace() || text.getOrNull(end + 1)?.isDigit() == true

        internal fun line(text: String): Line {
            val out = mutableListOf<Piece>()
            var from = 0
            fun words(to: Int) {
                val w = text.substring(from, to).replace("**", "").replace(Regex("""\\([$%&#_])"""), "$1")
                if (w.isNotBlank() || w.isNotEmpty() && out.isNotEmpty()) out += Piece.Words(w)
            }
            var i = 0
            while (i < text.length) {
                val (start, stop) = MARKS.firstOrNull { text.startsWith(it.first, i) } ?: ("" to "")
                val first = i + start.length
                val end = if (start.isEmpty()) -1 else endOf(text, first, stop)
                if (end > first && (start != "$" || !isPrice(text, first, end))) {
                    words(i)
                    out += Piece.Formula(Latex.read(text.substring(first, end)))
                    from = end + stop.length
                    i = from
                } else i += if (text.startsWith("\\$", i)) 2 else 1
            }
            // A line of LaTeX that wasn't marked as one.
            if (from == 0 && Regex("""\\[a-zA-Z]{2,}""").containsMatchIn(text)) return listOf(Piece.Formula(Latex.read(text)))
            words(text.length)
            if (out.lastOrNull().let { it is Piece.Words && it.text.isBlank() }) out.removeAt(out.lastIndex)
            return out
        }
    }
}
