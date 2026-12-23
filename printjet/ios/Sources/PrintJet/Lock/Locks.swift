import SwiftUI
import UIKit

/**
 What is locked now: the PINs, those that were entered and are still in use, and whether PrintJet
 itself is locked. The dialogs are in LockFlows.swift, the rules in LockRules.swift.
 */
@MainActor
final class Locks: ObservableObject {
    static let shared = Locks()

    @Published private(set) var state = LockState()
    @Published private(set) var open = OpenPins()
    @Published private(set) var isAppLocked = false
    /// PrintJet is in front.
    @Published private(set) var isActive = false
    /// How often PrintJet came back from the background; not after a question of iOS over it.
    @Published private(set) var returns = 0

    /// The screens of the tabs, which say what is open.
    private var screens: [Navigator] = []
    private var isRead = false
    private var left: ContinuousClock.Instant?
    /// What another app, a widget or Siri asked for while PrintJet was locked: the last of it, and what must not get lost of the rest.
    private var waiting: (then: () -> Void, otherwise: (() -> Void)?)?
    private var later: [() -> Void] = []
    private let lockWindow = LockWindow(over: .alert, by: 1)
    private let coverWindow = LockWindow(over: .alert, by: 2)

    private init() {
        // The sample screens have no PINs of their own to lose.
        guard !DemoMode.isOn else {
            isRead = true
            return
        }
        LockBox.forgetEarlier(Library.home)
        read()
        isAppLocked = !isRead || state.app != nil
    }

    /// Once, when PrintJet starts.
    func start(_ screens: [Navigator]) {
        guard self.screens.isEmpty else { return }
        self.screens = screens
        for one in screens { one.onChange = { [weak self] in self?.forgetSoon() } }
    }

    /// Before the first screen: what happens to PrintJet's scene.
    func watch() {
        guard !DemoMode.isOn else {
            isActive = true
            return
        }
        let center = NotificationCenter.default
        func on(_ name: Notification.Name, _ then: @escaping @MainActor (UIWindowScene?) -> Void) {
            // Without a queue it runs at once: the picture for the app switcher is taken right after.
            center.addObserver(forName: name, object: nil, queue: nil) { note in
                let scene = note.object as? UIWindowScene
                MainActor.assumeIsolated { then(scene) }
            }
        }
        on(UIScene.willDeactivateNotification) { [self] scene in
            isActive = false
            if !FaceCheck.isAsking { cover(scene) }
        }
        on(UIScene.didEnterBackgroundNotification) { [self] scene in
            left = left ?? .now
            cover(scene)
        }
        on(UIScene.willEnterForegroundNotification) { [self] scene in
            returns += 1
            comeBack(scene)
        }
        on(UIScene.didActivateNotification) { [self] scene in
            comeBack(scene)
            left = nil
            isActive = true
            coverWindow.hide()
        }
        on(UIApplication.protectedDataDidBecomeAvailableNotification) { [self] _ in readAgain() }
    }

    // MARK: - The PINs

    private func read() {
        switch LockBox.load() {
        case .state(let found): (state, isRead) = (found, true)
        case .none: (state, isRead) = (LockState(), true)
        case .notNow: break
        }
    }

    /// PrintJet was started while the iPhone was locked.
    private func readAgain() {
        Library.shared.reopen()
        guard !isRead else { return }
        read()
        if isRead, state.app == nil { opened() }
    }

    /// Nothing counts before it is saved.
    func change(_ by: (inout LockState) -> Void) throws {
        guard isRead else { throw LibraryError("The PINs can't be read just now. Unlock the iPhone, then open PrintJet again.") }
        var new = state
        by(&new)
        if !DemoMode.isOn { try LockBox.save(new) }
        state = new
    }

    /// Seconds until the next try for [key].
    func waits(_ key: String) -> TimeInterval {
        guard var tries = state.tries[key] else { return 0 }
        let before = tries, left = tries.left()
        if tries != before { try? change { $0.tries[key] = tries } }
        return left
    }

    func tried(_ key: String, right: Bool) {
        if right, state.tries[key] == nil { return }
        try? change {
            $0.tries = $0.tries.filter { !$0.value.isOver() }
            if right { $0.tries[key] = nil } else { $0.tries[key, default: PinTries()].failed() }
        }
    }

    // MARK: - What is open

    func entered(_ new: OpenPins) { open = new }

