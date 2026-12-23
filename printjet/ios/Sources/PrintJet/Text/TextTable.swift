import Foundation

/// A cell of a table; merged ones reach over several rows or columns. [at] is where its text stood, while the table is as it was read.
struct TextCell: Hashable, Codable {
    var row: Int
    var column: Int
    var text: String
    var down = 1
    var across = 1
    var at: TextBox?

    func isIn(_ rows: ClosedRange<Int>, _ columns: ClosedRange<Int>) -> Bool {
        row <= rows.upperBound && row + down > rows.lowerBound && column <= columns.upperBound && column + across > columns.lowerBound
    }
}

/**
 A table on a page. [columns] and [rows] are where its columns and rows begin, and then where the last
 one ends. Every place belongs to exactly one cell. Changes keep the table's own place on the page:
 new rows and columns take their room from the others.
 */
struct TextTable: Hashable, Codable, Identifiable {
    var id: Int
    var box: TextBox
    var columns: [Double]
    var rows: [Double]
    var cells: [TextCell]

    var rowCount: Int { rows.count - 1 }
    var columnCount: Int { columns.count - 1 }

    var plain: String {
        (0..<rowCount).map { r -> String in
            var line: [String] = (0..<columnCount).map { c -> String in
                let cell: TextCell? = cells.first { $0.row == r && $0.column == c }
                return cell?.text.textLines.joined(separator: " ") ?? ""
            }
            while line.last == "" { line.removeLast() }
            return line.joined(separator: "\t")
        }.joined(separator: "\n")
    }

    private func index(_ row: Int, _ column: Int) -> Int? { cells.firstIndex { $0.isIn(row...row, column...column) } }

    func cell(_ row: Int, _ column: Int) -> TextCell? { index(row, column).map { cells[$0] } }

    func box(of c: TextCell) -> TextBox { TextBox(columns[c.column], rows[c.row], columns[c.column + c.across], rows[c.row + c.down]) }

    func writing(_ text: String, _ row: Int, _ column: Int) -> TextTable {
        var out = self
        if let i = index(row, column) { out.cells[i].text = text }
        return out
    }

    /// Without the text of every cell the marked part touches.
    func cleared(_ rows: ClosedRange<Int>, _ columns: ClosedRange<Int>) -> TextTable {
        var out = self
        for i in cells.indices where cells[i].isIn(rows, columns) { out.cells[i].text = "" }
        return out
    }

    /// With an empty row before row [at]; at the end if that is how many there are.
    func insertingRow(_ at: Int) -> TextTable {
        var out = self
        for i in cells.indices {
            out.cells[i].at = nil
            if cells[i].row >= at { out.cells[i].row += 1 } else if cells[i].row + cells[i].down > at { out.cells[i].down += 1 }
        }
        out.cells += (0..<columnCount).filter { c in !out.cells.contains { $0.isIn(at...at, c...c) } }.map { TextCell(row: at, column: $0, text: "") }
        out.sort()
        let like = min(at, rowCount - 1), high = rows[like + 1] - rows[like]
        var edges: [Double] = Array(rows[...at])
        for edge in rows[at...] { edges.append(edge + high) }
        out.rows = Self.fitted(edges, box.top, box.bottom)
        return out
    }

    func insertingColumn(_ at: Int) -> TextTable { turned.insertingRow(at).turned }

    /// Without these rows; nil if none is left.
    func deletingRows(_ gone: ClosedRange<Int>) -> TextTable? {
        guard gone.count < rowCount else { return nil }
        var out = self
        out.cells = cells.compactMap { c in
            let cut = max(0, min(c.row + c.down, gone.upperBound + 1) - max(c.row, gone.lowerBound))
            guard cut < c.down else { return nil }
            var c = c
            c.row = c.row > gone.upperBound ? c.row - gone.count : min(c.row, gone.lowerBound)
            c.down -= cut
            c.at = nil
            return c
        }
        let high = rows[gone.upperBound + 1] - rows[gone.lowerBound]
        var edges: [Double] = Array(rows[...gone.lowerBound])
        for edge in rows[(gone.upperBound + 2)...] { edges.append(edge - high) }
        out.rows = Self.fitted(edges, box.top, box.bottom)
        return out
    }

    func deletingColumns(_ gone: ClosedRange<Int>) -> TextTable? { turned.deletingRows(gone)?.turned }

    /// The marked part made larger until it cuts through no merged cell.
    func whole(_ rows: ClosedRange<Int>, _ columns: ClosedRange<Int>) -> (rows: ClosedRange<Int>, columns: ClosedRange<Int>) {
        let touched = cells.filter { $0.isIn(rows, columns) }
        let r = touched.reduce(rows) { min($0.lowerBound, $1.row)...max($0.upperBound, $1.row + $1.down - 1) }
        let c = touched.reduce(columns) { min($0.lowerBound, $1.column)...max($0.upperBound, $1.column + $1.across - 1) }
        return r == rows && c == columns ? (r, c) : whole(r, c)
    }

    /// One cell of all that are marked, with their text one after the other.
    func merged(_ rows: ClosedRange<Int>, _ columns: ClosedRange<Int>) -> TextTable {
        let (r, c) = whole(rows, columns)
        var out = self
        out.cells.removeAll { $0.isIn(r, c) }
        let text = cells.filter { $0.isIn(r, c) && !$0.text.isBlank }.map(\.text).joined(separator: " ")
        out.cells.append(TextCell(row: r.lowerBound, column: c.lowerBound, text: text, down: r.count, across: c.count))
        out.sort()
        return out
    }

    /// A merged cell as single ones again; its text stays in the first.
    func split(_ row: Int, _ column: Int) -> TextTable {
        guard let i = index(row, column) else { return self }
        let old = cells[i]
        var out = self
        out.cells.remove(at: i)
        for r in old.row..<(old.row + old.down) {
            for c in old.column..<(old.column + old.across) { out.cells.append(TextCell(row: r, column: c, text: r == old.row && c == old.column ? old.text : "")) }
        }
        out.sort()
        return out
    }

    /// Rows as columns: what is done to rows is done to columns between two turns.
    private var turned: TextTable {
        var out = TextTable(id: id, box: box.turned, columns: rows, rows: columns, cells: cells.map {
            TextCell(row: $0.column, column: $0.row, text: $0.text, down: $0.across, across: $0.down, at: $0.at?.turned)
        })
        out.sort()
        return out
    }

    private mutating func sort() { cells.sort { ($0.row, $0.column) < ($1.row, $1.column) } }

    private static func fitted(_ edges: [Double], _ from: Double, _ to: Double) -> [Double] {
        guard let first = edges.first, let last = edges.last else { return [] }
        let scale: Double = last == first ? 0 : (to - from) / (last - first)
        var out: [Double] = edges.map { from + ($0 - first) * scale }
        // Exactly there, whatever the numbers were rounded to.
        out[out.count - 1] = to
        return out
    }

    /// A table of [rows] of text that fills [box] evenly; short rows get empty cells. Nil without any.
    static func of(_ id: Int, _ box: TextBox, _ rows: [[String]]) -> TextTable? {
        let across = rows.map(\.count).max() ?? 0
        guard across > 0 else { return nil }
        var cells: [TextCell] = []
        for (r, row) in rows.enumerated() {
            for c in 0..<across { cells.append(TextCell(row: r, column: c, text: c < row.count ? row[c] : "")) }
        }
        func even(_ count: Int) -> [Double] { (0...count).map { Double($0) } }
        return TextTable(id: id, box: box, columns: fitted(even(across), box.left, box.right), rows: fitted(even(rows.count), box.top, box.bottom), cells: cells)
    }
}
