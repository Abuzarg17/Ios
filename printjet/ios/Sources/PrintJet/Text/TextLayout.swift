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
                all.append(Read(id: all.count, text: p.text.trimmingCharacters(in: .whitespacesAndNewlines), sure: Double(p.sure),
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
        let letters = all.reduce(0) { $0 + $1.text.count }
        return TextPage(parts: parts, source: source, sure: letters == 0 ? 1 : all.reduce(0) { $0 + $1.sure * Double($1.text.count) } / Double(letters))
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
            let tops = merged.map { r in r.joined().map(\.box.top).min() ?? 0 }, bottoms = merged.map { r in r.joined().map(\.box.bottom).max() ?? 0 }
            let across = columns.indices.dropFirst().map { part(TextBox((columns[$0 - 1].upperBound + columns[$0].lowerBound) / 2, 0, 1, 1)).left }
            let down = merged.indices.dropFirst().map { part(TextBox(0, (bottoms[$0 - 1] + tops[$0]) / 2, 1, 1)).top }
            return TextTable(id: id, box: box, columns: [box.left] + across + [box.right], rows: [box.top] + down + [box.bottom], cells: merged.enumerated().flatMap { r, row in
                row.enumerated().map { c, p in TextCell(row: r, column: c, text: p.map(\.text).joined(separator: " "), at: p.isEmpty ? nil : part(.around(p.map(\.box)))) }
            })
        }

        private func column(_ p: Read) -> Int? { TextLayout.column(p, columns) }

        func isTable(_ width: Double) -> Bool {
            let several = rows.filter { $0.count > 1 }
            guard several.count >= (columns.count > 2 ? 2 : 3), Double(several.reduce(0) { $0 + $1.count }) >= Double(several.count * columns.count) * 0.5 else { return false }
            guard columns.count == 2 else { return true }
            // Running text in two columns, or a list with its numbers.
            let pieces = rows.joined(), count = Double(pieces.count)
            let prose = pieces.reduce(0) { $0 + $1.box.width } / count > width * 0.3 || Double(pieces.reduce(0) { $0 + $1.text.count }) / count > 45
            let list = Double(several.filter { TextLayout.isMark($0[0].text) }.count) >= Double(several.count) * 0.8
            return !prose && !list
        }
    }

    private static func tables(_ pieces: [Read], _ width: Double) -> [Found] {
        var rows: [[Read]] = []
        for p in pieces.sorted(by: { ($0.middle, $0.id) < ($1.middle, $1.id) }) {
            if let row = rows.last, abs(row.reduce(0) { $0 + $1.middle } / Double(row.count) - p.middle) < p.high * 0.45 { rows[rows.count - 1].append(p) } else { rows.append([p]) }
        }
        for i in rows.indices { rows[i].sort { $0.box.left < $1.box.left } }
        var out: [Found] = [], from = 0
        while from < rows.count {
            guard rows[from].count > 1 else { from += 1; continue }
            var to = from + 1
            while to < rows.count, near(rows[to - 1], rows[to]), columns(rows[from...to]) != nil { to += 1 }
            // It ends with a row that has columns, or with the rest of a cell.
            while rows[to - 1].count < 2, !goesOn(rows[to - 2], rows[to - 1]) { to -= 1 }
            if let columns = columns(rows[from..<to]), case let found = Found(rows: Array(rows[from..<to]), columns: columns), found.isTable(width) {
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

    /// Where the columns are, if every row has at most one piece in each, with room between them; else nil.
    private static func columns(_ rows: ArraySlice<[Read]>) -> [ClosedRange<Double>]? {
        let all = rows.joined(), gap = all.reduce(0) { $0 + $1.high } / Double(max(1, all.count)) * 0.4
        var out: [ClosedRange<Double>] = []
        for p in all.sorted(by: { $0.box.left < $1.box.left }) {
            if let last = out.last, p.box.left < last.upperBound + gap { out[out.count - 1] = last.lowerBound...max(last.upperBound, p.box.right) } else { out.append(p.box.left...max(p.box.left, p.box.right)) }
        }
        guard out.count > 1, rows.allSatisfy({ r in Set(r.map { column($0, out) }).count == r.count }) else { return nil }
        return out
    }

    /// "•", "3." or "(a)".
    private static func isMark(_ text: String) -> Bool {
        if text.count == 1, let c = text.first, "•▪◦*-–—".contains(c) { return true }
        guard let end = text.last, end == "." || end == ")" else { return false }
        let inside = text.dropLast().drop { $0 == "(" }
        return (1...3).contains(inside.count) && text.count - inside.count <= 2 && inside.allSatisfy { $0.isASCII && ($0.isLetter || $0.isNumber) }
    }
}