    private var onScreen: [String] { screens.flatMap(\.path).flatMap(\.shows) }

    /// A PIN counts as long as something that it opened is on the screen. After a moment: a screen
    /// that closes is still seen, and one that is replaced has its follower.
    func forgetSoon() {
        guard open != OpenPins() else { return }
        Task {
            try? await Task.sleep(for: .milliseconds(700))
            let tree = Library.shared.tree, still = open.used(by: onScreen, tree)
            guard still != open, !PinDesk.shared.isShowing else { return }
            if let safe = open.safe, still.safe == nil { DeletedFiles.shared.forget { tree[$0].map { tree.root($0) == safe } != false } }
            open = still
        }
    }

    /// Closes the Safes [roots] and the documents that are open from there. Not the tools: work in one of them would be lost.
    func leave(_ roots: [String]) {
        let tree = Library.shared.tree
        func isIn(_ id: String) -> Bool { roots.contains(id) || tree[id].flatMap(tree.root).map(roots.contains) == true }
        func goes(_ route: Route) -> Bool {
            if case .tool = route { return false }
            return route.shows.contains(where: isIn)
        }
        for one in screens where one.path.contains(where: goes) { one.path.removeAll(where: goes) }
    }

    func lockDemo() {
        state.app = Pins.keep("1234")
        isAppLocked = true
        lockWindow.show(AppLockView())
    }

    // MARK: - PrintJet itself

    /// Does [then] now, or once PrintJet is unlocked. Only the last counts; of the others, [otherwise] is done.
    func whenOpen(otherwise: (() -> Void)? = nil, _ then: @escaping () -> Void) {
        guard isAppLocked else { return then() }
        if let old = waiting?.otherwise { later.append(old) }
        waiting = (then, otherwise)
    }

    func untilOpen() async { while isAppLocked { try? await Task.sleep(for: .milliseconds(200)) } }

    private func comeBack(_ scene: UIWindowScene?) {
        readAgain()
        if let left, state.app != nil, AppLockRule.locks(leftFor: .now - left) { isAppLocked = true }
        if isAppLocked { lockWindow.show(AppLockView(), in: scene) }
    }

    func opened() {
        guard isAppLocked else { return }
        isAppLocked = false
        lockWindow.hide()
        let next = waiting, rest = later
        (waiting, later) = (nil, [])
        for one in rest { one() }
        next?.then()
    }

    /// For the picture in the app switcher.
    private func cover(_ scene: UIWindowScene?) {
        let tree = Library.shared.tree
        guard state.app != nil || !isRead || PinDesk.shared.isShowing || AppState.shared.printsPrivate
                || onScreen.contains(where: { LibraryStore.isSafe($0) || tree[$0].map(tree.isPrivate) == true }) else { return }
        coverWindow.show(LockCover(), takesKeys: false, in: scene)
    }
}

/// PrintJet's name and nothing else.
struct LockCover: View {
    var body: some View {
        ZStack {
            Color.page.ignoresSafeArea()
            VStack(spacing: 14) {
                Image(systemName: "printer.fill").font(.system(size: 52)).foregroundStyle(Color.brand)
                Text("PrintJet").font(.title2.weight(.bold))
            }
        }
        .accessibilityHidden(true)
    }
}

/// Over everything while PrintJet is locked.
private struct AppLockView: View {
    @ObservedObject private var locks = Locks.shared
    /// Another try is another screen.
    @State private var number = 0

    var body: some View {
        if let kept = locks.state.app {
            PinScreenView(screen: PinScreen(title: "PrintJet is locked", text: "Enter the PIN of the app.", key: "app", face: locks.state.appFace, cancels: false, isAppLock: true, forgot: .app) { await Locks.check($0, kept) }) { answer in
                if answer == .forgot { Task { if await Locks.shared.forgotApp() { locks.opened() } else { number += 1 } } } else { locks.opened() }
            }
            .id(number)
        } else { LockCover() }
    }
}

/// While PrintJet is locked, its screens behind the lock count as not in front: cameras stay off.
struct BehindLock: ViewModifier {
    @ObservedObject private var locks = Locks.shared
    @Environment(\.scenePhase) private var phase

    func body(content: Content) -> some View {
        content
            // Until the lock's own window is there.
            .overlay { if locks.isAppLocked { LockCover() } }
            .environment(\.scenePhase, locks.isAppLocked && phase == .active ? .inactive : phase)
    }
}
