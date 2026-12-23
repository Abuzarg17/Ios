package app.printjet.math

import org.json.JSONArray
import org.json.JSONObject

/** Answers as the AI gives them, to made-up exercises. */
internal object Exercises {

    private fun answer(exercise: List<String>, steps: List<Pair<String, List<String>>>, answer: List<String>, figure: Boolean = false, headings: List<String> = listOf("Exercise", "Solution", "Answer")) =
        JSONObject().put("recognised", true).put("figure", figure)
            .put("headings", JSONObject().put("exercise", headings[0]).put("solution", headings[1]).put("answer", headings[2]))
            .put("exercise", JSONArray(exercise))
            .put("steps", JSONArray(steps.map { (title, lines) -> JSONObject().put("title", title).put("lines", JSONArray(lines)) }))
            .put("answer", JSONArray(answer)).toString()

    val equation = answer(
        listOf("""Solve \(2x^2 - 8x + 6 = 0\)."""),
        listOf(
            "Write down the formula" to listOf("""With \(a = 2\), \(b = -8\) and \(c = 6\), the two solutions are""", """\(x_{1,2} = \frac{-b \pm \sqrt{b^2 - 4ac}}{2a}\)"""),
            "Put in the numbers" to listOf("""\(x_{1,2} = \frac{8 \pm \sqrt{(-8)^2 - 4 \cdot 2 \cdot 6}}{2 \cdot 2} = \frac{8 \pm \sqrt{16}}{4} = \frac{8 \pm 4}{4}\)"""),
            "Check" to listOf("""For \(x = 3\): \(2 \cdot 3^2 - 8 \cdot 3 + 6 = 18 - 24 + 6 = 0\)""")
        ),
        listOf("""\(x_1 = 3, \quad x_2 = 1\)""")
    )

    val calculus = answer(
        listOf("""Find \(f'(x)\) for \(f(x) = \frac{\sin 2x}{x^3}\), and the integral""", """\(\int_0^{\pi} \left( \frac{x}{2} + \cos x \right) dx\)"""),
        listOf(
            "Use the quotient rule" to listOf("""\(\left(\frac{u}{v}\right)' = \frac{u'v - uv'}{v^2}\)""", """\(f'(x) = \frac{2\cos(2x) \cdot x^3 - \sin(2x) \cdot 3x^2}{x^6} = \frac{2x\cos(2x) - 3\sin(2x)}{x^4}\)"""),
            "Integrate each part" to listOf("""\(\int_0^{\pi} \left( \frac{x}{2} + \cos x \right) dx = \left[ \frac{x^2}{4} + \sin x \right]_0^{\pi} = \frac{\pi^2}{4} \approx 2.47\)""", """\(\lim_{n \to \infty} \sum_{k=1}^{n} \frac{1}{k^2} = \frac{\pi^2}{6}\) isn't needed here.""")
        ),
        listOf("""\(f'(x) = \frac{2x\cos(2x) - 3\sin(2x)}{x^4}\)""", """The integral is \(\frac{\pi^2}{4}\).""")
    )

    val geometry = answer(
        listOf("""In the triangle \(ABC\) the angle at \(C\) is \(90^\circ\), \(\overline{AC} = 3\,\text{cm}\) and \(\overline{BC} = 4\,\text{cm}\). How long is \(\overline{AB}\)?"""),
        listOf("Use Pythagoras" to listOf("""\(\overline{AB}^2 = 3^2 + 4^2 = 25\)""", """\(\overline{AB} = \sqrt{25}\,\text{cm} = 5\,\text{cm}\)""")),
        listOf("""\(\overline{AB} = 5\,\text{cm}\)"""), figure = true
    )

    val german = answer(
        listOf("""Löse das Gleichungssystem \(\begin{cases} 2x + y = 7{,}5 \\ x - y = 1{,}5 \end{cases}\)"""),
        listOf(
            "Beide Gleichungen addieren" to listOf("""Dabei fällt \(y\) weg:""", """\(\begin{aligned} 3x &= 9 \\ x &= 3 \end{aligned}\)"""),
            "Mit einer Matrix" to listOf("""\(\begin{pmatrix} 2 & 1 \\ 1 & -1 \end{pmatrix} \begin{pmatrix} x \\ y \end{pmatrix} = \begin{pmatrix} 7{,}5 \\ 1{,}5 \end{pmatrix}\)"""),
            "Kürzen und untereinander rechnen" to listOf("""\(\frac{\cancel{3} \cdot 5}{\cancel{3} \cdot 7} = \frac{5}{7}\)""", """\(\begin{array}{r|rr} & 1 & 2 \\ \hline 7 & 3 & 1 \end{array}\) und \(\boxed{y = 1{,}5}\), \(\vec{v} \in \mathbb{R}^3\), \(\overbrace{a + b}^{2} \underbrace{c}_{n}\)""")
        ),
        listOf("""\(x = 3\) und \(y = 1{,}5\)"""), headings = listOf("Aufgabe", "Lösung", "Ergebnis")
    )

    val arabic = answer(
        listOf("""أوجد قيمة \(x\) إذا كان \(3x + 5 = 20\)"""),
        listOf("نطرح 5 من الطرفين" to listOf("""\(3x + 5 - 5 = 20 - 5 \Rightarrow 3x = 15 \Rightarrow x = \frac{15}{3} = 5\)""")),
        listOf("""\(x = 5\)"""), headings = listOf("التمرين", "الحل", "الناتج")
    )

    val nothing = JSONObject().put("recognised", false).put("figure", false).put("headings", JSONObject()).put("exercise", JSONArray()).put("steps", JSONArray()).put("answer", JSONArray()).toString()

    /** What a school book has, and what mathematicians add. */
    val formulas = listOf(
        """-3 + (-5) - |-2|""", """2\frac{3}{4} : 0{,}5""", """\sqrt[3]{\frac{27}{8}} = \sqrt{x+1}""", """a_{n+1}^{2} \cdot x'' + y'^2""", """\log_2 8 = 3, \quad \ln e = 1""",
        """\sin^2 x + 2\cos x \tan(x)""", """\binom{n}{k} = \frac{n!}{k!(n-k)!}""", """\left\{ x \in \mathbb{R} \mid x \ge \tfrac12 \right\}""", """\begin{vmatrix} a & b \\ c & d \end{vmatrix} = ad - bc""",
        """\oint_C \vec{F} \cdot d\vec{r} = \iint_S (\nabla \times \mathbf{F}) \cdot d\mathbf{S}""", """12\ \mathrm{m/s^2} \text{ if } v > 5""", """\prod_{i=1}^{n} \hat{x}_i \neq \emptyset""", """a \equiv b \pmod{7}""",
        """\underset{x \to 0}{\lim} \frac{\sin x}{x} \xrightarrow{n} 1""", """25\% \text{ of } \$40"""
    )
}
