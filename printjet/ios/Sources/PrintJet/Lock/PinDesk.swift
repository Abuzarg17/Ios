import SwiftUI

/// One screen with the PIN pad: what it asks for, and how a PIN is checked.
struct PinScreen: Identifiable {
    enum Forgot { case all, app }

    let id = UUID()
    var title: String
    var text = ""
    /// Wrong PINs for the same thing are counted together; nil where there is nothing to guess.
    var key: String?
    /// Face ID may answer it.
    var face = false
    var cancels = true
    /// The lock of PrintJet itself, over all others.
    var isAppLock = false
    var forgot: Forgot?
    /// The second time of a new PIN: back to the first.
    var again = false
    /// The switch for Face ID of a new PIN.
    var offersFace = false
    /// It follows a PIN that was given, and closes when PrintJet is left: somebody else may hold the iPhone then.
    var ends = false
    /// What is wrong with the PIN; nil if it is right.
    var check: @MainActor (String) async -> String?
}

enum PinAnswer: Equatable { case pin(String), face, forgot, again }

/// Asks for PINs over whatever is open, one question at a time, and says what has to be said about them.
@MainActor
final class PinDesk: ObservableObject {
    static let shared = PinDesk()

    struct Note {
        var title: String
        var text: String
        var go: String
        var stop: String?
        var isDangerous = false
        /// The answer if PrintJet is left; nil if it waits.
        var whenLeft: Bool?
    }

    @Published private(set) var screen: PinScreen?
    @Published private(set) var note: Note?
    /// The switch of a new PIN.
    @Published var wantsFace = false
    private var answer: CheckedContinuation<PinAnswer?, Never>?
    private var read: CheckedContinuation<Bool, Never>?
    /// Messages on their way: the window stays for them.
    private var coming = 0
    private let window = LockWindow(over: .normal, by: 1)

    var isShowing: Bool { window.isShowing }

    /// Nil if the user cancels.
    func ask(_ new: PinScreen) async -> PinAnswer? {
        guard answer == nil else { return nil }
        window.show(PinDeskView())
        // Without a scene nobody can answer it, and all later ones would wait for this one.
        guard window.isShowing else { return nil }
        return await withCheckedContinuation { waiting in
            answer = waiting
            screen = new
        }
    }

    /// True for [go].
    @discardableResult
    func say(_ title: String, _ text: String, go: String = "OK", stop: String? = nil, isDangerous: Bool = false, whenLeft: Bool? = nil) async -> Bool {
        coming += 1
        window.show(PinDeskView())
        // A window that has just come can't present an alert yet, nor can one whose last alert is still going.
        repeat { try? await Task.sleep(for: .milliseconds(350)) } while read != nil
        coming -= 1
        return await withCheckedContinuation { waiting in
            read = waiting
            note = Note(title: title, text: text, go: go, stop: stop, isDangerous: isDangerous, whenLeft: whenLeft)
        }
    }

    fileprivate func reply(_ to: PinScreen.ID, _ with: PinAnswer?) {
        guard screen?.id == to else { return }
        let waiting = answer
        answer = nil
        screen = nil
        // What follows may need the keyboard at once.
        window.rest()
        waiting?.resume(returning: with)
        close()
    }

    fileprivate func reply(_ go: Bool) {
        guard let waiting = read else { return }
        read = nil
        note = nil
        window.rest()
        waiting.resume(returning: go)
        close()
    }

    /// PrintJet was left.
    func left() {
        if let screen, screen.ends { reply(screen.id, nil) }
        if let to = note?.whenLeft { reply(to) }
    }

    /// iOS dropped [scene], and the question in it: nobody can answer it any more.
    func drop(_ scene: UIWindowScene?) {
        guard window.drop(scene) else { return }
        let (asked, told) = (answer, read)
        (answer, read, screen, note) = (nil, nil, nil, nil)
        asked?.resume(returning: nil)
        told?.resume(returning: false)
    }

    /// Unless another question follows.
    private func close() {
        Task {
            try? await Task.sleep(for: .milliseconds(600))
            if screen == nil, note == nil, read == nil, coming == 0 { window.hide() }
        }
    }
}

private struct PinDeskView: View {
    @ObservedObject private var desk = PinDesk.shared

    var body: some View {
        ZStack {
            Color.clear
            if let screen = desk.screen {
                PinScreenView(screen: screen) { desk.reply(screen.id, $0) }.id(screen.id).transition(.opacity)
            }
        }
        .animation(.easeOut(duration: 0.15), value: desk.screen?.id)
        .background { Color.clear.alert(desk.note?.title ?? "", isPresented: Binding(get: { desk.note != nil }, set: { _ in }), presenting: desk.note) { note in
            Button(note.go, role: note.isDangerous ? .destructive : nil) { desk.reply(true) }
            if let stop = note.stop { Button(stop, role: .cancel) { desk.reply(false) } }
        } message: { Text($0.text) } }
    }
}
