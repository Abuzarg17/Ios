import SwiftUI

/**
 A table to correct: tap a cell to write in it, or the numbers and letters at its edges to mark whole
 rows and columns; what can be done with them stands under it. [onChange] gets the new table, nil if
 it was deleted, and what was written in if that was a cell's text.
 */
struct TextTableEditor: View {
    var table: TextTable
    /// The room there is for it; a wider table moves sideways.
    var width: CGFloat
    var focus: FocusState<TextFocus?>.Binding
    var onMark: () -> Void
    var onChange: (TextTable?, String?) -> Void

    private struct Marked: Equatable {
        var rows: ClosedRange<Int>
        var columns: ClosedRange<Int>

        func to(_ other: Marked) -> Marked {
            func both(_ a: ClosedRange<Int>, _ b: ClosedRange<Int>) -> ClosedRange<Int> { min(a.lowerBound, b.lowerBound)...max(a.upperBound, b.upperBound) }
            return Marked(rows: both(rows, other.rows), columns: both(columns, other.columns))
        }
    }

    @State private var marked: Marked?
    @State private var several = false
    @ScaledMetric(relativeTo: .subheadline) private var narrowest: CGFloat = 76

    private var allRows: ClosedRange<Int> { 0...max(0, table.rowCount - 1) }
    private var allColumns: ClosedRange<Int> { 0...max(0, table.columnCount - 1) }
    /// Undo can make the table smaller than what was marked.
    private var now: Marked? { marked.flatMap { allRows.contains($0.rows.upperBound) && allColumns.contains($0.columns.upperBound) ? $0 : nil } }

    var body: some View {
        // Whether every row is marked, and every column.
        let rows = now?.rows == allRows, columns = now?.columns == allColumns
        VStack(alignment: .leading, spacing: 10) {
            ScrollView(.horizontal) {
                TextGrid(table: table, width: width, narrowest: narrowest) {
                    head("", "Whole table", Marked(rows: allRows, columns: allColumns), on: rows && columns).layoutValue(key: TextGrid.Place.self, value: .corner)
                    ForEach(0..<table.columnCount, id: \.self) { c in
                        head(Self.letter(c), "Column \(Self.letter(c))", Marked(rows: allRows, columns: c...c), on: rows && now?.columns.contains(c) == true).layoutValue(key: TextGrid.Place.self, value: .column(c))
                    }
                    ForEach(0..<table.rowCount, id: \.self) { r in
                        head("\(r + 1)", "Row \(r + 1)", Marked(rows: r...r, columns: allColumns), on: columns && now?.rows.contains(r) == true).layoutValue(key: TextGrid.Place.self, value: .row(r))
                    }
                    ForEach(table.cells, id: \.place) { c in cell(c).layoutValue(key: TextGrid.Place.self, value: .cell(c)) }
                }
            }
            .scrollBounceBehavior(.basedOnSize, axes: .horizontal)
            actions
        }
        .onChange(of: focus.wrappedValue) { _, new in
            if case .cell(table.id, let r, let c)? = new, let cell = table.cell(r, c) { mark(Self.place(of: cell), alone: true) }
        }
    }

    // MARK: - Its parts

    private func head(_ text: String, _ label: String, _ part: Marked, on: Bool) -> some View {
        Button { mark(part) } label: {
            Text(text).font(.footnote.weight(.semibold)).monospacedDigit()
                .foregroundStyle(on ? Color.white : .secondary)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(on ? Color.brand : Color(uiColor: .secondarySystemFill))
                .overlay { Rectangle().strokeBorder(Color(uiColor: .separator), lineWidth: 0.5) }
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
        .accessibilityAddTraits(on ? .isSelected : [])
    }

    /// A place to write in, or only to mark while several are marked.
    private func cell(_ c: TextCell) -> some View {
        let on = now.map { c.isIn($0.rows, $0.columns) } ?? false, name = "\(Self.letter(c.column))\(c.row + 1)"
        return Group {
            if several {
                Button { mark(Self.place(of: c)) } label: { Text(c.text).frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading).padding(8).contentShape(Rectangle()) }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Cell \(name)")
                    .accessibilityValue(c.text)
                    .accessibilityAddTraits(on ? .isSelected : [])
            } else {
                TextField("", text: Binding(get: { c.text }, set: { onChange(table.writing($0, c.row, c.column), "cell \(table.id) \(c.row) \(c.column)") }), axis: .vertical)
                    .focused(focus, equals: .cell(table: table.id, row: c.row, column: c.column))
                    .autocorrectionDisabled()
                    .textInputAutocapitalization(.never)
                    .padding(8)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
                    .contentShape(Rectangle())
                    .onTapGesture { focus.wrappedValue = .cell(table: table.id, row: c.row, column: c.column) }
                    .accessibilityLabel("Cell \(name)")
            }
        }
        .font(.subheadline)
        .background(on ? Color.brand.opacity(0.14) : Color.card)
        .overlay { Rectangle().strokeBorder(on ? Color.brand : Color(uiColor: .separator), lineWidth: on ? 1.5 : 0.5) }
    }

