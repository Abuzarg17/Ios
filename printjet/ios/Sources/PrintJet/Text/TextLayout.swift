import Foundation

/// Puts what was read on a page in order: lines, and tables where the columns are clear from the places.
enum TextLayout {
    /**
     [lines] as read, each in one or more pieces with room between them, their boxes 0 to 1 on a page of
     [size]. A piece that isn't in a table stays with the rest of its line.
     */
    static func page(_ lines: [[OcrLine]], size: CGSize, source: TextSource) -> TextPage {
        // Heights are compared with widths here, so both in one measure; each piece with a number of its own.
        var all: [Read] = []
        let full = lines.compactMap { line -> [Read]? in
            let some = line.filter { !$0.text.isBlank }
            guard !some.isEmpty else { return nil }
            let from = all.count
            for p in some {
                let b = TextBox(p.box)
                let text = p.text.trimmingCharacters(in: .whitespacesAndNewlines)
                all.append(Read(id: all.count, text: text, letters: Double(text.count), sure: Double(p.sure),
                                box: TextBox(b.left * size.width, b.top * size.height, b.right * size.width, b.bottom * size.height)))
            }
            return Array(all[from...])
        }
        func part(_ b: TextBox) -> TextBox { size.width > 0 && size.height > 0 ? TextBox(b.left / size.width, b.top / size.height, b.right / size.width, b.bottom / size.height) : .page }
        func piece(_ id: Int, _ p: [Read]) -> TextPart { .piece(TextPiece(id: id, box: part(.around(p.map(\.box))), text: p.map(\.text).joined(separator: " "))) }

        let tables = tables(all, size.width)
        var inTable: [Int: Int] = [:]
        for (i, t) in tables.enumerated() { for p in t.rows.joined() { inTable[p.id] = i } }
        var written = Set<Int>(), parts: [TextPart] = []
        for line in full {
            for p in line {
                if let i = inTable[p.id], written.insert(i).inserted { parts.append(.table(tables[i].table(parts.count, part))) }
            }
            // A line that is only partly in the table keeps the rest.
            let rest = line.filter { inTable[$0.id] == nil }
            if !rest.isEmpty { parts.append(piece(parts.count, rest)) }
        }
        // Long lines count more than short ones.
        var letters = 0.0, sure = 0.0
        for p in all {
            letters += p.letters
            sure += p.sure * p.letters
        }
        return TextPage(parts: parts, source: source, sure: letters == 0 ? 1 : sure / letters)
    }

    /// The words of one line as pieces, cut where there is as much room as between columns. [ratio] is the page's width for its height.
    static func pieces(_ words: [OcrLine], ratio: CGFloat) -> [OcrLine] {
        var out: [OcrLine] = []
        for word in words where !word.text.isBlank {
            guard let last = out.last else { out.append(word); continue }
            // From right to left the next word stands before the last one.
            let gap = max(word.box.minX - last.box.maxX, last.box.minX - word.box.maxX) * ratio
            if gap > max(word.box.height, last.box.height) { out.append(word) } else { out[out.count - 1] = OcrLine(text: last.text + " " + word.text, box: last.box.union(word.box), sure: min(last.sure, word.sure)) }
        }
        return out
    }

    private struct Read {
        var id: Int
        var text: String
        var letters: Double
        var sure: Double
        var box: TextBox

        var high: Double { box.height }
        var middle: Double { (box.top + box.bottom) / 2 }
    }

    private struct Found {
        var rows: [[Read]]
        var columns: [ClosedRange<Double>]

        func table(_ id: Int, _ part: (TextBox) -> TextBox) -> TextTable {
            let box = part(.around(rows.joined().map(\.box)))
            // Rows whose only piece goes on with the cell above belong to that row.
            var merged: [[[Read]]] = []
            for row in rows {
                if let last = merged.last, let c = column(row[0]), TextLayout.goesOn(last[c], row) {
                    merged[merged.count - 1][c].append(row[0])
                } else {
                    merged.append(columns.indices.map { c in row.filter { column($0) == c } })
                }
            }
            var across: [Double] = [box.left], down: [Double] = [box.top], cells: [TextCell] = []
            for c in columns.indices.dropFirst() {
                let middle: Double = (columns[c - 1].upperBound + columns[c].lowerBound) / 2
                across.append(part(TextBox(middle, 0, 1, 1)).left)
            }
            for (r, row) in merged.enumerated() {
                if r > 0 {
                    let before: Double = TextBox.around(merged[r - 1].joined().map(\.box)).bottom, next: Double = TextBox.around(row.joined().map(\.box)).top
                    down.append(part(TextBox(0, (before + next) / 2, 1, 1)).top)
                }
                for (c, pieces) in row.enumerated() {
                    let at: TextBox? = pieces.isEmpty ? nil : part(.around(pieces.map(\.box)))
                    cells.append(TextCell(row: r, column: c, text: pieces.map(\.text).joined(separator: " "), at: at))
                }
            }
            return TextTable(id: id, box: box, columns: across + [box.right], rows: down + [box.bottom], cells: cells)
        }

        private func column(_ p: Read) -> Int? { TextLayout.column(p, columns) }

        func isTable(_ width: Double) -> Bool {
            let several: [[Read]] = rows.filter { $0.count > 1 }, filled: Int = several.reduce(0) { $0 + $1.count }
            guard several.count >= (columns.count > 2 ? 2 : 3), filled * 2 >= several.count * columns.count else { return false }
            guard columns.count == 2 else { return true }
            // Running text in two columns, or a list with its numbers.
            var wide = 0.0, letters = 0.0, count = 0.0
            for p in rows.joined() {
                wide += p.box.width
                letters += p.letters
                count += 1
            }
            let isProse = wide > width * 0.3 * count || letters > 45 * count, marks = several.filter { TextLayout.isMark($0[0].text) }.count
            return !isProse && marks * 5 < several.count * 4
        }
    }

