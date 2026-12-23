import SwiftUI

/// The dialogs about PINs, each from its first question to what it does.
extension Locks {
    static let wrongPin = "Wrong PIN. Try again."
    private static let taken = "This PIN can't be used here. Choose another one."
    private var desk: PinDesk { .shared }
    fileprivate var library: Library { .shared }

    static func check(_ pin: String, _ kept: String) async -> String? {
        await Task.detached(priority: .userInitiated) { Pins.matches(pin, kept) }.value ? nil : wrongPin
    }

    private static func keep(_ pin: String) async -> String { await Task.detached(priority: .userInitiated) { Pins.keep(pin) }.value }

    /// Saves a change of the PINs, or says why it wasn't.
    private func save(_ by: (inout LockState) -> Void) async -> Bool {
        do { try change(by); return true } catch {
            await desk.say("That didn't work", error.localizedDescription)
            return false
        }
    }

    private func attempt(_ by: () throws -> Void) async -> Bool {
        do { try by(); return true } catch {
            await desk.say("That didn't work", error.localizedDescription)
            return false
        }
    }

    /// For one who may forget it.
    private var remember: String {
        FaceCheck.hasCode ? "Remember it well. If you forget it, the code of the iPhone itself can take PINs away."
            : "Remember it well. This iPhone has no code of its own, and without one a forgotten PIN can't be taken away."
    }

    // MARK: - Documents and folders

    /// Asks for the PINs that [docs] need, then does [then]. [inside]: also for those within folders, for all that gives them away or changes them.
    func ask(_ docs: [Doc], inside: Bool = true, _ then: @escaping @MainActor () -> Void) {
        guard !needs(docs, inside, open).isEmpty else { return then() }
        Task {
            if await unlock(docs, inside: inside) { then() }
            forgetSoon()
        }
    }

    private func needs(_ docs: [Doc], _ inside: Bool, _ open: OpenPins) -> [PinNeed] {
        PinNeed.all(docs, library.tree, open: open, hasSafe: state.safe != nil, inside: inside)
    }

    /// One PIN after the other; Face ID is asked for once, for all that allow it. False if the user cancels: then none counts.
    func unlock(_ docs: [Doc], inside: Bool = true) async -> Bool {
        var got = open, since = returns
        while let need = needs(docs, inside, got).first {
            await untilOpen()
            guard let answer = await enter(need) else { return false }
            // PrintJet was left meanwhile: what was open before isn't any more.
            if returns != since { (got, since) = (open, returns) }
            switch answer {
            case .forgot: guard await removeAll() else { return false }
            case .face: for one in needs(docs, inside, got) where one.lock?.face == true { got.pins.insert(one.key) }
            case .pin(let pin):
                if let safe = need.safe { got.safe = safe } else {
                    got.pins.insert(need.key)
                    // The same PIN may be that of the others too.
                    let rest = needs(docs, inside, got).compactMap(\.lock?.pin)
                    got.pins.formUnion(await Task.detached(priority: .userInitiated) { rest.filter { Pins.matches(pin, $0) } }.value)
                }
            case .again: break
            }
        }
        entered(got)
        return true
    }

    /// Before a print of the private documents [ids] goes on, or shows again, after PrintJet was left. [what]: that, for the iPhone's own question.
    func unlockPrint(_ ids: [String], _ what: String) async -> Bool {
        await untilOpen()
        switch PrintPin.of(ids, library.tree, hasSafe: state.safe != nil) {
        case .nobody: return true
        case .owner:
            // iOS shows its question only over a PrintJet that is in front.
            while !isActive { try? await Task.sleep(for: .milliseconds(200)) }
            return FaceCheck.hasCode ? await FaceCheck.askOwner(what) : true
        case .pins:
            defer { forgetSoon() }
            return await unlock(ids.compactMap { library[$0] }, inside: false)
        }
    }

    private func enter(_ need: PinNeed) async -> PinAnswer? {
        if let safe = need.safe {
            let state = state
            let answer = await desk.ask(PinScreen(title: "The Safe is locked", text: "Enter its PIN.", key: LockState.safeKey, forgot: .all) { pin in
                await Self.which(pin, state)?.folder == safe ? nil : Self.wrongPin
            })
            if case .pin = answer, let which = SafePin.allCases.first(where: { $0.folder == safe }) { knows(which) }
            return answer
        }
        guard let lock = need.lock else { return nil }
        return await desk.ask(PinScreen(title: "“\(need.name)” is locked", text: "Enter its PIN.", key: lock.pin, face: lock.face, forgot: .all) { await Self.check($0, lock.pin) })
    }

