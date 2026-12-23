import SwiftUI

/// The job's steps, the turn-over pause for two-sided by hand, then the result. Cancel print
/// stays at the bottom while the job can still be stopped.
struct JobView: View {
    @EnvironmentObject private var state: AppState
    @ObservedObject private var ipp = IppCenter.shared
    @Environment(\.hidePrintScreen) private var hidePrintScreen
    var onChangePrinter: () -> Void

    private var done: (ok: Bool, message: String)? {
        if case let .done(ok, message)? = state.job { return (ok, message) }
        return nil
    }

    /// Stopped with Cancel print: the side stopped (0: only side 2 dropped), of how many.
    private var cancelled: (side: Int, of: Int, message: String)? {
        if case let .cancelled(side, of, message)? = state.job { return (side, of, message) }
        return nil
    }

    /// Being prepared, sent, or waiting for side 2 (Hide and Cancel print).
    private var inProgress: Bool {
        switch state.job {
        case .preparing?, .sending?, .turnOver?: return true
        default: return false
        }
    }

    private var manual: Bool {
        switch state.job {
        case .turnOver?: return true
        case .sending(_, let of)?: return of == 2
        case .cancelled(_, let of, _)?: return of == 2
        default:
            // Before sending and once done: as the job is planned, so one page ticked on a
            // two-sided job (printed on one side, Imposition.plan) shows no turning over.
            guard let doc = state.document else { return false }
            return doc.plan(options: state.options, selected: state.selectedPages, printerDuplex: state.selected?.duplex == true).isManual
        }
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                ScrollView {
                    VStack(spacing: 16) {
                        icon.padding(.top, 28)
                        Text(title).font(.title2.weight(.semibold)).multilineTextAlignment(.center)
                        Text(subtitle)
                            .font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)

                        if case let .turnOver(sheets)? = state.job {
                            TurnOverGuide(sheets: sheets, options: state.options)
                        }

                        steps.padding(.top, 8)
                    }
                    .padding(24)
                }
                footer
            }
            .background(Color.page)
            .navigationTitle(navTitle)
            .navigationBarTitleDisplayMode(.inline)
            .interactiveDismissDisabled(done == nil)
            // Turn over (warning), side 2 starting, sent (success), failed (error) or cancelled (warning).
            .sensoryFeedback(trigger: state.job) { old, new in JobFeedback.feedback(from: old, to: new) }
            .animation(.snappy, value: state.cancelling)
            .toolbar {
                // While it runs, the job can carry on behind the tabs; the tab bar shows it.
                if let hidePrintScreen, inProgress {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Hide", action: hidePrintScreen)
                            .accessibilityHint("The job carries on. Tap it above the tab bar to come back.")
                    }
                }
            }
        }
    }

    /// The job's steps. Once cancelled, what was stopped: the turn-over and a side 2 never sent
    /// are gone.
    @ViewBuilder private var steps: some View {
        if let cancelled {
            Card {
                if cancelled.of == 2 {
                    Step(title: "Print side 1", state: cancelled.side == 1 ? .stopped : .done,
                         detail: cancelled.side < 2 ? sendDetail(0) : nil)
                    if cancelled.side == 2 {
                        Divider().padding(.leading, 52)
                        Step(title: "Print side 2", state: .stopped, detail: sendDetail(2))
                    }
                } else {
                    Step(title: "Send to \(state.selected?.displayName ?? "printer")", state: .stopped, detail: sendDetail(2))
                }
            }
        } else {
            Card {
                if manual {
                    Step(title: "Print side 1", state: stepState(0), detail: sendDetail(0))
                    Divider().padding(.leading, 52)
                    Step(title: "Turn the stack over", state: stepState(1))
                    Divider().padding(.leading, 52)
                    Step(title: "Print side 2", state: stepState(2), detail: sendDetail(2))
                } else {
                    Step(title: "Prepare pages", state: stepState(0))
                    Divider().padding(.leading, 52)
                    Step(title: "Send to \(state.selected?.displayName ?? "printer")", state: stepState(2), detail: sendDetail(2))
                }
            }
        }
    }

    /// Cancel print sits at the bottom, in thumb reach, while the job can be stopped.
    @ViewBuilder private var footer: some View {
        if case .turnOver? = state.job {
            bar {
                HStack(spacing: 12) {
                    Button { state.cancelBacks() } label: { Text("Skip side 2").frame(maxWidth: .infinity) }
                        .buttonStyle(.bordered)
                    Button { Task { await state.printBacks() } } label: { Text("Print side 2").frame(maxWidth: .infinity) }
                        .buttonStyle(.borderedProminent)
                }
                .disabled(state.cancelling)
                CancelPrintButton()
            }
        } else if inProgress {
            bar { CancelPrintButton() }
        } else if cancelled != nil {
            bar {
                HStack(spacing: 12) {
                    Button { state.job = nil } label: { Text("Print again").frame(maxWidth: .infinity) }
                        .buttonStyle(.bordered)
                    Button { state.closeDocument() } label: { Text("Done").frame(maxWidth: .infinity) }
                        .buttonStyle(.borderedProminent)
                }
            }
        } else if let done {
            bar {
                HStack(spacing: 12) {
                    if done.ok {
                        Button { state.job = nil } label: { Text("Print again").frame(maxWidth: .infinity) }
                            .buttonStyle(.bordered)
                        Button { state.closeDocument() } label: { Text("Done").frame(maxWidth: .infinity) }
                            .buttonStyle(.borderedProminent)
                    } else {
                        Button { onChangePrinter() } label: { Text("Change printer").frame(maxWidth: .infinity) }
                            .buttonStyle(.bordered)
                        Button {
                            // Side 2 failed: send the backs again, not the whole document.
                            if state.pendingBacks != nil { Task { await state.printBacks() } } else { state.job = nil }
                        } label: { Text("Try again").frame(maxWidth: .infinity) }
                            .buttonStyle(.borderedProminent)
                    }
                }
                .disabled(state.cancelling)
                // Sent, but the printer is still printing it: it can still be stopped there.
                if done.ok && (ipp.canCancelAtPrinter || state.cancelling) {
                    CancelPrintButton()
                }
            }
        }
    }

    private func bar<Content: View>(@ViewBuilder _ content: () -> Content) -> some View {
        VStack(spacing: 0) {
            Divider()
            VStack(spacing: 10) { content() }
                .controlSize(.large)
                .padding(16)
        }
        .background(.bar)
    }

    private var navTitle: String {
        switch state.job {
        case .turnOver(let sheets)?: return sheets == 1 ? "Turn the sheet over" : "Turn the stack over"
        case .done(let ok, _)?: return ok ? "Sent to printer" : "Print failed"
        case .cancelled?: return "Cancelled"
        default: return "Printing"
        }
    }

    private var title: String {
        switch state.job {
        case .turnOver?: return "Side 1 is printing"
        case .done(let ok, _)?: return ok ? "Your document is on its way" : "The printer didn't take the job"
        case .cancelled?: return "Print cancelled"
        case .sending(let side, let of)? where of == 2: return "Printing side \(side)"
        default: return "Sending to \(state.selected?.displayName ?? "printer")"
        }
    }

    private var subtitle: String {
        switch state.job {
        case .turnOver(let sheets)?:
            return sheets == 1
                ? "When the sheet is out, turn it over and put it back, then tap Print side 2 here or on the Lock Screen."
                : "When every sheet is out, turn the stack over and put it back, then tap Print side 2 here or on the Lock Screen."
        case .done(_, let message)?: return message
        case .cancelled(_, _, let message)?: return message
        default: return "You can leave PrintJet. The job keeps going, and the Lock Screen shows how it's doing."
        }
    }

    private var iconStyle: (symbol: String, tint: Color) {
        switch state.job {
        case .turnOver?: return ("arrow.triangle.2.circlepath", Color.orange)
        case .done(let ok, _)?: return ok ? ("checkmark", Color.ok) : ("exclamationmark", Color.red)
        case .cancelled?: return ("xmark", Color.secondary)
        default: return ("printer.fill", Color.brand)
        }
    }

    private var icon: some View {
        let (symbol, tint) = iconStyle
        return Image(systemName: symbol)
            .font(.system(size: 34, weight: .semibold))
            .foregroundStyle(tint)
            .frame(width: 84, height: 84)
            .background(tint.opacity(0.14), in: Circle())
    }

    private enum StepState { case waiting, active, done, failed, stopped }

    /// Steps: 0 first send (or prepare), 1 turn over (manual only), 2 last send.
    private func stepState(_ index: Int) -> StepState {
        switch state.job {
        case .preparing?: return index == 0 ? .active : .waiting
        case .sending(let side, let of)?:
            if of == 1 { return index == 0 ? .done : (index == 2 ? .active : .waiting) }
            if side == 1 { return index == 0 ? .active : .waiting }
            return index < 2 ? .done : .active
        case .turnOver?: return index == 0 ? .done : (index == 1 ? .active : .waiting)
        case .done(let ok, _)?: return ok ? .done : (index == 2 ? .failed : .done)
        case .cancelled?: return .stopped
        case nil: return .waiting
        }
    }

    /// Direct IPP or AirPrint, and how far it got, under the step that is sending (or sent last).
    private func sendDetail(_ index: Int) -> String? {
        guard let line = ipp.job?.summary else { return nil }
        switch state.job {
        case .sending(let side, let of)?: return index == (of == 2 && side == 1 ? 0 : 2) ? line : nil
        case .turnOver?: return index == 0 ? line : nil
        case .done?: return index == 2 ? line : nil
        // The side that was being sent when Cancel was tapped.
        case .cancelled?: return line
        default: return nil
        }
    }

    private struct Step: View {
        var title: String
        var state: StepState
        var detail: String? = nil

        var body: some View {
            HStack(spacing: 14) {
                Group {
                    switch state {
                    case .done: Image(systemName: "checkmark.circle.fill").foregroundStyle(Color.ok)
                    case .active: ProgressView()
                    case .failed: Image(systemName: "exclamationmark.circle.fill").foregroundStyle(.red)
                    case .stopped: Image(systemName: "xmark.circle.fill").foregroundStyle(.secondary)
                    case .waiting: Image(systemName: "circle").foregroundStyle(.tertiary)
                    }
                }
                .font(.title3)
                .frame(width: 24)
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).foregroundStyle(state == .waiting ? .secondary : .primary)
                    if let detail {
                        Text(detail).font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                    }
                }
                .padding(.vertical, detail == nil ? 0 : 8)
                Spacer()
            }
            .padding(.horizontal, 14)
            .frame(minHeight: 54)
        }
    }
}

