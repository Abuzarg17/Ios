import Foundation

/// The columns of a table, found from its lines: they part where a stripe stays free from top to bottom.
struct ConvertColumns {
    /// The stripes that (nearly) no line crosses, and the middle of each.
    private var stripes: [(from: Double, to: Double)]
    private var cuts: [Double]
    /// The size of most of its lines.
    private let size: Double
    /// Its lines with several pieces, and how many of their cells have something in them.
    private var split: Int
    private var filled = 0
    /// Most of its rows are at least so far apart; nil if nothing tells.
    private let step: Double?
    /// Where the text of each column begins.
    private var lefts: [Double] = []

    var count: Int { cuts.count + 1 }

    /// Nil if these lines aren't a table.
    init?(_ rows: ArraySlice<ConvertRow>) {
        let split = rows.filter { $0.pieces.count > 1 }
        guard split.count > 1 else { return nil }
        self.split = split.count
        size = split.map(\.size).sorted()[split.count / 2]
        let left = split.map(\.left).min() ?? 0, right = split.map(\.right).max() ?? 0
        // A long title in the head of a table may cross a stripe.
        let allowed = split.count / 8
        let ends = split.flatMap(\.pieces).flatMap { p -> [(x: Double, change: Int)] in [(p.left, 1), (p.right, -1)] }
        stripes = []
        var open = 0, free: Double?
        for (x, change) in ends.sorted(by: { a, b in a.x != b.x ? a.x < b.x : a.change > b.change }) {
            let before = open
            open += change
            if before > allowed, open <= allowed {
                free = x
            } else if before <= allowed, open > allowed, let from = free {
                if x - from >= Self.least * size, from > left, x < right { stripes.append((from, x)) }
                free = nil
            }
        }
        cuts = stripes.map { ($0.from + $0.to) / 2 }
        let steps = zip(rows, rows.dropFirst()).filter { $1.pieces.count > 1 }.map { $1.middle - $0.middle }.sorted()
        step = steps.isEmpty ? nil : steps[steps.count / 4]
        if cuts.isEmpty || split.count < (cuts.count == 1 ? 3 : 2) { return nil }
        lefts = Array(repeating: .infinity, count: count)
        for p in rows.lazy.flatMap(\.pieces) { lefts[column(of: p)] = min(lefts[column(of: p)], p.left) }
        filled = split.reduce(0) { $0 + cells($1) }
        // A line across the columns isn't in a cell.
        if !isFull || rows.contains(where: { $0.pieces.count == 1 && crosses($0) }) { return nil }
    }

    /// A stripe is at least this wide, in letter sizes.
    private static let least = 0.6

    /// Every column in use, and most cells filled: otherwise it is only text with gaps.
    private var isFull: Bool { Double(filled) >= 0.6 * Double(count * split) }

    private func cells(_ row: ConvertRow) -> Int { Set(row.pieces.map(column)).count }

    /// Goes on with these lines if they leave the stripes free; otherwise it stays as it is.
    mutating func take(_ rows: ArraySlice<ConvertRow>) -> Bool {
        var new = self
        for row in rows {
            if row.pieces.count == 1, crosses(row) { return false }
            for p in row.pieces {
                let n = column(of: p)
                if n > 0 { new.stripes[n - 1].to = min(new.stripes[n - 1].to, p.left) }
                if n < stripes.count { new.stripes[n].from = max(new.stripes[n].from, p.right) }
                new.lefts[n] = min(new.lefts[n], p.left)
            }
            if row.pieces.count > 1 {
                new.split += 1
                new.filled += cells(row)
            }
        }
        guard new.isFull, new.stripes.allSatisfy({ $0.to - $0.from >= Self.least * size }) else { return false }
        new.cuts = new.stripes.map { ($0.from + $0.to) / 2 }
        self = new
        return true
    }

    func crosses(_ row: ConvertRow) -> Bool { cuts.contains { row.left < $0 && row.right > $0 } }

    func column(of p: ConvertPiece) -> Int {
        let at = (p.left + min(p.right, p.left + 1)) / 2
        return cuts.filter { $0 < at }.count
    }

    /**
     Whether [row], of one piece, goes on with the cell [above] it: it stands nearer than the rows do,
     starts with a small letter, or its first word didn't fit in there.
     */
    func sameCell(_ above: ConvertRow, _ row: ConvertRow) -> Bool {
        let n = column(of: row.pieces[0])
        guard let end = above.pieces.last(where: { column(of: $0) == n }), case let far = row.middle - above.middle, far <= 2 * row.size else { return false }
        if let step, far < 0.9 * step { return true }
        if row.pieces[0].text.first?.isLowercase == true { return true }
        return n + 1 < count && ConvertLayout.firstWord(row) + ConvertLayout.gap * row.size > lefts[n + 1] - end.right
    }
}