    /// Typed twice, and whether Face ID may open it too.
    private func newPin(_ title: String, _ text: String, face: Bool = false, key: String? = nil, ends: Bool = false, problem: @escaping @MainActor (String) async -> String? = { _ in nil }) async -> (pin: String, face: Bool)? {
        desk.wantsFace = face && state.nextFace && FaceCheck.support == .ready
        while true {
            guard case .pin(let first)? = await desk.ask(PinScreen(title: title, text: text, key: key, offersFace: face, ends: ends, check: problem)) else { return nil }
            let second = await desk.ask(PinScreen(title: "Enter it again", text: "So that it is the one you mean.", again: true, ends: ends) { $0 == first ? nil : "Not the same PIN. Try again." })
            switch second {
            case .pin: return (first, face && desk.wantsFace)
            case .again: continue
            default: return nil
            }
        }
    }

    /// A PIN for a document or a folder; nil if the user cancels.
    func newLock(for name: String, isFolder: Bool, ends: Bool = false) async -> ItemLock? {
        guard let new = await newPin("A PIN for “\(name)”", (isFolder ? "It is asked for before the folder is opened. " : "It is asked for before the document is opened. ") + remember, face: true, ends: ends) else { return nil }
        // Only where the next switch starts.
        if FaceCheck.support == .ready { try? change { $0.nextFace = new.face } }
        return ItemLock(pin: await Self.keep(new.pin), face: new.face)
    }

    func setPin(_ doc: Doc) { Task { await givePin(doc) } }

    private func givePin(_ doc: Doc) async {
        guard await unlock([doc], inside: false), let lock = await newLock(for: doc.name, isFolder: doc.isFolder, ends: library.tree.isPrivate(doc)) else { return }
        // It may be open on the screen, and stays so.
        var now = open
        now.pins.insert(lock.pin)
        entered(now)
        await setLock(lock, on: doc)
        forgetSoon()
    }

    /// Asks for it once more, also where it is open.
    func removePin(_ doc: Doc) { Task { await takePin(doc) } }

    private func takePin(_ doc: Doc) async {
        guard await unlock(library.tree.around(library[doc.id] ?? doc), inside: false), let lock = library[doc.id]?.lock else { return }
        switch await enter(PinNeed(name: doc.name, lock: lock)) {
        case .pin, .face: await setLock(nil, on: doc)
        case .forgot: _ = await removeAll()
        default: break
        }
        forgetSoon()
    }

    private func setLock(_ lock: ItemLock?, on doc: Doc) async {
        _ = await attempt { try library.change { store in _ = try store.update(doc.id) { kept in kept.lock = lock } } }
    }

    /**
     For one who forgot a PIN: Face ID or the iPhone's code is asked for. Files first, then the
     PINs of the Safe: if PrintJet were closed in between, an empty Safe would still have its PIN.
     */
    @discardableResult
    func removeAll() async -> Bool {
        guard await desk.say("Remove all PINs?", "Every document and folder opens without a PIN, and what is in the Safe moves to an ordinary folder in My files. The PIN of the app stays. The iPhone asks for \(FaceCheck.support == .ready ? FaceCheck.name + " or its code" : "its code") first.", go: "Continue", stop: "Cancel") else { return false }
        guard FaceCheck.hasCode else {
            await desk.say("This iPhone has no code", "PINs can only be removed after the iPhone's own code. Set one up in the iPhone's Settings first, then come back.")
            return false
        }
        guard await FaceCheck.askOwner("Remove all PINs in PrintJet") else { return false }
        leave(SafePin.allCases.map(\.folder))
        guard await attempt({
            try library.change { try $0.openUp(SafePin.allCases.map(\.folder), locks: true) }
            try change { ($0.safe, $0.decoy, $0.spare, $0.tries, $0.safeVisible) = (nil, nil, nil, $0.tries.filter { $0.key == "app" }, true) }
        }) else { return false }
        entered(OpenPins())
        await desk.say("All PINs are removed", "Your documents open without a PIN now.")
        return true
    }

    // MARK: - The app

