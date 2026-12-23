package app.printjet.markup

import java.text.Bidi

/** How letters look. */
data class Letters(val font: Font, val bold: Boolean, val italic: Boolean, val size: Float, val color: Int)

/** The letters from [from] up to [to] of a text that look different from the rest of it. */
data class Span(val from: Int, val to: Int, val letters: Letters)

/** Before every line of a list; it is part of the text, so other programs and the clipboard have it too. */
const val DOT = "• "

/** What the text looks like where nothing else is said. */
val Words.letters: Letters get() = Letters(font, bold, italic, size, color)

private fun Words.with(l: Letters) = copy(font = l.font, bold = l.bold, italic = l.italic, size = l.size, color = l.color)

private fun Words.each(): List<Letters> = MutableList(text.length) { letters }.also { all ->
    for (s in spans) for (i in s.from until minOf(s.to, text.length)) all[i] = s.letters
}

/** This text with one look for each of its letters; if they are all the same, it is the text's. */
private fun Words.looking(each: List<Letters>): Words {
    each.distinct().singleOrNull()?.let { return with(it).copy(spans = emptyList()) }
    val out = mutableListOf<Span>()
    each.forEachIndexed { i, l ->
        val last = out.lastOrNull()
        if (last != null && last.to == i && last.letters == l) out[out.lastIndex] = last.copy(to = i + 1)
        else if (l != letters) out += Span(i, i + 1, l)
    }
    return copy(spans = out)
}

/** The looks there are from [from] up to [to], or before the cursor if that is nothing. */
fun Words.looks(from: Int = 0, to: Int = text.length): List<Letters> {
    if (spans.isEmpty() || text.isEmpty()) return listOf(letters)
    val each = each()
    return if (from >= to) listOf(each[(from - 1).coerceIn(each.indices)]) else each.subList(from, to).distinct()
}

/** Changes the look from [from] up to [to]; of the whole text if that is nothing. */
fun Words.changed(from: Int = 0, to: Int = 0, by: (Letters) -> Letters): Words =
    if (from >= to) with(by(letters)).looking(each().map(by)) else looking(each().mapIndexed { i, l -> if (i in from until to) by(l) else l })

/** All of it [k] times as large. */
fun Words.scaled(k: Float): Words = copy(size = size * k, spans = spans.map { s -> s.copy(letters = s.letters.copy(size = s.letters.size * k)) })

/** Now it says [new]: what was typed looks like the letters before it, or like those it took the place of. */
fun Words.retyped(new: String): Words {
    if (spans.isEmpty()) return copy(text = new)
    val each = each()
    val start = text.commonPrefixWith(new).length
    val end = text.substring(start).commonSuffixWith(new.substring(start)).length
    val gone = text.length - end - start
    val like = each.getOrNull(if (gone > 0) start else (start - 1).coerceAtLeast(0)) ?: letters
    return copy(text = new, spans = emptyList()).looking(each.take(start) + List(new.length - end - start) { like } + each.takeLast(end))
}

/** The parts from [from] up to [to] that look the same. */
fun Words.parts(from: Int, to: Int): List<Pair<IntRange, Letters>> {
    val each = each()
    val out = mutableListOf<Pair<IntRange, Letters>>()
    for (i in from until to) {
        val last = out.lastOrNull()
        if (last != null && last.second == each[i]) out[out.lastIndex] = last.first.first..i to last.second else out += i..i to each[i]
    }
    return out
}

/** Where the lines that [from] to [to] touches begin; all lines if that is only a cursor. */
private fun String.lineStarts(from: Int, to: Int): List<Int> {
    val starts = listOf(0) + indices.filter { this[it] == '\n' }.map { it + 1 }
    if (from >= to) return starts
    return starts.filterIndexed { i, s -> s < to && (starts.getOrNull(i + 1) ?: (length + 1)) > from }
}

fun Words.isList(from: Int = 0, to: Int = 0): Boolean = text.lineStarts(from, to).all { text.startsWith(DOT, it) }

/** Lines with a dot before each, or without. Also gives where a place in the old text is now. */
fun Words.listed(on: Boolean, from: Int = 0, to: Int = 0): Pair<Words, (Int) -> Int> {
    val at = text.lineStarts(from, to).filter { text.startsWith(DOT, it) != on }
    val new = StringBuilder(text)
    val each = each().toMutableList()
    for (s in at.reversed()) if (on) {
        new.insert(s, DOT)
        each.addAll(s, List(DOT.length) { each.getOrNull(s) ?: letters })
    } else {
        new.delete(s, s + DOT.length)
        repeat(DOT.length) { each.removeAt(s) }
    }
    val words = copy(text = new.toString(), spans = emptyList()).let { if (spans.isEmpty()) it else it.looking(each) }
    return words to { p -> p + at.sumOf { s -> if (on) (if (s <= p) DOT.length else 0) else -(p - s).coerceIn(0, DOT.length) } }
}

/**
 * [new] after a new line was begun at [cursor] in a list: that one gets a dot, too, and a line with
 * nothing but a dot ends the list. Gives the text and where the cursor is then; null if it is none of that.
 */
fun String.nextInList(new: String, cursor: Int): Pair<String, Int>? {
    if (new.length != length + 1 || cursor < 1 || new[cursor - 1] != '\n' || new.removeRange(cursor - 1, cursor) != this) return null
    val start = lastIndexOf('\n', cursor - 2) + 1
    if (cursor - 1 < start || !startsWith(DOT, start)) return null
    return if (substring(start, cursor - 1) == DOT) removeRange(start, cursor - 1) to start else new.replaceRange(cursor, cursor, DOT) to cursor + DOT.length
}

private fun Char.runsLeft() = Character.getDirectionality(this).let { it == Character.DIRECTIONALITY_RIGHT_TO_LEFT || it == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC }

internal fun String.runsLeft() = any(Char::runsLeft)

/**
 * A line as it is read, from its letters in the order in which they stand on the page from left to
 * right: Hebrew and Arabic are turned round, numbers and Latin words in them are not.
 */
internal fun String.asRead(): String {
    if (!runsLeft()) return this
    val left = count(Char::runsLeft) > count { Character.getDirectionality(it) == Character.DIRECTIONALITY_LEFT_TO_RIGHT }
    val bidi = Bidi(this, if (left) Bidi.DIRECTION_RIGHT_TO_LEFT else Bidi.DIRECTION_LEFT_TO_RIGHT)
    val runs = Array<Any>(bidi.runCount) { it }
    Bidi.reorderVisually(ByteArray(runs.size) { bidi.getRunLevel(it).toByte() }, 0, runs, 0, runs.size)
    return runs.joinToString("") { r ->
        val part = substring(bidi.getRunStart(r as Int), bidi.getRunLimit(r))
        // Brackets open the other way there.
        if (bidi.getRunLevel(r) % 2 == 0) part else part.reversed().map { BRACKETS[it] ?: it }.joinToString("")
    }
}

private val BRACKETS = listOf("()", "[]", "{}", "<>", "«»").flatMap { listOf(it[0] to it[1], it[1] to it[0]) }.toMap()