    private var actions: some View {
        Flow(spacing: 8) {
            Toggle("Mark several", isOn: $several).toggleStyle(.button).buttonStyle(.bordered)
                .onChange(of: several) { focus.wrappedValue = nil }
            if let m = now {
                let rows = m.columns == allColumns, columns = m.rows == allRows
                if rows, columns {
                    act("Delete table", role: .destructive) { change(nil) }
                    act("Insert row") { change(table.insertingRow(table.rowCount)) }
                    act("Insert column") { change(table.insertingColumn(table.columnCount)) }
                } else if rows {
                    act(m.rows.count == 1 ? "Delete row" : "Delete \(m.rows.count) rows", role: .destructive) { change(table.deletingRows(m.rows)) }
                    act("Insert row") { change(table.insertingRow(m.rows.upperBound + 1)) }
                } else if columns {
                    act(m.columns.count == 1 ? "Delete column" : "Delete \(m.columns.count) columns", role: .destructive) { change(table.deletingColumns(m.columns)) }
                    act("Insert column") { change(table.insertingColumn(m.columns.upperBound + 1)) }
                }
                let inside = table.cells.filter { $0.isIn(m.rows, m.columns) }, merged = inside.filter { $0.down > 1 || $0.across > 1 }
                act("Cut") { cut(m, inside) }
                if inside.count > 1 { act("Merge cells") { change(table.merged(m.rows, m.columns)) } }
                if !merged.isEmpty { act(merged.count == 1 ? "Split cell" : "Split cells") { change(merged.reduce(table) { $0.split($1.row, $1.column) }) } }
            }
        }
        .controlSize(.regular)
    }

    private func act(_ title: String, role: ButtonRole? = nil, _ run: @escaping () -> Void) -> some View {
        Button(role: role, action: run) { Text(title).font(.subheadline).frame(minHeight: 30) }.buttonStyle(.bordered)
    }

    // MARK: - What is done

    private static func place(of c: TextCell) -> Marked { Marked(rows: c.row...(c.row + c.down - 1), columns: c.column...(c.column + c.across - 1)) }

    /// [alone]: it takes the place of what was marked.
    private func mark(_ part: Marked, alone: Bool = false) {
        let new = several && !alone ? now?.to(part) ?? part : part, (rows, columns) = table.whole(new.rows, new.columns)
        marked = Marked(rows: rows, columns: columns)
        onMark()
    }

    private func change(_ new: TextTable?) {
        marked = nil
        focus.wrappedValue = nil
        onChange(new, nil)
    }

    private func cut(_ m: Marked, _ cells: [TextCell]) {
        var lines: [String] = []
        for r in m.rows {
            let row: [TextCell] = cells.filter { $0.row == r }.sorted { $0.column < $1.column }
            lines.append(row.map(\.text).joined(separator: "\t"))
        }
        let text = lines.joined(separator: "\n")
        if !text.isBlank { UIPasteboard.general.string = text }
        onChange(table.cleared(m.rows, m.columns), nil)
    }

    /// "A" to "Z", then "AA".
    private static func letter(_ column: Int) -> String {
        let last = String(UnicodeScalar(UInt8(65 + column % 26)))
        return column < 26 ? last : letter(column / 26 - 1) + last
    }
}

private extension TextCell {
    /// Its own among the cells of a table.
    var place: [Int] { [row, column] }
}

/// Lays a table out: columns as wide as on the page, but with room for a short word; rows as high as their text needs.
private struct TextGrid: SwiftUI.Layout {
    enum Part: Equatable { case corner, column(Int), row(Int), cell(TextCell) }

    struct Place: LayoutValueKey { static let defaultValue = Part.corner }

    var table: TextTable
    var width: CGFloat
    var narrowest: CGFloat

    /// The room for the numbers and letters at its edges, which are to be tapped.
    private static let head: CGFloat = 44

    /// Where columns and rows begin, and then where the last one ends.
    private func edges(_ views: Subviews) -> (x: [CGFloat], y: [CGFloat]) {
        var x: [CGFloat] = [Self.head], high: [CGFloat] = Array(repeating: Self.head, count: table.rowCount)
        for c in 0..<table.columnCount {
            let part: Double = (table.columns[c + 1] - table.columns[c]) / max(table.box.width, 0.001)
            x.append(x[c] + max(narrowest, (width - Self.head) * CGFloat(part)))
        }
        var cells: [(cell: TextCell, view: LayoutSubview)] = []
        for view in views { if case .cell(let c) = view[Place.self] { cells.append((c, view)) } }
        // Cells of one row first: merged ones then only take what is still missing, from their last row.
        cells.sort { $0.cell.down < $1.cell.down }
        for (c, view) in cells where c.row + c.down <= high.count && c.column + c.across < x.count {
            let needs: CGFloat = view.sizeThatFits(ProposedViewSize(width: x[c.column + c.across] - x[c.column], height: nil)).height
            let has: CGFloat = high[c.row..<(c.row + c.down)].reduce(0, +)
            if needs > has { high[c.row + c.down - 1] += needs - has }
        }
        var y: [CGFloat] = [Self.head]
        for row in high { y.append(y[y.count - 1] + row) }
        return (x, y)
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let (x, y) = edges(subviews)
        return CGSize(width: x[x.count - 1], height: y[y.count - 1])
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let (x, y) = edges(subviews)
        for view in subviews {
            let r: CGRect = switch view[Place.self] {
            case .corner: CGRect(x: 0, y: 0, width: x[0], height: y[0])
            case .column(let c): CGRect(x: x[c], y: 0, width: x[c + 1] - x[c], height: y[0])
            case .row(let r): CGRect(x: 0, y: y[r], width: x[0], height: y[r + 1] - y[r])
            case .cell(let c): CGRect(x: x[c.column], y: y[c.row], width: x[c.column + c.across] - x[c.column], height: y[c.row + c.down] - y[c.row])
            }
            view.place(at: CGPoint(x: bounds.minX + r.minX, y: bounds.minY + r.minY), proposal: ProposedViewSize(r.size))
        }
    }
}
