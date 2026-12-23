import SwiftUI

/**
 "Cancel print", for the job screen and Home's side 2 card: asks first ("Cancel this print?",
 Keep printing / Cancel print), then stops the job (AppState.cancelJob). Shows "Cancelling…"
 while the printer is asked.
 */
struct CancelPrintButton: View {
    @EnvironmentObject private var state: AppState
    @ObservedObject private var ipp = IppCenter.shared
    @State private var asking = false

    var body: some View {
        Button(role: .destructive) {
            asking = true
        } label: {
            HStack(spacing: 8) {
                // VoiceOver reads the words only ("Cancel print", not "Close, Cancel print").
                if state.cancelling {
                    ProgressView().accessibilityHidden(true)
                    Text("Cancelling…")
                } else {
                    Image(systemName: "xmark").accessibilityHidden(true)
                    Text("Cancel print")
                }
            }
            .frame(maxWidth: .infinity)
        }
        .buttonStyle(.bordered)
        .tint(.red)
        .disabled(state.cancelling)
        .sensoryFeedback(.selection, trigger: asking) { _, now in now }
        // An alert, not a confirmation dialog: iOS 26 shows those as a popover without the
        // Keep printing button.
        .alert("Cancel this print?", isPresented: $asking) {
            Button("Keep printing", role: .cancel) {}
            Button("Cancel print", role: .destructive) {
                Task { await state.cancelJob() }
            }
        } message: {
            Text(note)
        }
        .task {
            // Screenshot mode: the question, as it shows after a tap.
            guard DemoMode.screen == "job-cancel-confirm" else { return }
            try? await Task.sleep(for: .seconds(1.5))
            asking = true
        }
    }

    /// What Cancel will do, in a line.
    private var note: String {
        switch state.job {
        case .preparing?:
            return "Nothing has gone to the printer yet."
        case .sending?:
            if ipp.job?.path == .airPrint {
                return "If AirPrint already has the job, iOS won't let PrintJet stop it."
            }
            return "PrintJet stops sending and asks the printer to cancel. Pages already sent may still come out."
        case .turnOver?:
            return "Side 2 won't print, and the printer is asked to stop side 1 if it's still printing."
        default:
            return "The printer is asked to cancel the job. A page already printing may still come out."
        }
    }
}