    func flipAppPin() {
        Task {
            if let kept = state.app {
                let answer = await desk.ask(PinScreen(title: "Turn off the app PIN", text: "Enter it once more.", key: "app", face: state.appFace) { await Self.check($0, kept) })
                if answer != nil { _ = await save { ($0.app, $0.appFace) = (nil, false) } }
            } else if let new = await newPin("A PIN for PrintJet", "It is asked for when PrintJet starts, and when you come back after ten minutes. \(remember)", face: true) {
                let kept = await Self.keep(new.pin), ready = FaceCheck.support == .ready
                _ = await save {
                    ($0.app, $0.appFace) = (kept, new.face)
                    if ready { $0.nextFace = new.face }
                }
            }
        }
    }

    /**
     Android has no way out here but a new installation, which deletes My files. Nobody loses their
     documents over four digits: whoever knows the iPhone's code can take the app's PIN away.
     */
    func forgotApp() async -> Bool {
        guard FaceCheck.hasCode else {
            await sayOverLock("This iPhone has no code", "The PIN can only be taken away with the iPhone's own code. Set one up in the iPhone's Settings first, then come back.")
            return false
        }
        guard await FaceCheck.askOwner("Take the PIN of PrintJet away") else { return false }
        do { try change { ($0.app, $0.appFace, $0.tries["app"]) = (nil, false, nil) } } catch {
            await sayOverLock("That didn't work", "The PIN couldn't be taken away: \(error.localizedDescription) Restart the iPhone, then try once more.")
            return false
        }
        return true
    }

    /// For the lock when the PINs can't be read (UnreadPins).
    func goOnWithCode() async -> Bool {
        guard FaceCheck.hasCode else {
            await sayOverLock("This iPhone has no code", "PrintJet needs the iPhone's own code for that. Set one up in the iPhone's Settings first, then come back.")
            return false
        }
        return await FaceCheck.askOwner("Open PrintJet without its PINs")
    }

    /// The desk's window is below that of the lock.
    private func sayOverLock(_ title: String, _ text: String) async {
        guard var top = LockWindow.scene?.keyWindow?.rootViewController else { return }
        while let next = top.presentedViewController { top = next }
        await withCheckedContinuation { (done: CheckedContinuation<Void, Never>) in
            let alert = UIAlertController(title: title, message: text, preferredStyle: .alert)
            alert.addAction(UIAlertAction(title: "OK", style: .default) { _ in done.resume() })
            top.present(alert, animated: true)
        }
    }

    // MARK: - The Safe

    private static func which(_ pin: String, _ state: LockState) async -> SafePin? {
        await Task.detached(priority: .userInitiated) { state.safePin(pin) }.value
    }

    /// The PIN of the Safe, whichever; nil if the user cancels, or removes all PINs.
    private func enterSafe(_ title: String, _ text: String) async -> SafePin? {
        let state = state
        var found: SafePin?
        let answer = await desk.ask(PinScreen(title: title, text: text, key: LockState.safeKey, forgot: .all) { pin in
            found = await Self.which(pin, state)
            return found == nil ? Self.wrongPin : nil
        })
        if answer == .forgot { await removeAll() }
        guard case .pin = answer, let safe = found else { return nil }
        knows(safe)
        return safe
    }

    /// Opens it, or makes it the first time; [then] gets the folder that its files have.
    func openSafe(_ then: @escaping @MainActor (String) -> Void) {
        Task {
            guard state.safe != nil else { return await firstSafe(then) }
            guard let which = await enterSafe("Open the Safe", "Enter its PIN.") else { return }
            enter(which.folder, then)
        }
    }

    private func enter(_ root: String, _ then: @MainActor (String) -> Void) {
        var now = open
        now.safe = root
        entered(now)
        then(root)
        forgetSoon()
    }

