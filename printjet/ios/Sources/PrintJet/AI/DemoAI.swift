import Foundation

/// Stands in for the AI on the sample screens: no question leaves the simulator, and no key is needed.
final class DemoAI: Claude {
    static func install() { if DemoMode.isOn { Claude.standIn = DemoAI() } }

    private static let answer = """
    ## The agreement in short

    A flat with two rooms is let for living only.

    - **Rent:** 740 a month, on the third working day
    - **Deposit:** two months' rent, back within six months
    - **Notice:** three months for either side

    | What | How much |
    |---|---|
    | Rent | 740 |
    | Deposit | 1,480 |

    Damage has to be reported at once (point 4). Nothing is said about pets or about who pays for small repairs.
    """

    override func ask(_ turns: [Turn], onText: @escaping (String) async -> Void) async throws -> Answer {
        for part in [0.3, 0.7] { await onText(String(Self.answer.prefix(Int(Double(Self.answer.count) * part)))) }
        return Answer(text: Self.answer)
    }

    override func extract(_ prompt: String, files: [Attachment], form: JSON) async throws -> JSON {
        if form == MathsSolution.form { return MathsDemo.answer }
        if form == ReceiptReader.form { return ReceiptDemo.answer }
        return ["suggestions": ["List the dates and sums", "Say what is missing", "Write to the landlord"]]
    }
}
