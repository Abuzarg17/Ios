package app.printjet.files

/** What the screen for the format of names does with its parts. */
object NameBuilder {

    /** A date or time format was tapped: the same one again takes it away, another takes its place. At most one of each. */
    fun tap(parts: List<NamePart>, type: NamePart.Type, pattern: String): List<NamePart> {
        val at = parts.indexOfFirst { it.type == type }
        return when {
            at < 0 -> if (parts.size < DocNames.MOST_PARTS) parts + NamePart(type, pattern) else parts
            parts[at].value == pattern -> parts - parts[at]
            else -> parts.toMutableList().apply { this[at] = NamePart(type, pattern) }
        }
    }

    /** What can't be in a file's name isn't taken, nor what goes beyond the 20 letters. */
    fun typed(old: String, new: String): String {
        val fit = new.filter { it >= ' ' && it !in "/\\:*?\"<>|" }
        return if (fit.length <= DocNames.MOST_TEXT) fit else if (old.length < DocNames.MOST_TEXT) fit.take(DocNames.MOST_TEXT) else old
    }
}
