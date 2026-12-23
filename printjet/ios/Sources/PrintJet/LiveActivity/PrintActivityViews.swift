import SwiftUI
import AppIntents

/*
 How the print job's Live Activity looks, on the Lock Screen and in the Dynamic Island. Shared by
 the widget extension (Widgets/PrintJetLiveActivity.swift puts them in an ActivityConfiguration)
 and the app's screenshot mode (DemoMode.swift, -PJScreen live-activity). The views take the
 attributes and state rather than the widget's context, so the app can draw them too. Plain
 SwiftUI only: nothing from the app's other files, which the extension doesn't have.
 */

typealias PrintActivityState = PrintActivityAttributes.ContentState

enum PrintActivityLook {
    /// The app's accent colour, from the environment: Widgets/PrintJetLiveActivity.swift sets
    /// the job's (its attributes' accent), the app's screenshot mode the app's.
    static let brand = Color.accentColor
    /// On the Dynamic Island's black, where the extension sets the accent's dark shade.
    static let brandOnBlack = Color.accentColor
    /// The app's Color.ok green.
    static let ok = Color(red: 0.11, green: 0.5, blue: 0.23)

    static func tint(_ stage: PrintActivityState.Stage, onBlack: Bool) -> Color {
        switch stage {
        case .preparing, .sending: return onBlack ? brandOnBlack : brand
        case .turnOver: return .orange
        case .done: return onBlack ? .green : ok
        case .failed: return .red
        case .cancelled: return onBlack ? Color(white: 0.7) : .secondary
        }
    }

    /// Cancel's red, lighter on the Dynamic Island's black.
    static func cancelRed(onBlack: Bool) -> Color {
        onBlack ? Color(red: 1, green: 0.45, blue: 0.42) : .red
    }
}

/// The stage's symbol in a tinted circle.
struct PrintActivityIcon: View {
    var state: PrintActivityState
    var size: CGFloat = 40
    var onBlack = false

    var body: some View {
        let tint = PrintActivityLook.tint(state.stage, onBlack: onBlack)
        Image(systemName: state.symbol)
            .font(.system(size: size * 0.44, weight: .semibold))
            .foregroundStyle(tint)
            .frame(width: size, height: size)
            .background(tint.opacity(onBlack ? 0.22 : 0.14), in: Circle())
    }
}

/// The job's steps as a segmented bar: prepare and send, or side 1, turn over and side 2.
struct PrintActivitySteps: View {
    var state: PrintActivityState
    var onBlack = false

    private enum Step { case done, active, waiting, failed, stopped }

    private var steps: [Step] {
        let count = state.sides > 1 ? 3 : 2
        // How many steps are finished, and which one is under way or failed.
        let finished: Int
        switch (state.stage, state.sides > 1) {
        case (.preparing, _): finished = 0
        case (.sending, false): finished = 1
        case (.sending, true): finished = state.side == 2 ? 2 : 0
        case (.turnOver, _): finished = 1
        case (.done, false): finished = 2
        case (.done, true): finished = state.side == 2 ? 3 : 1
        case (.failed, false), (.cancelled, false): finished = 1
        case (.failed, true), (.cancelled, true): finished = state.side == 2 ? 2 : 0
        }
        return (0..<count).map { i in
            if i < finished { return .done }
            if i == finished {
                switch state.stage {
                case .failed: return .failed
                case .cancelled: return .stopped
                case .done: return .waiting
                default: return .active
                }
            }
            return .waiting
        }
    }

    var body: some View {
        let tint = PrintActivityLook.tint(state.stage == .failed || state.stage == .cancelled ? .sending : state.stage, onBlack: onBlack)
        HStack(spacing: 4) {
            ForEach(Array(steps.enumerated()), id: \.offset) { _, step in
                Capsule()
                    .fill(color(step, tint: tint))
                    .frame(height: 4)
            }
        }
        .accessibilityHidden(true)
    }

    private func color(_ step: Step, tint: Color) -> Color {
        switch step {
        case .done: return tint
        case .active: return tint.opacity(0.4)
        case .waiting: return (onBlack ? Color.white : Color.primary).opacity(0.15)
        case .failed: return .red
        case .stopped: return (onBlack ? Color.white : Color.primary).opacity(0.45)
        }
    }
}

/// Skip and Print side 2. They run their intents in the app's process (PrintActivity.swift); only
/// a side 2 that needs a PIN opens PrintJet.
struct PrintActivityButtons: View {
    var asksPin = false
    var onBlack = false

    var body: some View {
        HStack(spacing: 8) {
            Button(intent: SkipSideTwoIntent()) {
                // A minimum width: Print side 2 has layout priority, and a one-line Text with only a
                // maximum width would give it every point, so Skip disappeared (0.6.0 screenshots).
                Text("Skip")
                    .frame(minWidth: 76, maxWidth: .infinity, minHeight: 34)
                    .foregroundStyle(onBlack ? Color.white : Color.primary)
                    .background((onBlack ? Color.white : Color.primary).opacity(onBlack ? 0.18 : 0.1), in: Capsule())
            }
            Group {
                if asksPin {
                    Link(destination: PrintActivityAttributes.sideTwo) { sideTwo("lock.fill") }.accessibilityHint("Opens PrintJet, which asks for the PIN.")
                } else {
                    Button(intent: PrintSideTwoIntent()) { sideTwo("printer.fill") }
                }
            }
            .layoutPriority(1)
        }
        .buttonStyle(.plain)
        .font(.subheadline.weight(.semibold))
        .lineLimit(1)
    }

