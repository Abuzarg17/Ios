import UIKit

/// Math on the sample screens: `-PJScreen tool-maths` shows a drawn exercise in its frame, `tool-maths-solved` its solution.
@MainActor
enum MathsDemo {
    static var isWanted: Bool { DemoMode.screen?.hasPrefix("tool-maths") == true }
    static var isSolved: Bool { DemoMode.screen == "tool-maths-solved" }

    static var files: [ToolFile] {
        let size = CGSize(width: 1200, height: 1600)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let data = UIGraphicsImageRenderer(size: size, format: format).jpegData(withCompressionQuality: 0.9) { ctx in
            UIColor(red: 0.96, green: 0.95, blue: 0.91, alpha: 1).setFill()
            ctx.fill(CGRect(origin: .zero, size: size))
            func write(_ text: String, _ y: CGFloat, _ font: UIFont) { (text as NSString).draw(at: CGPoint(x: 170, y: y), withAttributes: [.font: font, .foregroundColor: UIColor.darkGray]) }
            write("Exercise 4", 480, .boldSystemFont(ofSize: 54))
            write("Solve for x:", 620, .systemFont(ofSize: 54))
            write("x² − 5x + 6 = 0", 760, .italicSystemFont(ofSize: 84))
        }
        let file = ToolFolder.new().appendingPathComponent("Exercise.jpg")
        try? data.write(to: file)
        return [ToolFile(url: file)]
    }

    nonisolated static let answer: JSON = [
        "recognised": true,
        "headings": ["exercise": "Exercise", "solution": "Solution", "answer": "Answer"],
        "exercise": ["Solve for \\(x\\):", "\\(x^2 - 5x + 6 = 0\\)"],
        "figure": false,
        "steps": [
            ["title": "Read off p and q", "lines": ["The equation has the form \\(x^2 + px + q = 0\\) with \\(p = -5\\) and \\(q = 6\\)."]],
            ["title": "Use the formula", "lines": ["\\(x_{1,2} = -\\frac{p}{2} \\pm \\sqrt{\\left(\\frac{p}{2}\\right)^2 - q}\\)", "\\(x_{1,2} = \\frac{5}{2} \\pm \\sqrt{\\frac{25}{4} - 6} = \\frac{5}{2} \\pm \\frac{1}{2}\\)"]],
            ["title": "Check", "lines": ["\\(3^2 - 5 \\cdot 3 + 6 = 0\\) and \\(2^2 - 5 \\cdot 2 + 6 = 0\\)"]],
        ],
        "answer": ["\\(x_1 = 3\\) and \\(x_2 = 2\\)"],
    ]
}
