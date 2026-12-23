package app.printjet.math

import android.app.Application
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import androidx.test.core.app.ApplicationProvider
import app.printjet.word.HtmlPdf
import com.tom_roush.fontbox.ttf.TTFParser
import java.io.File
import java.nio.ByteBuffer
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Formulas from the AI's LaTeX, and the page they stand on. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SolutionTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun plain(latex: String) = MathText.of(Latex.read(latex))
    private fun mathMl(latex: String) = MathMl.of(Latex.read(latex), tall = false).substringAfter("<math aria-hidden=\"true\">").substringBeforeLast("</math>")
    private fun solution(json: String, language: String = "en-GB") = checkNotNull(Solution.of(JSONObject(json), language))

    @Test
    fun fractionsRootsAndPowersAreSetAsInABook() {
        assertEquals("<mfrac><mrow><mn>1</mn></mrow><mrow><mn>2</mn></mrow></mfrac>", mathMl("""\frac12"""))
        assertEquals("<msup><mrow><mi>x</mi></mrow><mrow><mn>10</mn></mrow></msup>", mathMl("x^{10}"))
        assertEquals("only the next digit goes up", "<msup><mrow><mi>x</mi></mrow><mrow><mn>1</mn></mrow></msup><mn>0</mn>", mathMl("x^10"))
        assertEquals("<msqrt><mrow><mi>x</mi><mo form=\"infix\">+</mo><mn>1</mn></mrow></msqrt>", mathMl("""\sqrt{x+1}"""))
        assertEquals("<mroot><mrow><mn>8</mn></mrow><mrow><mn>3</mn></mrow></mroot>", mathMl("""\sqrt[3]8"""))
        assertEquals("<msubsup><mrow><mi>a</mi></mrow><mrow><mi>n</mi></mrow><mrow><mn>2</mn></mrow></msubsup>", mathMl("a_n^2"))
        assertEquals("a decimal comma stands in its number", "<mn>3,5</mn>", mathMl("3{,}5"))
        assertEquals("degrees aren't a power", "<mn>90</mn><mi mathvariant=\"normal\">°</mi>", mathMl("""90^\circ"""))
        assertTrue("a minus of its own number has no space around it", mathMl("-3+(-5)").let { it.startsWith("<mo form=\"prefix\">−</mo>") && it.contains("(</mo><mo form=\"prefix\">−</mo>") })
        assertTrue("also between bars", mathMl("|-2|-3").let { it.contains("|</mo><mo form=\"prefix\">−") && it.contains("|</mo><mo form=\"infix\">−") })
        assertTrue("limits over and under", mathMl("""\sum_{k=1}^n k""").startsWith("<munderover><mo form=\"prefix\">∑</mo>"))
        assertTrue("those of an integral beside it", mathMl("""\int_0^1 x""").startsWith("<msubsup><mo form=\"prefix\">∫</mo>"))
        assertTrue(mathMl("""\begin{cases} x \\ y \end{cases}""").let { it.contains(">{</mo>") && Regex("<mtr>").findAll(it).count() == 2 })
    }

    @Test
    fun inPlainCharactersToo() {
        val expected = mapOf(
            """\frac{-b \pm \sqrt{b^2 - 4ac}}{2a}""" to "(−b ± √(b² − 4ac))/(2a)",
            """2\frac{3}{4}""" to "2 3/4", """x_1 = 3, x_2 = 1""" to "x₁ = 3, x₂ = 1", """\sqrt[3]{27}""" to "∛27", """e^{ix}""" to "eⁱˣ", """e^{-x/2}""" to "e^(−x/2)",
            """2\sin x""" to "2 sin x", """\sin(x)""" to "sin(x)", """\sum_{k=1}^{n} k""" to "∑ₖ₌₁ⁿ k", """90^\circ""" to "90°", """5\,\text{cm}""" to "5 cm",
            """\begin{pmatrix} 1 & 2 \\ 3 & 4 \end{pmatrix}""" to "(1, 2; 3, 4)", """\begin{aligned} 3x &= 9 \\ x &= 3 \end{aligned}""" to "3x = 9\nx = 3",
            """25\% \text{ of } \$40""" to "25% of \$40", """f'(x)""" to "f′(x)", """(a+b)^2""" to "(a + b)²", """a \neq b""" to "a ≠ b", """\{1; 2\}""" to "{1; 2}",
            """12\ \mathrm{m/s^2}""" to "12 m/s²"
        )
        for ((latex, text) in expected) assertEquals(latex, text, plain(latex))
    }

    @Test
    fun whateverComesItIsSoundAndHarmless() {
        val odd = listOf(
            "", "\\", "{", "}", "\\frac", "\\frac{1", "\\left(", "\\right)", "x^", "^2", "_", "\\begin{matrix}", "\\begin{", "\\end{x}", "\\sqrt[", "a & b \\\\ c", "\\text{", "\\unknown{x}", "$", "\\hline", "\\\\",
            "\\begin{array}{", "\\left\\{", "\\big", "x^2^3", "x''''", "\\not", "\\mathbb{}", "\\vec", "{".repeat(5000), "\\frac".repeat(5000), "\\sqrt".repeat(3000), "\\left(".repeat(3000), "x^".repeat(3000), "\uD835", "\\text{<script>alert(1)</script>}",
            "\\begin{matrix}".repeat(2000), "<img src=x onerror=alert(1)>", "\\href{javascript:alert(1)}{x}", "\\text{\" onload=\"x}"
        )
        val xml = DocumentBuilderFactory.newInstance()
        for (latex in odd + Exercises.formulas) for (tall in listOf(true, false)) {
            val html = MathMl.of(Latex.read(latex), tall).replace("<wbr>", "")
            val doc = xml.newDocumentBuilder().parse("<r>$html</r>".byteInputStream())
            val all = doc.getElementsByTagName("*")
            for (i in 0 until all.length) {
                val e = all.item(i)
                assertTrue("$latex: ${e.nodeName}", e.nodeName.matches(Regex("r|span|math|m(row|n|i|o|text|space|frac|sqrt|root|su[bp]|subsup|under|over|underover|table|tr|td)")))
                for (n in 0 until e.attributes.length) assertFalse(latex, e.attributes.item(n).nodeName.let { it.startsWith("on") || it == "href" || it == "src" })
            }
            MathText.of(Latex.read(latex))
        }
        assertTrue(mathMl("""\frac{a}{\foo b}""").contains(">foo<"))
    }

    @Test
    fun backslashesThatJsonSwallowedComeBack() {
        val json = JSONObject("""{"a":"\frac{\theta}{\beta} \neq \rho \right"}""".replace("\\right", "")).getString("a")
        assertEquals("θ/β ≠ ρ", plain(json))
    }

    /** What a reader without the page can't mistake for something else. */
    @Test
    fun plainCharactersSayTheSame() {
        val expected = mapOf(
            """\frac{1}{2x}""" to "1/(2x)", """\frac{2x}{3}""" to "2x/3", """\sqrt{2x}""" to "√(2x)", """0.\overline{27}""" to "0.2\u03057\u0305", """\overline{AB}""" to "A\u0305B\u0305",
            """\mathrm{cm}^2""" to "cm²", """\text{Betrag: } \$5 \{a\}""" to "Betrag: $5{a}", """\text{50\% of \$40 {x}}""" to "50% of $40 x", """0{,}\overline{6}""" to "0,6\u0305",
            """\left(\frac{1}{2}\right)^2""" to "(1/2)²", """1\phantom{0}5""" to "1\u20075",
            """\frac{\cancel{x-2}}{x}""" to "(x − 2)/x", """\frac{1}{\boxed{a+b}}""" to "1/(a + b)", """5\,\text{kg} \xrightarrow{\cdot 2} 10\,\text{kg}""" to "5 kg → [· 2] 10 kg", """a \xrightarrow{} b""" to "a → b",
            """\overbrace{a+b}^{2}""" to "(a + b) [2]", """\underbrace{1+1+1}_{3}""" to "(1 + 1 + 1) [3]", """\mathrm{m/s}^2""" to "m/s²", """2\sqrt[5]{x}""" to "2 ⁵√x",
            """\sqrt{x}^2""" to "(√x)²", """\sqrt{x^2}""" to "√x²", """\frac{1}{2}\frac{3}{4}""" to "1/2 · 3/4", """\frac1a\frac1b""" to "1/a · 1/b", """\frac12 3^2""" to "1/2 · 3²"
        )
        for ((latex, text) in expected) assertEquals(latex, text, plain(latex))
    }

    @Test
    fun nothingOfAnEquationIsLost() {
        val expected = mapOf(
            """2x + 3y = 12 \tag{1}""" to "2x + 3y = 12  (1)", """x - y = 1 \tag*{II}""" to "x − y = 1  II",
            """\begin{align} 2x + 3y &= 12 \tag{1} \\ x - y &= 1 \tag{2} \end{align}""" to "2x + 3y = 12 (1)\nx − y = 1 (2)",
            """\not\exists x""" to "∄x", """A \not\subset B""" to "A ⊄ B", """a \not\Rightarrow b""" to "a ⇒\u0338 b", """\begin{aligned} a &= b \newline c &= d \end{aligned}""" to "a = b\nc = d",
            """\mathbf{v} = \mathbf{12}""" to "v = 12", """1 + \dotsm + n""" to "1 + ⋯ + n"
        )
        for ((latex, text) in expected) assertEquals(latex, text, plain(latex))
        assertEquals("one mark for each line", "5\u0332\u0332", plain("""\underline{\underline{5}}"""))
        assertTrue("struck out, as the font has no sign for it", mathMl("""a \not\Rightarrow b""").contains("<mrow class=\"st\"><mo form=\"infix\">⇒</mo></mrow>"))
        assertTrue(mathMl("""\frac{3}{\not 4}""").contains("<mrow class=\"st\"><mrow><mn>4</mn></mrow></mrow>"))
    }

    @Test
    fun whatIsOnlyForThePageOfLatexDoesNotShow() {
        val expected = mapOf(
            """\begin{array}[t]{cc} 1 & 2 \end{array}""" to "1, 2", """\begin{aligned}[t] a &= b \end{aligned}""" to "a = b", """\begin{flalign} a &= b \\ c &= d \end{flalign}""" to "a = b\nc = d",
            """\require{cancel} \cancel{3}""" to "3", """12\smash[b]{)}156""" to "12)156", """\strut x""" to "x"
        )
        for ((latex, text) in expected) assertEquals(latex, text, plain(latex))
    }

    @Test
    fun bracketsAreAsHighAsWhatTheyHold() {
        fun stretchy(latex: String) = Regex("stretchy=\"(\\w+)\"[^>]*>[()]<").findAll(mathMl(latex)).map { it.groupValues[1] }.toList()
        assertEquals("a low one stands close to its letter", listOf("false", "false"), stretchy("""\left(x\right)"""))
        assertEquals(listOf("false", "false"), stretchy("""\left(x_1^2 + 1\right)"""))
        assertEquals(listOf("true", "true"), stretchy("""\left(\frac{1}{2}\right)"""))
        assertEquals(listOf("true", "true"), stretchy("""\left(\sum_{k=1}^n k\right)"""))
        val limits = mathMl("""\frac{x^2}{2} \Big|_0^1""")
        assertTrue(limits, limits.contains(Regex("<msubsup><mrow><mo [^>]*minsize=\"1.6em\" maxsize=\"1.6em\">\\|</mo></mrow>")))
        assertTrue("each size its own", listOf("big", "Big", "bigg", "Bigg").map { Regex("minsize=\"([^\"]*)").find(mathMl("\\$it("))!!.groupValues[1].removeSuffix("em").toDouble() }.zipWithNext().all { (a, b) -> a < b })
        assertTrue("the space of a sign between two sides", mathMl("""x \bigm| y""").contains("lspace=\".28em\""))
    }

    @Test
    fun fractionsAndBoldTypeAsWritten() {
        assertEquals("full size within a sentence", "<mfrac displaystyle=\"true\"><mrow><mn>1</mn></mrow><mrow><mn>2</mn></mrow></mfrac>", mathMl("""\dfrac12"""))
        assertFalse(mathMl("""\frac12""").contains("displaystyle"))
        val bold = mathMl("""\mathbf{x_1 = 5}""")
        assertTrue(bold, bold.contains(">\uD835\uDC31</mi>") && bold.contains("<mn class=\"bd\">1</mn>") && bold.contains("<mn class=\"bd\">5</mn>"))
        assertEquals("<mi class=\"bd\">α</mi>", mathMl("""\boldsymbol{\alpha}"""))
    }

    @Test
    fun signsWithinWordsStay() {
        val cases = """|x| = \begin{cases} x & \text{if ${'$'}x \ge 0${'$'}} \\ -x & \text{if ${'$'}x \lt 0${'$'}} \end{cases}"""
        assertTrue(plain(cases), plain(cases).let { it.contains("if x ≥ 0") && it.contains("if x < 0") })
        assertTrue(mathMl(cases), mathMl(cases).contains("<mtext>if\u00A0</mtext>") && mathMl(cases).contains("≥"))
        val expected = mapOf(
            """\text{since \(a \neq 0\), so}""" to "since a ≠ 0, so", """20\,\text{\textdegree C}""" to "20 °C", """\text{20 \euro}""" to "20 €", """\text{x \ge 0}""" to "x ≥ 0",
            """\text{costs \${'$'}5}""" to "costs ${'$'}5", """\text{an odd ${'$'}}""" to "an odd "
        )
        for ((latex, text) in expected) assertEquals(latex, text, plain(latex))
    }

    @Test
    fun marksStandOverTheirLetters() {
        fun mark(latex: String) = Regex("<mo stretchy=\"(true|false)\"[^>]*>([^<]*)</mo></mover>").find(mathMl(latex))!!.let { it.groupValues[1] + it.groupValues[2] }
        for (command in listOf("overrightarrow", "vec")) assertEquals(command, "false→", mark("\\$command{i}"))
        assertEquals("false^", mark("""\widehat{i}"""))
        assertEquals("false‾", mark("""\overline{i}"""))
        assertEquals("true\u20D7", mark("""\overrightarrow{AB}"""))
        assertEquals("true\u0302", mark("""\widehat{ABC}"""))
        assertEquals("a tilde never grows", "false~", mark("""\widetilde{AB}"""))
        assertEquals("a line over several letters is one piece", "<mrow class=\"ol\"><mrow><mi>A</mi><mi>B</mi></mrow></mrow>", mathMl("""\overline{AB}"""))
        assertEquals("<mrow class=\"ul\"><mrow><mn>5</mn></mrow></mrow>", mathMl("""\underline{5}"""))
    }

    /** The prime of f′ is made to stand small above: as an ordinary sign it would be tiny and float over its letter. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theFontHasItsSmallFormsForEveryScript() {
        val paint = Paint().apply { typeface = Typeface.createFromAsset(app.assets, FONT); textSize = 1000f }
        fun prime() = Rect().also { paint.getTextBounds("′", 0, 1, it) }
        val usual = prime()
        paint.fontFeatureSettings = "\"ssty\""
        val small = prime()
        assertTrue("$usual $small", small.height() > usual.height() * 1.3f && small.bottom > usual.bottom + 200)
        assertTrue(MathMl.STYLE.contains(Regex("msup>\\*\\+\\*[^}]*font-feature-settings:\"ssty\"")))
    }

    /** Chromium leaves as much room as the widest form of a sign needs: there would be a gap after √27. */
    @Test
    fun theFontsRootSignsAreEquallyWide() {
        val font = TTFParser().parse(app.assets.open(FONT))
        val table = ByteBuffer.wrap(font.getTableBytes(font.tableMap.getValue("MATH")))
        fun at(i: Int) = table.getShort(i).toInt() and 0xffff
        val growing = at(8)
        val signs = growing + at(growing + 2)
        val root = (0 until at(signs + 2)).first { at(signs + 4 + 2 * it) == font.unicodeCmapLookup.getGlyphId('√'.code) }
        val forms = growing + at(growing + 10 + 2 * root)
        val parts = forms + at(forms)
        val all = (0 until at(forms + 2)).map { at(forms + 4 + 4 * it) } + (0 until at(parts + 4)).map { at(parts + 6 + 10 * it) }
        assertEquals(7, all.size)
        assertEquals(1, all.map(font::getAdvanceWidth).toSet().size)
    }

    @Test
    fun everyKindOfTableHasItsOwnSpaces() {
        fun gaps(latex: String) = Regex("class=\"g\"").findAll(mathMl(latex)).count()
        assertEquals(1, gaps("""\begin{align*} x &= 1 & y &= 2 \end{align*}"""))
        assertEquals("a system of equations", 0, gaps("""\begin{alignedat}{2} 2x &+ 3y &&= 12 \end{alignedat}"""))
        val array = mathMl("""\begin{eqnarray} x &=& 3 \end{eqnarray}""")
        assertTrue(array, !array.contains("class=\"g\"") && array.contains("class=\"eq\"") && Regex("-webkit-(\\w+)").findAll(array).map { it.groupValues[1] }.toList() == listOf("right", "center", "left") && array.contains("class=\"m\""))
        assertEquals("2x + 3y = 12", plain("""\begin{alignedat}{2} 2x &+ 3y &&= 12 \end{alignedat}"""))
        val real = mathMl("""\begin{array}{rl} 3 & \text{apples} \\ 12 & \text{pears} \end{array}""")
        assertFalse("a real table keeps its spaces", real.contains("class=\"eq\"") || real.contains("class=\"g\""))
    }

    @Test
    fun aNewLineIsNoBackslash() {
        for (letter in listOf("u", "i", "e")) assertEquals(letter, plain("x = 1 $letter = 2"), plain("x = 1\n$letter = 2"))
        assertEquals("a ≠ b", plain("a \neq b"))
    }

    @Test
    fun signsOfSchoolBooksAreKnown() {
        val expected = mapOf(
            "\\nearrow" to "↗", "\\searrow" to "↘", "\\longleftrightarrow" to "⟷", "\\sphericalangle" to "∢", "\\smallsetminus" to "∖", "\\subsetneq" to "⊊", "\\overset{\\frown}{AB}" to "⌢AB",
            "\\overleftrightarrow{AB}" to "A\u20E1B\u20E1"
        )
        for ((latex, text) in expected) assertEquals(latex, text, plain(latex))
        assertTrue("an arrow of the font that grows", mathMl("""\overrightarrow{AB}""").contains("stretchy=\"true\" lspace=\"0\" rspace=\"0\">\u20D7<"))
        assertTrue(mathMl("""1\phantom{0}5""").contains("class=\"hd\"><mrow><mn>0</mn>"))
        assertTrue("no space after such a comma", mathMl("""0{,}\overline{6}""").contains("<mo stretchy=\"false\" lspace=\"0\" rspace=\"0\">,</mo>"))
    }

    @Test
    fun linesAndColumnsOfTables() {
        val sum = mathMl("""\begin{array}{r} 12 \\ + 5 \\ \hline 17 \\ \hline \end{array}""")
        assertEquals("a line above the result and one below it", listOf("t b"), Regex("class=\"([^\"]*)\"").findAll(sum).map { it.groupValues[1] }.toList())
        assertEquals("a line under some columns leaves nothing behind", "1, 2\n3, 4", plain("""\begin{array}{cc} 1 & 2 \\ \cline{1-2} 3 & 4 \end{array}"""))
        val two = mathMl("""\begin{aligned} x &= 1 & y &= 2 \end{aligned}""")
        assertEquals("the second equation stands apart", 1, Regex("class=\"g\"").findAll(two).count())
    }

    @Test
    fun aLineIsWordsAndFormulas() {
        fun read(text: String) = Solution.line(text).joinToString("|") { if (it is Piece.Formula) "[" + MathText.of(it.term) + "]" else (it as Piece.Words).text }
        assertEquals("For |[x = 3]|: |[2 · 3]", read("""For \(x = 3\): \(2 \cdot 3\)"""))
        assertEquals("other ways to mark one", "So |[x²]| or |[x³]|.", read("""So ${'$'}x^2${'$'} or \[x^3\]."""))
        assertEquals("prices aren't formulas", "A pen costs $5 and a book $12.", read("A pen costs $5 and a book $12."))
        assertEquals("nor are these", "It is $5-$6.", read("""It is \$5-\$6."""))
        assertEquals("[1/2 + x]", read("""\frac{1}{2} + x"""))
        assertEquals("a formula within the words of another", "Since |[x ∈ ℝ with x > 0, so]| it follows.", read("""Since \(x \in \mathbb{R} \text{ with \(x > 0\), so}\) it follows."""))
        assertEquals("[a b c]| and |[x]", read("""${'$'}\text{a ${'$'}b${'$'} c}${'$'} and ${'$'}x${'$'}"""))
        assertEquals("a brace too many", "[x = 1/2]| and |[y]", read("""\( x = \frac{1}{2 \) and \(y\)"""))
        assertEquals("Bold words", read("**Bold** words"))
        assertEquals("", read("  "))
    }

    @Test
    fun longFormulasBreakBeforeTheirSigns() {
        val html = MathMl.of(Latex.read("a = b + (c + d) - e = f"), tall = false)
        assertEquals("in brackets nothing breaks", listOf("a", "=b", "+(c+d)", "−e", "=f"), html.split("<wbr>").map { it.replace(Regex("<[^>]*>"), "") })
        assertFalse("a short one stays whole", MathMl.of(Latex.read("a = b + c"), tall = false).contains("<wbr>"))
        assertEquals("on a line of its own it may break before an equals sign", 2, MathMl.of(Latex.read("a = b + c"), tall = true).split("<wbr>").size)
        assertTrue("the screen reader gets it as one", html.contains("aria-label=\"a = b + (c + d) − e = f\""))
    }

    @Test
    fun theAnswerIsReadAndWhatIsNoExerciseIsNone() {
        val s = solution(Exercises.german, "de-DE")
        assertEquals(listOf("Aufgabe", "Lösung", "Ergebnis"), listOf(s.exerciseTitle, s.solutionTitle, s.answerTitle))
        assertEquals(3, s.steps.size)
        assertNull(Solution.of(JSONObject(Exercises.nothing), "en"))
        assertNull("recognised, but nothing came", Solution.of(JSONObject(Exercises.nothing).put("recognised", true), "en"))
        assertNotNull("without headings the English ones", solution(JSONObject(Exercises.german).apply { remove("headings") }.toString()).let { it.answerTitle == "Answer" })
        assertTrue(Solution.prompt(Locale.forLanguageTag("pt-BR")).contains("Portuguese (Brazil) (pt-BR)"))
        assertTrue("1,000 would get a gap after its comma", Solution.prompt(Locale.UK).contains("a comma in a number is written {,}"))
    }

    @Test
    fun theFirstFrameIsTwiceAsWideAsHigh() {
        for ((w, h) in listOf(3000f to 4000f, 4000f to 3000f, 4000f to 1000f)) {
            val f = MathModel.firstFrame(w, h)
            assertEquals(2f, f.width / f.height, 0.001f)
            assertEquals("in the middle", w / 2, (f.topLeft.x + f.bottomRight.x) / 2, 0.1f)
            assertEquals(h / 2, (f.topLeft.y + f.bottomRight.y) / 2, 0.1f)
            assertTrue(f.width <= w * 0.801f && f.height <= h * 0.801f)
        }
        assertEquals(2400f, MathModel.firstFrame(3000f, 4000f).width, 0.1f)
    }

    @Test
    fun mathMlNeedsChromium109() {
        assertEquals(listOf(false, true, true, false), listOf("108.0.5359.128", "109.0.5414.86", "143.0.1", null).map { MathModel.knowsMathMl(it) })
    }

    @Test
    fun thePageHoldsNothingThatRunsOrLoads() {
        val bad = JSONObject(Exercises.equation).put("answer", org.json.JSONArray(listOf("<script>x</script> <a href=http://x>y</a>")))
        val html = SolutionPage.body(solution(bad.toString()), null, true)
        assertFalse(html.contains("<script") || html.contains("<a "))
        assertTrue("from right to left", SolutionPage.body(solution(Exercises.arabic, "ar-EG"), null, true).contains("dir=\"rtl\""))
        assertTrue(HtmlPdf.document("", HtmlPdf.paper()).contains("font-src data:"))
        val old = SolutionPage.body(solution(Exercises.equation), null, false)
        assertTrue(old, !old.contains("<math") && old.contains("x₁ = 3"))
    }

    @Test
    fun theFigureHasANameAndASizeOfItsOwn() {
        val html = SolutionPage.body(solution(JSONObject(Exercises.geometry).apply { getJSONObject("headings").put("exercise", "A \"b\" <c>") }.toString()), byteArrayOf(1), true)
        assertTrue(html, html.contains("<img alt=\"A &quot;b&quot; &lt;c&gt;\" src="))
        // A WebView that isn't laid out yet has no height to take a part of.
        assertFalse(SolutionPage.style(app).substringAfter(MathMl.STYLE).contains("vh"))
        val colours = SolutionPage.Colours("#fff", "#000", "#777")
        assertTrue("room for an arrow that is wider than its letters", SolutionPage.screen("", "", colours).contains(Regex("p\\.f\\{[^}]*padding:\\.1em \\.5em;margin-left:-\\.5em")))
    }

    /** For somebody to look at in a browser: robolectric has none. */
    @Test
    fun pagesToLookAt() {
        val folder = File(System.getenv("PRINTJET_SHOTS") ?: return).apply { mkdirs() }
        val style = SolutionPage.style(app)
        val light = SolutionPage.Colours("#fbf8fd", "#1b1b1f", "#777680")
        val dark = SolutionPage.Colours("#121318", "#e4e1e9", "#918f9a")
        val pages = mapOf("equation" to "en", "calculus" to "en", "geometry" to "en", "german" to "de", "arabic" to "ar")
        val json = listOf(Exercises.equation, Exercises.calculus, Exercises.geometry, Exercises.german, Exercises.arabic)
        pages.entries.zip(json).forEach { (p, j) ->
            val body = SolutionPage.body(solution(j, p.value), null, true)
            File(folder, "math-${p.key}.html").writeText(SolutionPage.screen(body, style, if (p.key == "calculus") dark else light))
            File(folder, "math-${p.key}-print.html").writeText(HtmlPdf.document(body, HtmlPdf.paper(Locale.UK), style))
        }
        val more = listOf(
            """\begin{array}{r} 12 \\ + 5 \\ \hline 17 \\ \hline\hline \end{array}""", """\begin{aligned} x &= 1 & y &= 2 \\ x+1 &= 2 & y-1 &= 1 \end{aligned}""", """0{,}\overline{6} = 0.\overline{27}""",
            """\overrightarrow{AB} + \widehat{ABC} + \overleftrightarrow{CD} + \overset{\frown}{AB} + \widetilde{xyz} + \vec{v}""", """1\phantom{000}5 \nearrow \searrow \longleftrightarrow \sphericalangle ABC""",
            """\overleftrightarrow{AB} \quad (O; \overrightarrow{i}, \overrightarrow{j}) \quad 2\widehat{i} \quad \widehat{l} \quad \overline{l} \quad \widetilde{AB}""", """\begin{eqnarray} x + 2 &=& 5 \\ x &=& 3 \end{eqnarray}""",
            """\begin{alignedat}{2} 2x &+ 3y &&= 12 \\ x &- y &&= 1 \end{alignedat} \quad \begin{array}{rl} 3 & \text{apples} \\ 12 & \text{pears} \end{array}""",
            """|x| = \begin{cases} x & \text{if ${'$'}x \ge 0${'$'}} \\ -x & \text{if ${'$'}x < 0${'$'}} \end{cases}""",
            """\frac{x^2 + 2x + 1}{x + 1} = \frac{(x + 1)^2}{x + 1}""",
            """\begin{align} 2x + 3y &= 12 \tag{1} \\ x - y &= 1 \tag{2} \end{align} \quad a \not\Rightarrow b \quad A \not\subset B \quad \frac{3}{\not 4}""", """12\overline{\smash{)}156} \quad \underline{\underline{x = 5}} \quad \overline{AB}""",
            """\frac{x^2}{2} \Big|_0^1 \quad \left(x\right) \quad \left(x_1^2 + 1\right) \quad \left]0; 1\right[ \quad \dfrac{\dfrac12}{\dfrac34} \quad \frac{\frac12}{\frac34} \quad \mathbf{x_1 = 12{,}5}""",
            """f'(x) + y'' + \sqrt{27} = 3\sqrt3 \quad e^{\sqrt{x}} \quad \frac{\cancel{12} \cdot 5}{\cancel{12}} \quad \frac{\cancel{(x - 2)}(x + 2)}{\cancel{x - 2}}"""
        )
        val all = (Exercises.formulas + more).joinToString("") { "<p>${MathMl.of(Latex.read(it), true)} &nbsp; ${MathMl.of(Latex.read(it), false)} &nbsp; ${MathText.of(Latex.read(it))}</p>" }
        File(folder, "math-formulas.html").writeText(SolutionPage.screen(all, style, light))
    }

    private companion object { const val FONT = "math/STIXTwoMath-subset.ttf" }
}
