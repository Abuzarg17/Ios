package app.printjet.listen

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What is read aloud, in which pieces, and how long it takes. */
class ScriptTest {

    private fun script(vararg pages: String) = Script.of(pages.toList(), Locale.UK)
    private fun Script.said() = sentences.map { text.substring(it.start, it.end) }

    @Test
    fun linesOfAPageAreJoinedToParagraphs() {
        val page = """
            Rental agreement

            The tenant pays the rent on the first day of each month and
            keeps the flat in good order. Small repairs are the respon-
            sibility of the tenant, up to 80 pounds a year.
            1. The keys are given back at the end.
            2. The meter is read by both.
        """.trimIndent()
        assertEquals(
            listOf(
                "Rental agreement",
                "The tenant pays the rent on the first day of each month and keeps the flat in good order. Small repairs are the responsibility of the tenant, up to 80 pounds a year.",
                "1. The keys are given back at the end.", "2. The meter is read by both."
            ), Script.paragraphs(page)
        )
    }

    @Test
    fun aSentenceThatEndsBeforeTheEdgeEndsItsParagraph() = assertEquals(
        listOf("The rent is due on the first day of a month. The deposit is two months.", "Repairs up to eighty pounds are done by her."),
        Script.paragraphs("The rent is due on the first day of a month. The\ndeposit is two months.\nRepairs up to eighty pounds are done by her.")
    )

    @Test
    fun linesOfATextFileAreParagraphs() {
        val long = "This paragraph is one line of a text file, as they come from Word and from notes: much longer than any line that was broken to fit a page of paper."
        assertEquals(listOf(long, "$long Really.", "End"), Script.paragraphs("$long\n$long Really.\nEnd"))
    }

    @Test
    fun aDoubleNameKeepsItsHyphenAndDotsAndLinesAreNotRead() {
        assertEquals(listOf("Send your E-Mail to the office before the end"), Script.paragraphs("Send your E-\nMail to the office\nbefore the end"))
        assertEquals(listOf("Chapter one 5"), Script.paragraphs("Chapter one ............ 5\n\n____________\n\n•\n\n– – –"))
        assertEquals("Chinese lines join without a space", listOf("我们今天去公园散步天气很好"), Script.paragraphs("我们今天去公园\n散步天气很好"))
    }

    @Test
    fun sentencesKnowTheirPageAndParagraph() {
        val s = script("Hello there. How are you?\n\nFine.", "Second page.")
        assertEquals(listOf("Hello there.", "How are you?", "Fine.", "Second page."), s.said())
        assertEquals(listOf(0, 0, 0, 1), s.sentences.map { it.page })
        assertEquals(listOf(0, 0, 1, 2), s.sentences.map { it.paragraph })
        assertEquals(listOf(2, 1, 1), s.paragraphs.map { it.size })
    }

    @Test
    fun shortFormsAndNumbersDontEndASentence() {
        assertEquals(listOf("Ask Dr. Miller about No. 5 today.", "Then go."), script("Ask Dr. Miller about No. 5 today. Then go.").said())
        assertEquals(listOf("1. The keys are here."), script("1. The keys are here.").said())
    }

    @Test
    fun aVeryLongSentenceIsCutWithoutLosingAnything() {
        val long = List(400) { "word$it" }.joinToString(" ")
        val s = script(long)
        assertTrue(s.sentences.size > 3)
        assertTrue(s.sentences.all { it.end - it.start <= 600 })
        assertEquals(long, s.said().joinToString(" "))
        val chinese = "汉字".repeat(1000)
        assertEquals(chinese, script(chinese).said().joinToString(""))
        assertEquals(chinese, Script.of(listOf(chinese), Locale.CHINA).said().joinToString(""))
    }

    @Test
    fun nothingToSayGivesNoSentences() {
        for (t in listOf("", " \n ", "--- * ---", "…")) assertEquals(emptyList<String>(), script(t).said())
        assertEquals(0, script("").wordAt(0))
    }

    @Test
    fun placesAndTimesBelongTogether() {
        val s = script("The first sentence is here. The second one follows it.\n\nA third.")
        assertEquals(0f, s.secondsAt(0), 0f)
        assertEquals(s.seconds, s.secondsAt(s.text.length), 0f)
        for (i in 0..s.text.length) assertEquals(i, s.placeAt(s.secondsAt(i)))
        assertEquals("past the end", s.text.length, s.placeAt(1e6f))
        // 150 words are about a minute.
        assertEquals(60f, script(List(150) { "house" }.joinToString(" ")).seconds, 8f)
    }

    @Test
    fun readingStartsAtAWord() {
        val s = script("The first sentence is here. The second one.")
        assertEquals(4, s.wordAt(6))
        assertEquals(0, s.wordAt(2))
        assertEquals("the gap belongs to the next sentence", 28, s.wordAt(27))
        assertEquals("the end", s.text.length, s.wordAt(s.text.length))
        assertEquals(listOf(0, 1, 1, 1), listOf(5, 27, 28, 500).map(s::sentenceAt))
    }

    @Test
    fun theLanguageIsFound() {
        for ((language, text) in listOf(
            "en" to "This is the contract for the flat, and it is signed by both of you.",
            "de" to "Der Vertrag ist für die Wohnung und wird von beiden unterschrieben.",
            "fr" to "Le contrat est signé par les deux et il est valable pour une année.",
            "es" to "El contrato es para la casa y los dos lo firman con su nombre.",
            "it" to "Il contratto è per la casa e non può essere cambiato con una lettera.",
            "pt" to "O contrato é para a casa e não pode ser mudado com uma carta do dono.",
            "nl" to "Het contract is voor de woning en wordt door beide ondertekend, niet later dan de eerste.",
            "tr" to "Bu sözleşme ev için yapılmıştır ve iki taraf için de geçerlidir.",
            "pl" to "Umowa jest na mieszkanie i nie może być zmieniona przez jedną ze stron.",
            "hi" to "यह घर का अनुबंध है और दोनों ने हस्ताक्षर किए हैं।",
            "mr" to "हा घराचा करार आहे आणि दोघांनी सही केली आहे.",
            "ur" to "یہ گھر کا معاہدہ ہے اور دونوں نے دستخط کیے ہیں۔",
            "ar" to "هذا عقد المنزل وقد وقعه الطرفان في اليوم الأول.",
            "fa" to "این قرارداد خانه است و هر دو طرف آن را امضا کرده‌اند. گزارش پیوست.",
            "ru" to "Это договор на квартиру, и мы подписали его вместе.",
            "uk" to "Це договір на квартиру, і ми підписали його разом у її офісі.",
            "ja" to "これは家の契約書です。二人が署名しました。",
            "zh" to "这是房子的合同，双方都已签字。",
            "ko" to "이것은 집 계약서이며 두 사람이 서명했습니다.",
            "el" to "Αυτό είναι το συμβόλαιο του σπιτιού."
        )) assertEquals(text, language, Languages.of(text)?.let { it.toLanguageTag() })
        assertEquals(null, Languages.of("12345 -- 99"))
        assertEquals("one name tells nothing", null, Languages.of("Müller GmbH"))
    }

    @Test
    fun aShortEnglishTextIsntHungarian() {
        assertEquals("en", Languages.of("Now there is a text.")?.language)
        assertEquals("hu", Languages.of("Ez a szerződés egy lakásról szól, és nem lehet megváltoztatni.")?.language)
    }
}
