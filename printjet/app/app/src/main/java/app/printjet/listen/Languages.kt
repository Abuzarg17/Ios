package app.printjet.listen

import java.lang.Character.UnicodeScript
import java.util.Locale

/** Which language a text is in: by its letters, and among those written alike by its most common words. */
object Languages {

    /** Enough to be sure, and quick. */
    private const val LOOK_AT = 6000

    /** The language of [text], or null if it can't be told. */
    fun of(text: String): Locale? {
        val part = text.take(LOOK_AT)
        val letters = part.filter(Char::isLetter)
        val scripts = letters.groupingBy { UnicodeScript.of(it.code) }.eachCount()
        val main = scripts.maxByOrNull { it.value }?.key ?: return null
        fun has(chars: String) = letters.count { it.lowercaseChar() in chars } * 200 > letters.length
        val language = when (main) {
            UnicodeScript.LATIN -> latin(part)
            UnicodeScript.HIRAGANA, UnicodeScript.KATAKANA -> "ja"
            UnicodeScript.HAN -> {
                val kana = (scripts[UnicodeScript.HIRAGANA] ?: 0) + (scripts[UnicodeScript.KATAKANA] ?: 0)
                if (kana * 20 > letters.length) "ja" else "zh"
            }
            UnicodeScript.HANGUL -> "ko"
            UnicodeScript.CYRILLIC -> when {
                has("іїєґ") -> "uk"
                has("јљњђћџ") -> "sr"
                has("ыэё") -> "ru"
                has("ъ") -> "bg"
                else -> "ru"
            }
            UnicodeScript.ARABIC -> if (has("ٹڈڑںےہھ")) "ur" else if (has("پچژگکی")) "fa" else "ar"
            UnicodeScript.DEVANAGARI -> if (words(part).any { it == "आहे" || it == "आणि" }) "mr" else "hi"
            UnicodeScript.GREEK -> "el"
            UnicodeScript.HEBREW -> "he"
            UnicodeScript.THAI -> "th"
            UnicodeScript.BENGALI -> "bn"
            UnicodeScript.GURMUKHI -> "pa"
            UnicodeScript.GUJARATI -> "gu"
            UnicodeScript.TAMIL -> "ta"
            UnicodeScript.TELUGU -> "te"
            UnicodeScript.KANNADA -> "kn"
            UnicodeScript.MALAYALAM -> "ml"
            UnicodeScript.SINHALA -> "si"
            UnicodeScript.GEORGIAN -> "ka"
            UnicodeScript.ARMENIAN -> "hy"
            UnicodeScript.KHMER -> "km"
            UnicodeScript.LAO -> "lo"
            UnicodeScript.MYANMAR -> "my"
            UnicodeScript.ETHIOPIC -> "am"
            else -> null
        }
        return language?.let(::Locale)
    }

    private fun words(text: String) = text.lowercase(Locale.ROOT).split(Regex("[^\\p{L}\\p{M}]+")).filter { it.isNotEmpty() }

    private fun latin(text: String): String? {
        val found = words(text).groupingBy { it }.eachCount()
        val hits = common.mapValues { (_, list) -> list.sumOf { found[it] ?: 0 } }
        val best = hits.maxByOrNull { it.value } ?: return null
        return best.key.takeIf { best.value >= 2 }
    }

    private val common: Map<String, List<String>> = mapOf(
        "en" to "the and of to is that for with this are was you not have from by at be on it a there we will if or",
        "de" to "der die und das ist nicht mit den von ein eine für auf sich dem im zu werden auch sie",
        "fr" to "le les et des est une dans que pour pas vous sur qui avec au du sont ce nous plus",
        "es" to "el los y las una que por con para del es en se no su como más está al lo",
        "it" to "il di che è per una sono con non della gli del le nel alla questo si anche più dei",
        "pt" to "o os e uma que não para com do da em é um dos das ao são na no você",
        "nl" to "de het een en van is dat niet op voor met zijn aan er te ook wordt bij naar deze",
        "pl" to "i w nie na się że do jest z to o jak po przez od dla są oraz być może",
        "tr" to "ve bir bu için ile da de çok olarak daha olan gibi kadar sonra değil ne var veya en her",
        "sv" to "och att det som en är av för med på inte den har till ett om jag var kan från",
        "da" to "og at det som en er af for med på ikke den har til et om jeg var kan fra",
        "nb" to "og at det som en er av for med på ikke den har til et om jeg var kan fra",
        "fi" to "ja on ei se että oli hän mutta ovat myös kun tai joka ole niin sekä voi kuin sen jos",
        "cs" to "a se na je že v z to s do o jsou není jako by pro jeho ale podle také",
        "sk" to "a sa na je že v z to s do o sú nie ako by pre jeho ale podľa tiež",
        "hu" to "a az és hogy nem is egy van meg ez volt csak de ha már vagy el mint még kell",
        "ro" to "și în de la cu nu este pe că un o din pentru sunt mai se care să au prin",
        "hr" to "i je u se na da su za od s kao koji nije ne bi ili ali o što će",
        "id" to "yang dan di dengan untuk ini itu dari pada adalah tidak akan ke dalam juga atau oleh kami anda ada",
        "vi" to "và của là có không được cho các một người trong những với này khi để đã từ như về",
        "ca" to "el els i les una que per amb no és del en al són més com aquest seva o a",
        "sw" to "ya na wa kwa ni katika za la kuwa hii cha au kama si ili hiyo yake lakini hayo kutoka"
    ).mapValues { it.value.split(' ') }
}