    /// The Safe has no PIN: it was never used, or its files are there and the PIN isn't, as after PrintJet was signed anew. Every PIN would be wrong then, so it opens.
    private func firstSafe(_ then: @escaping @MainActor (String) -> Void) async {
        let tree = library.tree, roots = SafePin.allCases.map(\.folder), hasFiles = roots.contains { !tree.all(in: $0).isEmpty }
        if hasFiles {
            // Whoever came first could look in, or give it a PIN of their own.
            if FaceCheck.hasCode { guard await FaceCheck.askOwner("Open the Safe without its PIN") else { return } }
            guard await attempt({ try library.change { try $0.joinSafes() } }) else { return }
            let since = returns
            guard await desk.say("The Safe has no PIN", "This iPhone doesn't know it any more. Give the Safe a new one, so that nobody else opens it.", go: "Create a PIN", stop: "Open without", whenLeft: false) else {
                if returns == since { enter(LibraryStore.safe, then) }
                return
            }
        } else {
            guard await desk.say("Make a Safe?", "It is a folder with a PIN of its own, and nothing in it shows anywhere else. What is in the Safe isn't in the iPhone's backup. On a new iPhone it will be missing.", go: "Create a PIN", stop: "Cancel") else { return }
        }
        guard let new = await newPin("A PIN for the Safe", remember, ends: hasFiles) else { return }
        let kept = await Self.keep(new.pin)
        guard await save({ $0.safe = kept }) else { return }
        enter(LibraryStore.safe, then)
    }

    func changeSafePin() {
        Task {
            guard let which = await enterSafe("Change the PIN of the Safe", "Enter the one you have now.") else { return }
            guard let new = await newPin("A new PIN for the Safe", remember, key: LockState.newSafeKey, ends: true, problem: taken) else { return }
            let kept = await Self.keep(new.pin)
            _ = await save { $0.set(which, kept) }
        }
    }

    /// In the same words whichever of them it is: that there is another one is nobody's business.
    private var taken: @MainActor (String) async -> String? {
        let state = state
        return { await Self.which($0, state) == nil ? nil : Self.taken }
    }

    /// Settings only say "False PIN": whether there is one is told to who knows the Safe's PIN. To who gave the false one, all looks as if it were the real one.
    func falsePin() {
        Task {
            guard let which = await enterSafe("False PIN", "Enter the PIN of the Safe.") else { return }
            if state.hasFalse(for: which) {
                guard !(await desk.say("The false PIN is on", "If you turn it off, what is in its Safe moves to an ordinary folder in My files.", go: "Keep it", stop: "Turn off", whenLeft: true)) else { return }
                let roots = which == .real ? [LibraryStore.decoy, LibraryStore.decoyOfDecoy] : [LibraryStore.decoyOfDecoy]
                leave(roots)
                _ = await attempt {
                    try library.change { try $0.openUp(roots, locks: false) }
                    try change {
                        if which == .real { $0.decoy = nil }
                        $0.spare = nil
                    }
                }
            } else if which == .spare {
                await desk.say("False PIN", "This PIN can't have a false one.")
            } else {
                guard await desk.say("Make a false PIN?", "It opens another Safe, for when somebody makes you open yours.", go: "Create a PIN", stop: "Cancel", whenLeft: false),
                      let new = await newPin("A false PIN", "Not the one of your Safe.", key: LockState.newSafeKey, ends: true, problem: taken) else { return }
                let kept = await Self.keep(new.pin)
                guard await save({ $0.set(LockState.newFalse(for: which), kept) }) else { return }
                await desk.say("The false PIN is set", "Open the Safe with it and put a few files there that anyone may see. Those in your own Safe don't show.")
            }
        }
    }

    /// Hides or shows it; both ask for its PIN.
    func flipSafe() {
        Task {
            let shows = !state.safeVisible
            if state.safe != nil {
                guard await enterSafe(shows ? "Show the Safe" : "Hide the Safe", "Enter its PIN.") != nil else { return }
            }
            guard await save({ $0.safeVisible = shows }), !shows else { return }
            leave(SafePin.allCases.map(\.folder))
            await desk.say("The Safe is hidden", "Its files are still there. To show it again, go to Settings, PINs.")
        }
    }
}

extension Locks {
    /// `-PJScreen lock-app`, `lock-doc`, `lock-wait` and `lock-new`: the PIN pad as it is over the app. The PIN is 1234.
    func showDemo() {
        guard let screen = DemoMode.screen, screen.hasPrefix("lock-") else { return }
        Task {
            try? await Task.sleep(for: .milliseconds(500))
            switch screen {
            case "lock-app": lockDemo()
            case "lock-new": _ = await newLock(for: "Rental agreement", isFolder: false)
            default:
                guard let doc = library.tree.docs.first(where: { $0.lock != nil }), let lock = doc.lock else { return }
                if screen == "lock-wait" { for _ in 0..<6 { tried(lock.pin, right: false) } }
                ask([doc]) {}
            }
        }
    }
}
