import Foundation

/// Answers as the AI gives them, to made-up exercises.
enum Exercises {
    private static func answer(_ exercise: [String], _ steps: [(String, [String])], _ answer: [String], figure: Bool = false, headings: [String] = ["Exercise", "Solution", "Answer"]) -> JSON {
        func texts(_ all: [String]) -> JSON { .array(all.map { .string($0) }) }
        return [
            "recognised": true, "figure": .bool(figure), "headings": ["exercise": .string(headings[0]), "solution": .string(headings[1]), "answer": .string(headings[2])],
            "exercise": texts(exercise), "steps": .array(steps.map { ["title": .string($0.0), "lines": texts($0.1)] }), "answer": texts(answer),
        ]
    }

    static let equation = answer(
        [#"Solve \(2x^2 - 8x + 6 = 0\)."#],
        [
            ("Write down the formula", [#"With \(a = 2\), \(b = -8\) and \(c = 6\), the two solutions are"#, #"\(x_{1,2} = \frac{-b \pm \sqrt{b^2 - 4ac}}{2a}\)"#]),
            ("Put in the numbers", [#"\(x_{1,2} = \frac{8 \pm \sqrt{(-8)^2 - 4 \cdot 2 \cdot 6}}{2 \cdot 2} = \frac{8 \pm \sqrt{16}}{4} = \frac{8 \pm 4}{4}\)"#]),
            ("Check", [#"For \(x = 3\): \(2 \cdot 3^2 - 8 \cdot 3 + 6 = 18 - 24 + 6 = 0\)"#])
        ],
        [#"\(x_1 = 3, \quad x_2 = 1\)"#]
    )

    static let calculus = answer(
        [#"Find \(f'(x)\) for \(f(x) = \frac{\sin 2x}{x^3}\), and the integral"#, #"\(\int_0^{\pi} \left( \frac{x}{2} + \cos x \right) dx\)"#],
        [
            ("Use the quotient rule", [#"\(\left(\frac{u}{v}\right)' = \frac{u'v - uv'}{v^2}\)"#, #"\(f'(x) = \frac{2\cos(2x) \cdot x^3 - \sin(2x) \cdot 3x^2}{x^6} = \frac{2x\cos(2x) - 3\sin(2x)}{x^4}\)"#]),
            ("Integrate each part", [#"\(\int_0^{\pi} \left( \frac{x}{2} + \cos x \right) dx = \left[ \frac{x^2}{4} + \sin x \right]_0^{\pi} = \frac{\pi^2}{4} \approx 2.47\)"#, #"\(\lim_{n \to \infty} \sum_{k=1}^{n} \frac{1}{k^2} = \frac{\pi^2}{6}\) isn't needed here."#])
        ],
        [#"\(f'(x) = \frac{2x\cos(2x) - 3\sin(2x)}{x^4}\)"#, #"The integral is \(\frac{\pi^2}{4}\)."#]
    )

    static let geometry = answer(
        [#"In the triangle \(ABC\) the angle at \(C\) is \(90^\circ\), \(\overline{AC} = 3\,\text{cm}\) and \(\overline{BC} = 4\,\text{cm}\). How long is \(\overline{AB}\)?"#],
        [("Use Pythagoras", [#"\(\overline{AB}^2 = 3^2 + 4^2 = 25\)"#, #"\(\overline{AB} = \sqrt{25}\,\text{cm} = 5\,\text{cm}\)"#])],
        [#"\(\overline{AB} = 5\,\text{cm}\)"#], figure: true
    )

    static let german = answer(
        [#"Löse das Gleichungssystem \(\begin{cases} 2x + y = 7{,}5 \\ x - y = 1{,}5 \end{cases}\)"#],
        [
            ("Beide Gleichungen addieren", [#"Dabei fällt \(y\) weg:"#, #"\(\begin{aligned} 3x &= 9 \\ x &= 3 \end{aligned}\)"#]),
            ("Mit einer Matrix", [#"\(\begin{pmatrix} 2 & 1 \\ 1 & -1 \end{pmatrix} \begin{pmatrix} x \\ y \end{pmatrix} = \begin{pmatrix} 7{,}5 \\ 1{,}5 \end{pmatrix}\)"#]),
            ("Kürzen und untereinander rechnen", [#"\(\frac{\cancel{3} \cdot 5}{\cancel{3} \cdot 7} = \frac{5}{7}\)"#, #"\(\begin{array}{r|rr} & 1 & 2 \\ \hline 7 & 3 & 1 \end{array}\) und \(\boxed{y = 1{,}5}\), \(\vec{v} \in \mathbb{R}^3\), \(\overbrace{a + b}^{2} \underbrace{c}_{n}\)"#])
        ],
        [#"\(x = 3\) und \(y = 1{,}5\)"#], headings: ["Aufgabe", "Lösung", "Ergebnis"]
    )

    static let arabic = answer(
        [#"أوجد قيمة \(x\) إذا كان \(3x + 5 = 20\)"#],
        [("نطرح 5 من الطرفين", [#"\(3x + 5 - 5 = 20 - 5 \Rightarrow 3x = 15 \Rightarrow x = \frac{15}{3} = 5\)"#])],
        [#"\(x = 5\)"#], headings: ["التمرين", "الحل", "الناتج"]
    )

    static let nothing: JSON = ["recognised": false, "figure": false, "headings": .object([]), "exercise": [], "steps": [], "answer": []]

    /// What a school book has, and what mathematicians add.
    static let formulas = [
        #"-3 + (-5) - |-2|"#, #"2\frac{3}{4} : 0{,}5"#, #"\sqrt[3]{\frac{27}{8}} = \sqrt{x+1}"#, #"a_{n+1}^{2} \cdot x'' + y'^2"#, #"\log_2 8 = 3, \quad \ln e = 1"#,
        #"\sin^2 x + 2\cos x \tan(x)"#, #"\binom{n}{k} = \frac{n!}{k!(n-k)!}"#, #"\left\{ x \in \mathbb{R} \mid x \ge \tfrac12 \right\}"#, #"\begin{vmatrix} a & b \\ c & d \end{vmatrix} = ad - bc"#,
        #"\oint_C \vec{F} \cdot d\vec{r} = \iint_S (\nabla \times \mathbf{F}) \cdot d\mathbf{S}"#, #"12\ \mathrm{m/s^2} \text{ if } v > 5"#, #"\prod_{i=1}^{n} \hat{x}_i \neq \emptyset"#, #"a \equiv b \pmod{7}"#,
        #"\underset{x \to 0}{\lim} \frac{\sin x}{x} \xrightarrow{n} 1"#, #"25\% \text{ of } \$40"#
    ]
}