/// How to reload the stack for side 2, and what to change if the backs come out wrong.
private struct TurnOverGuide: View {
    var sheets: Int
    var options: PrintOptions

    var body: some View {
        Card {
            VStack(alignment: .leading, spacing: 12) {
                row(1, sheets == 1 ? "Wait until the sheet has come out."
                       : sheets == 2 ? "Wait until both sheets have come out."
                       : "Wait until all \(sheets) sheets have come out.")
                row(2, sheets == 1 ? "Pick up the sheet." : "Pick up the stack without changing its order.")
                // Always left-to-right: for short-edge binding the backs are already
                // drawn turned 180° (see Imposition.plan), so the stack turns the same way.
                row(3, "Turn it over left-to-right, like a page in a book.")
                row(4, "Put it back in the paper tray the way you load blank paper, then tap Print side 2.")
                Divider()
                Label {
                    Text("Backs in the wrong order or upside down? Change “Print backs in reverse order” or “Turn backs upside down” in Two-sided settings. Test with a 2-page document first.")
                        .font(.footnote).foregroundStyle(.secondary)
                } icon: {
                    Image(systemName: "lightbulb").foregroundStyle(.orange)
                }
            }
            .padding(16)
        }
    }

    private func row(_ n: Int, _ text: String) -> some View {
        HStack(alignment: .top, spacing: 12) {
            Text("\(n)")
                .font(.subheadline.weight(.bold))
                .foregroundStyle(Color.brand)
                .frame(width: 26, height: 26)
                .background(Color.brand.opacity(0.12), in: Circle())
            Text(text).font(.subheadline)
            Spacer(minLength: 0)
        }
    }
}
