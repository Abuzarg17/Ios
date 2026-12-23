import SwiftUI
import UIKit

/// What a tool asks while it is at work, which waits for the answer: the password of a file, or whether to go on.
@MainActor
final class ToolQuestions: ObservableObject {
    enum Question {
        /// [leave]: the button for one who doesn't know it.
        case password(name: String, wrong: Bool, leave: String)
        case note(title: String, text: String, go: String, stop: String?)
    }

    @Published private(set) var asked: Question?
    private var answer: CheckedContinuation<String?, Never>?

    /// What was typed; nil if it is left out, or the work was stopped.
    func password(of name: String, wrong: Bool, leave: String = "Cancel") async -> String? { await ask(.password(name: name, wrong: wrong, leave: leave)) }

    /// To be read before it goes on; false to stop.
    @discardableResult
    func tell(_ title: String, _ text: String, go: String = "Go on", stop: String? = nil) async -> Bool { await ask(.note(title: title, text: text, go: go, stop: stop)) != nil }

    private func ask(_ question: Question) async -> String? {
        // The alert before has to be gone before the next one comes.
        try? await Task.sleep(for: .milliseconds(400))
        let text: String? = await withTaskCancellationHandler {
            await withCheckedContinuation { waiting in
                guard !Task.isCancelled, answer == nil else { return waiting.resume(returning: nil) }
                answer = waiting
                asked = question
            }
        } onCancel: { Task { @MainActor in self.reply(nil) } }
        // And what the tool shows next has to wait for this one.
        try? await Task.sleep(for: .milliseconds(400))
        return text
    }

    fileprivate func reply(_ text: String?) {
        asked = nil
        answer?.resume(returning: text)
        answer = nil
    }
}

/// When something can be shown over the tabs: a second alert or sheet on top of another one gets lost.
@MainActor
enum ScreenRoom {
    /// The print screen covers the tabs, and shows by itself what concerns it.
    static var printing = false

    /// Waits until nothing else is open, nor on its way out. False if the task was stopped.
    static func wait() async -> Bool {
        repeat {
            try? await Task.sleep(for: .milliseconds(400))
            if Task.isCancelled { return false }
        } while !isFree
        return true
    }

    /// Nothing is open over the tabs, or over the print screen, and nothing asks for a PIN.
    static var isFree: Bool { layers <= (printing ? 1 : 0) && !PinDesk.shared.isShowing && !Locks.shared.isAppLocked }

    private static var layers: Int {
        let window = UIApplication.shared.connectedScenes.compactMap { ($0 as? UIWindowScene)?.keyWindow }.first
        var count = 0, top = window?.rootViewController?.presentedViewController
        while let one = top {
            count += 1
            top = one.presentedViewController
        }
        return count
    }
}

extension View {
    /// Shows what [questions] asks.
    /// Not where [on] is false: another screen on top of it does.
    func asks(_ questions: ToolQuestions, on: Bool = true) -> some View { modifier(ToolAsking(questions: questions, on: on)) }
}

private struct ToolAsking: ViewModifier {
    @ObservedObject var questions: ToolQuestions
    var on: Bool
    @State private var typed = ""

    private var title: String {
        switch questions.asked {
        case .password: "Enter password"
        case .note(let title, _, _, _): title
        case nil: ""
        }
    }

    func body(content: Content) -> some View {
        // On a view of its own: two alerts on one hide each other.
        content.background { Color.clear.alert(title, isPresented: Binding(get: { on && questions.asked != nil }, set: { _ in }), presenting: questions.asked) { asked in
            switch asked {
            case .password(_, _, let leave):
                SecureField("Password", text: $typed)
                Button("Open") { answer(typed) }
                Button(leave, role: .cancel) { answer(nil) }
            case .note(_, _, let go, let stop):
                Button(go) { answer("") }
                if let stop { Button(stop, role: .cancel) { answer(nil) } }
            }
        } message: { asked in
            switch asked {
            case .password(let name, let wrong, _): Text(wrong ? "That password doesn't open “\(name)”. Try again." : "“\(name)” is locked.")
            case .note(_, let text, _, _): Text(text)
            }
        } }
    }

    private func answer(_ text: String?) {
        typed = ""
        questions.reply(text)
    }
}
