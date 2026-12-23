import SwiftUI

/// The running job in the tab bar's accessory while the print screen is hidden (iOS 26.1 and
/// later): what stage it is at, tap to bring the print screen back. Inline beside the shrunk tab
/// bar it shows only the stage.
struct JobAccessory: View {
    var job: JobStage?
    var title: String
    var printer: String?
    /// The accessory is on screen (it may be kept while hidden; haptics only play while it shows).
    var isShowing: Bool
    var onOpen: () -> Void
    var onClose: () -> Void

    var body: some View {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *) {
            AccessoryPlacementReader { inline in row(inline: inline) }
        } else {
            row(inline: false)
        }
        #else
        row(inline: false)
        #endif
    }

    private func row(inline: Bool) -> some View {
        HStack(spacing: 8) {
            Button(action: onOpen) {
                HStack(spacing: 10) {
                    Image(systemName: symbol)
                        .font(.body.weight(.semibold))
                        .foregroundStyle(tint)
                        .contentTransition(.symbolEffect(.replace))
                        .symbolEffect(.pulse, isActive: inFlight)
                        .frame(width: 24)
                    VStack(alignment: .leading, spacing: 1) {
                        Text(heading).font(.subheadline.weight(.semibold)).lineLimit(1)
                        if !inline {
                            Text(detail).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                        }
                    }
                    Spacer(minLength: 0)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityHint("Opens the print screen")

            if !inline, isDone {
                Button(action: onClose) {
                    Image(systemName: "xmark")
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(.secondary)
                        .frame(width: 36, height: 36)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Close the job")
            }
        }
        .padding(.leading, 14)
        .padding(.trailing, isDone && !inline ? 4 : 14)
        .animation(.snappy, value: job)
        .sensoryFeedback(trigger: job) { old, new in
            isShowing ? JobFeedback.feedback(from: old, to: new) : nil
        }
    }

    private var isDone: Bool {
        switch job {
        case .done?, .cancelled?: return true
        default: return false
        }
    }

    private var inFlight: Bool {
        switch job {
        case .preparing?, .sending?: return true
        default: return false
        }
    }

    private var symbol: String {
        switch job {
        case .turnOver?: return "arrow.triangle.2.circlepath"
        case .done(let ok, _)?: return ok ? "checkmark.circle.fill" : "exclamationmark.circle.fill"
        case .cancelled?: return "xmark.circle.fill"
        default: return "printer.fill"
        }
    }

    private var tint: Color {
        switch job {
        case .turnOver?: return .orange
        case .done(let ok, _)?: return ok ? .ok : .red
        case .cancelled?: return .secondary
        default: return .brand
        }
    }

    private var heading: String {
        switch job {
        case .preparing?: return "Preparing pages"
        case .sending(let side, let of)? where of == 2: return "Printing side \(side) of 2"
        case .sending?: return "Sending to printer"
        case .turnOver?: return "Turn the stack over"
        case .done(let ok, _)?: return ok ? "Sent to printer" : "Print failed"
        case .cancelled?: return "Print cancelled"
        case nil: return title
        }
    }

    private var detail: String {
        switch job {
        case .turnOver?: return "Then tap here to print side 2"
        case .done(false, _)?: return "Tap to see what went wrong"
        default: return [title, printer].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: " · ")
        }
    }
}

#if compiler(>=6.2)
/// Tells [content] whether the accessory sits inline beside the shrunk tab bar.
@available(iOS 26.0, *)
private struct AccessoryPlacementReader<Content: View>: View {
    @Environment(\.tabViewBottomAccessoryPlacement) private var placement
    @ViewBuilder var content: (_ inline: Bool) -> Content

    var body: some View { content(placement == .inline) }
}
#endif

/// The haptic for each step of a job, wherever the job is on screen (the job screen, or the
/// tab bar accessory while the print screen is hidden).
enum JobFeedback {
    static func feedback(from old: JobStage?, to new: JobStage?) -> SensoryFeedback? {
        switch new {
        case .preparing?:
            return .impact(weight: .medium)
        case .sending?:
            // Side 2 going out after the stack was turned over.
            if case .turnOver? = old { return .impact(weight: .medium) }
            return nil
        case .turnOver?:
            return .warning
        case .done(let ok, _)?:
            return ok ? .success : .error
        case .cancelled?:
            return .warning
        case nil:
            return nil
        }
    }
}

/// Hides the print screen while its job runs on; the tab bar accessory brings it back. Nil where
/// there is no accessory to come back from (before iOS 26.1).
private struct HidePrintScreenKey: EnvironmentKey {
    static let defaultValue: (() -> Void)? = nil
}

extension EnvironmentValues {
    var hidePrintScreen: (() -> Void)? {
        get { self[HidePrintScreenKey.self] }
        set { self[HidePrintScreenKey.self] = newValue }
    }
}