    private static func tables(_ pieces: [Read], _ width: Double) -> [Found] {
        var rows: [[Read]] = []
        for p in pieces.sorted(by: { ($0.middle, $0.id) < ($1.middle, $1.id) }) {
            let row: [Read] = rows.last ?? [], middle: Double = row.reduce(0.0) { $0 + $1.middle } / Double(max(1, row.count))
            if !row.isEmpty, abs(middle - p.middle) < p.high * 0.45 { rows[rows.count - 1].append(p) } else { rows.append([p]) }
        }
        for i in rows.indices { rows[i].sort { $0.box.left < $1.box.left } }
        var out: [Found] = [], from = 0
        while from < rows.count {
            guard rows[from].count > 1 else { from += 1; continue }
            var to = from + 1, columns = Columns()
            _ = columns.take(rows[from..<to])
            while to < rows.count, near(rows[to - 1], rows[to]), case var next = columns, next.take(rows[from...to]) { (columns, to) = (next, to + 1) }
            // It ends with a row that has columns, or with the rest of a cell.
            let end = to
            while rows[to - 1].count < 2, !goesOn(rows[to - 2], rows[to - 1]) { to -= 1 }
            if to < end { columns = Columns(rows[from..<to]) }
            if let columns = columns.found, case let found = Found(rows: Array(rows[from..<to]), columns: columns), found.isTable(width) {
                out.append(found)
                from = to
            } else {
                from += 1
            }
        }
        return out
    }

    /// Whether [row] is only the next line of a cell in the row before it.
    private static func goesOn(_ before: [Read], _ row: [Read]) -> Bool {
        guard row.count == 1, let p = row.first else { return false }
        return before.contains { abs($0.box.left - p.box.left) < p.high && p.box.top - $0.box.bottom < p.high * 0.6 }
    }

    private static func near(_ a: [Read], _ b: [Read]) -> Bool {
        guard let top = b.map(\.box.top).min(), let bottom = a.map(\.box.bottom).max(), let high = b.map(\.high).max() else { return false }
        return top - bottom < high * 2.5
    }

    private static func column(_ p: Read, _ columns: [ClosedRange<Double>]) -> Int? { columns.firstIndex { p.box.left <= $0.upperBound && p.box.right >= $0.lowerBound } }

    /// Where the columns of some rows are. A page can have thousands of rows, and most stand where those before them do.
    private struct Columns {
        /// Nil if a row has two pieces in one of them, or if there is only one.
        private(set) var found: [ClosedRange<Double>]?
        private var high = 0.0, count = 0.0
        /// The widest gap within a column, and the narrowest between two: they stay as they are if the least gap that parts two lies between these.
        private var hole = 0.0, room = 0.0
        private var gap: Double { high / max(1, count) * 0.4 }

        init() {}

        init(_ rows: ArraySlice<[Read]>) {
            rows.joined().forEach { add($0) }
            look(rows)
        }

        /// Whether [rows] have columns; all but the last of them were taken before.
        mutating func take(_ rows: ArraySlice<[Read]>) -> Bool {
            let new = rows[rows.endIndex - 1]
            new.forEach { add($0) }
            if !fit(new) { look(rows) }
            return found != nil
        }

        private mutating func add(_ p: Read) {
            high += p.high
            count += 1
        }

        /// Puts a row where the others stand; false if it isn't as easy as that.
        private mutating func fit(_ row: [Read]) -> Bool {
            guard var all = found, case let gap = gap, gap > hole, gap <= room else { return false }
            var last = -1
            for p in row {
                let near = all.indices.filter { p.box.left < all[$0].upperBound + gap && p.box.right > all[$0].lowerBound - gap }
                guard near.count == 1, near[0] > last, case let c = all[near[0]] else { return false }
                last = near[0]
                hole = max(hole, p.box.left - c.upperBound, c.lowerBound - p.box.right)
                all[last] = min(c.lowerBound, p.box.left)...max(c.upperBound, p.box.right)
            }
            found = all
            room = zip(all, all.dropFirst()).map { $1.lowerBound - $0.upperBound }.min() ?? 0
            return true
        }

        /// All of them anew.
        private mutating func look(_ rows: ArraySlice<[Read]>) {
            var out: [ClosedRange<Double>] = []
            (hole, room) = (0, .infinity)
            for p in rows.joined().sorted(by: { $0.box.left < $1.box.left }) {
                let right = max(p.box.left, p.box.right)
                if let last = out.last, case let free = p.box.left - last.upperBound {
                    if free < gap {
                        hole = max(hole, free)
                        out[out.count - 1] = last.lowerBound...max(last.upperBound, right)
                        continue
                    }
                    room = min(room, free)
                }
                out.append(p.box.left...right)
            }
            found = out.count > 1 && rows.allSatisfy { r in Set(r.map { column($0, out) }).count == r.count } ? out : nil
        }
    }

    /// "•", "3." or "(a)".
    private static func isMark(_ text: String) -> Bool {
        if text.count == 1, let c = text.first, "•▪◦*-–—".contains(c) { return true }
        guard let end = text.last, end == "." || end == ")" else { return false }
        let inside = text.dropLast().drop { $0 == "(" }
        return (1...3).contains(inside.count) && text.count - inside.count <= 2 && inside.allSatisfy { $0.isASCII && ($0.isLetter || $0.isNumber) }
    }
}