    private func sideTwo(_ symbol: String) -> some View {
        Label("Print side 2", systemImage: symbol)
            .frame(maxWidth: .infinity, minHeight: 34)
            .foregroundStyle(.white)
            .background(onBlack ? PrintActivityLook.brandOnBlack : PrintActivityLook.brand, in: Capsule())
    }
}

/// Cancel on the Lock Screen and the Dynamic Island while the job is prepared or sent. Runs
/// CancelPrintIntent in the app's process (PrintActivity.swift).
struct PrintActivityCancelButton: View {
    var onBlack = false

    var body: some View {
        let red = PrintActivityLook.cancelRed(onBlack: onBlack)
        Button(intent: CancelPrintIntent()) {
            Label("Cancel", systemImage: "xmark")
                .font(.subheadline.weight(.semibold))
                .lineLimit(1)
                .padding(.horizontal, 14)
                .frame(minHeight: 34)
                .foregroundStyle(red)
                .background(red.opacity(onBlack ? 0.24 : 0.14), in: Capsule())
        }
        .buttonStyle(.plain)
        .fixedSize()
        .accessibilityLabel("Cancel print")
    }
}

/// The Lock Screen, and the banner on iPhones without a Dynamic Island. iOS allows 160 points
/// of height: the turn-over state, the tallest, uses about 150.
struct PrintActivityLockScreen: View {
    var attributes: PrintActivityAttributes
    var state: PrintActivityState
    var stale = false

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 12) {
                PrintActivityIcon(state: state, size: 40)
                VStack(alignment: .leading, spacing: 1) {
                    Text(state.headline)
                        .font(.headline)
                        .lineLimit(1)
                    Text("\(attributes.title) · \(attributes.printer)")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
                Spacer(minLength: 0)
            }
            // Cancel sits beside the detail, so the headline and the job's name keep the width.
            HStack(spacing: 12) {
                Text(state.detail(stale: stale))
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .lineLimit(state.stage == .cancelled ? 3 : 2)
                    .fixedSize(horizontal: false, vertical: true)
                    .frame(maxWidth: .infinity, alignment: .leading)
                if state.canCancel {
                    PrintActivityCancelButton()
                }
            }
            if state.stage == .turnOver {
                PrintActivityButtons(asksPin: state.asksPin == true)
            } else {
                PrintActivitySteps(state: state)
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 14)
    }
}

/// The Dynamic Island's regions. The island is always black, so they use the lighter colours.
enum PrintActivityIsland {

    struct ExpandedLeading: View {
        var state: PrintActivityState
        var body: some View {
            PrintActivityIcon(state: state, size: 44, onBlack: true)
        }
    }

    struct ExpandedTrailing: View {
        var state: PrintActivityState
        var body: some View {
            Text(state.shortStatus)
                .font(.caption.weight(.semibold))
                .foregroundStyle(PrintActivityLook.tint(state.stage, onBlack: true))
                .lineLimit(1)
                .frame(minHeight: 44)
        }
    }

    struct ExpandedCenter: View {
        var attributes: PrintActivityAttributes
        var body: some View {
            VStack(spacing: 1) {
                Text(attributes.title)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(.white)
                Text(attributes.printer)
                    .font(.caption)
                    .foregroundStyle(.white.opacity(0.6))
            }
            .lineLimit(1)
        }
    }

    struct ExpandedBottom: View {
        var state: PrintActivityState
        var stale = false
        var body: some View {
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 10) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(state.headline)
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(.white)
                        Text(state.detail(stale: stale))
                            .font(.caption)
                            .foregroundStyle(.white.opacity(0.7))
                            .lineLimit(state.stage == .cancelled ? 3 : 2)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    if state.canCancel {
                        PrintActivityCancelButton(onBlack: true)
                    }
                }
                if state.stage == .turnOver {
                    PrintActivityButtons(asksPin: state.asksPin == true, onBlack: true)
                } else {
                    PrintActivitySteps(state: state, onBlack: true)
                }
            }
            .padding(.top, 4)
        }
    }

    struct CompactLeading: View {
        var state: PrintActivityState
        var body: some View {
            Image(systemName: state.symbol)
                .font(.system(size: 15, weight: .semibold))
                .foregroundStyle(PrintActivityLook.tint(state.stage, onBlack: true))
        }
    }

    struct CompactTrailing: View {
        var state: PrintActivityState
        var body: some View {
            Text(state.shortStatus)
                .font(.caption2.weight(.semibold))
                .foregroundStyle(PrintActivityLook.tint(state.stage, onBlack: true))
                .lineLimit(1)
                .minimumScaleFactor(0.8)
                .frame(maxWidth: 64)
        }
    }

    struct Minimal: View {
        var state: PrintActivityState
        var body: some View {
            Image(systemName: state.symbol)
                .font(.system(size: 13, weight: .semibold))
                .foregroundStyle(PrintActivityLook.tint(state.stage, onBlack: true))
        }
    }
}
