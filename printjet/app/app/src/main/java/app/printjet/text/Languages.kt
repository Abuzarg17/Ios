package app.printjet.text

import android.content.Context
import android.content.SharedPreferences
import app.printjet.docscan.OcrScript
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Languages that can be looked for on one page; English goes with all of them. */
enum class LanguageGroup(val label: String) {
    ANY(""), LATIN("languages in Latin letters"), CHINESE("Chinese"), JAPANESE("Japanese"), KOREAN("Korean"), HINDI("Hindi"),
    CYRILLIC("Russian and Ukrainian"), ARABIC("Arabic"), HEBREW("Hebrew"), THAI("Thai")
}

/**
 * The languages offered for reading text, in this order. [script] is what Google's reader on the
 * phone needs for it; null if it can't read the language: then only the AI can.
 */
enum class Language(val label: String, val english: String, val code: String, val group: LanguageGroup, val script: OcrScript?) {
    DETECT("Detect language", "", "", LanguageGroup.ANY, null),
    AMERICAN("American English", "", "en-US", LanguageGroup.ANY, OcrScript.LATIN),
    ENGLISH("English", "", "en", LanguageGroup.ANY, OcrScript.LATIN),
    GERMAN("Deutsch", "German", "de", LanguageGroup.LATIN, OcrScript.LATIN),
    FRENCH("Français", "French", "fr", LanguageGroup.LATIN, OcrScript.LATIN),
    HINDI("हिन्दी", "Hindi", "hi", LanguageGroup.HINDI, OcrScript.DEVANAGARI),
    CHINESE_SIMPLIFIED("简体中文", "Chinese, simplified", "zh-CN", LanguageGroup.CHINESE, OcrScript.CHINESE),
    CHINESE_TRADITIONAL("繁體中文", "Chinese, traditional", "zh-TW", LanguageGroup.CHINESE, OcrScript.CHINESE),
    PORTUGUESE("Português", "Portuguese", "pt", LanguageGroup.LATIN, OcrScript.LATIN),
    ARABIC("العربية", "Arabic", "ar", LanguageGroup.ARABIC, null),
    INDONESIAN("Bahasa Indonesia", "Indonesian", "in", LanguageGroup.LATIN, OcrScript.LATIN),
    DUTCH("Nederlands", "Dutch", "nl", LanguageGroup.LATIN, OcrScript.LATIN),
    AFRIKAANS("Afrikaans", "", "af", LanguageGroup.LATIN, OcrScript.LATIN),
    THAI("ไทย", "Thai", "th", LanguageGroup.THAI, null),
    MALAY("Bahasa Melayu", "Malay", "ms", LanguageGroup.LATIN, OcrScript.LATIN),
    KOREAN("한국어", "Korean", "ko", LanguageGroup.KOREAN, OcrScript.KOREAN),
    SWEDISH("Svenska", "Swedish", "sv", LanguageGroup.LATIN, OcrScript.LATIN),
    HEBREW("עברית", "Hebrew", "iw", LanguageGroup.HEBREW, null),
    TURKISH("Türkçe", "Turkish", "tr", LanguageGroup.LATIN, OcrScript.LATIN),
    SPANISH("Español", "Spanish", "es", LanguageGroup.LATIN, OcrScript.LATIN),
    UKRAINIAN("Українська", "Ukrainian", "uk", LanguageGroup.CYRILLIC, null),
    ITALIAN("Italiano", "Italian", "it", LanguageGroup.LATIN, OcrScript.LATIN),
    RUSSIAN("Русский", "Russian", "ru", LanguageGroup.CYRILLIC, null),
    NORWEGIAN("Norsk", "Norwegian", "no", LanguageGroup.LATIN, OcrScript.LATIN),
    JAPANESE("日本語", "Japanese", "ja", LanguageGroup.JAPANESE, OcrScript.JAPANESE);

    val needsAi: Boolean get() = this != DETECT && script == null
}

/** The languages ticked: one choice for the whole app, remembered. Never empty. */
data class Languages(val chosen: Set<Language> = setOf(Language.DETECT)) {

    /** The writing to look for on the phone; null if it is to be found out, or only the AI can read it. */
    val script: OcrScript? get() = if (needsAi) null else chosen.mapNotNull { it.script }.let { s -> s.firstOrNull { it != OcrScript.LATIN } ?: s.firstOrNull() }

    val needsAi: Boolean get() = chosen.any { it.needsAi }

    /** The phone's own language first, then in the order of the list. */
    fun ordered(locale: Locale = Locale.getDefault()): List<Language> =
        chosen.sortedWith(compareBy({ if (Locale(it.code.substringBefore('-')).language == locale.language && it != Language.DETECT) 0 else 1 }, { it.ordinal }))

    /** "English", or "English +2". */
    fun label(locale: Locale = Locale.getDefault()): String = ordered(locale).let { l -> l[0].label + if (l.size > 1) " +${l.size - 1}" else "" }

    /** The choice after a tap on [language], and what to tell the user about it, if anything. */
    fun tick(language: Language): Pair<Languages, String?> {
        if (language in chosen) return if (chosen.size == 1) this to "Choose at least one language." else Languages(chosen - language) to null
        val stay = when {
            language == Language.DETECT -> emptySet()
            language.group == LanguageGroup.ANY -> chosen - Language.DETECT
            else -> chosen.filter { it != Language.DETECT && (it.group == LanguageGroup.ANY || it.group == language.group) }.toSet()
        }
        val gone = chosen - stay
        val note = when {
            gone.isEmpty() -> null
            gone == setOf(Language.DETECT) -> return Languages(stay + language) to "“${Language.DETECT.label}” was taken off."
            language == Language.DETECT -> "The other languages were taken off."
            else -> "Only English goes with ${language.group.label}. The others were taken off."
        }
        return Languages(stay + language) to if (note != null && language.group == LanguageGroup.LATIN) "These languages can't be read together. The others were taken off." else note
    }

    companion object {
        private fun prefs(context: Context) = context.getSharedPreferences("printjet-docscan", Context.MODE_PRIVATE)

        fun of(context: Context): Languages {
            val names = prefs(context).getString("languages", null)?.split(',').orEmpty()
            return Language.entries.filter { it.name in names }.toSet().ifEmpty { null }?.let(::Languages) ?: before(context) ?: Languages()
        }

        fun choose(context: Context, languages: Languages) {
            prefs(context).edit().putString("languages", languages.chosen.joinToString(",") { it.name }).remove("script").apply()
            shared(context).value = languages
        }

        /** The choice, also when another tool changes it. */
        fun now(context: Context): StateFlow<Languages> = shared(context)

        private var shared: Pair<SharedPreferences, MutableStateFlow<Languages>>? = null

        @Synchronized
        private fun shared(context: Context): MutableStateFlow<Languages> {
            val from = prefs(context)
            return (shared?.takeIf { it.first === from } ?: (from to MutableStateFlow(of(context))).also { shared = it }).second
        }

        /** For the tools that know scripts only. */
        fun choose(context: Context, script: OcrScript) {
            if (of(context).script != script) choose(context, Languages(setOf(main(script))))
        }

        /** What was chosen in a version that only had scripts. Latin was the default there, so it says nothing. */
        private fun before(context: Context): Languages? =
            OcrScript.entries.firstOrNull { it != OcrScript.LATIN && it.name == prefs(context).getString("script", null) }?.let { Languages(setOf(main(it))) }

        private fun main(script: OcrScript) = if (script == OcrScript.LATIN) Language.ENGLISH else Language.entries.first { it.script == script }
    }
}
