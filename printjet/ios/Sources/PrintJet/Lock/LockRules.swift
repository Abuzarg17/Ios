import Foundation

/// The PINs that aren't a document's own, as [Pins] keeps them, and what was chosen with them. In the Keychain (Lock/LockBox.swift).
struct LockState: Codable, Equatable {
    var app: String?
    var appFace = false
    var safe: String?
    /// The false PIN of the Safe; it opens LibraryStore.decoy.
    var decoy: String?
    /// A false PIN made by somebody who had given the false PIN as the Safe's own. For them all has to
    /// look as if theirs were the real one; this opens LibraryStore.decoyOfDecoy.
    var spare: String?
    var safeVisible = true
    /// Whether the last new PIN allowed Face ID: the switch of the next one starts with it.
    var nextFace = true
    /// Wrong PINs, by what they were for.
    var tries: [String: PinTries] = [:]

    /// What wrong PINs are counted under: those of the Safe, and each new one for a Safe. There "can't be used" tells that it is somebody's.
    static let safeKey = "safe", newSafeKey = "safe-new"

    init() {}

    /// Notes a try. A right one ends the counting, but not for a Safe: with the false PIN in between,
    /// one could look for the real one without ever waiting (Locks.knows).
    mutating func tried(_ key: String, right: Bool, _ now: TimeInterval = PinTries.clock()) {
        tries = tries.filter { !$0.value.isOver(now) }
        if !right || key == Self.newSafeKey { tries[key, default: PinTries()].failed(now) } else if key != Self.safeKey { tries[key] = nil }
    }

    /// What an older version of PrintJet didn't write gets its usual value.
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        app = try c.decodeIfPresent(String.self, forKey: .app)
        appFace = try c.decodeIfPresent(Bool.self, forKey: .appFace) ?? false
        safe = try c.decodeIfPresent(String.self, forKey: .safe)
        decoy = try c.decodeIfPresent(String.self, forKey: .decoy)
        spare = try c.decodeIfPresent(String.self, forKey: .spare)
        safeVisible = try c.decodeIfPresent(Bool.self, forKey: .safeVisible) ?? true
        nextFace = try c.decodeIfPresent(Bool.self, forKey: .nextFace) ?? true
        tries = try c.decodeIfPresent([String: PinTries].self, forKey: .tries) ?? [:]
    }

    /// Which of the Safe's PINs this is; nil if none. Takes a moment.
    func safePin(_ pin: String) -> SafePin? {
        if Pins.matches(pin, safe) { return .real }
        if Pins.matches(pin, decoy) { return .falseOne }
        return Pins.matches(pin, spare) ? .spare : nil
    }

    /// Gives the PIN that [which] stands for another form.
    mutating func set(_ which: SafePin, _ kept: String?) {
        switch which {
        case .real: safe = kept
        case .falseOne: decoy = kept
        case .spare: spare = kept
        }
    }

    /// Whether there is a false PIN, for somebody who gave [pin] as that of the Safe.
    func hasFalse(for pin: SafePin) -> Bool {
        switch pin {
        case .real: decoy != nil
        case .falseOne: spare != nil
        // Theirs would open the same files as this one. Whoever made it knows what it is.
        case .spare: false
        }
    }

    /// Where a new false PIN goes that somebody makes who gave [pin].
    static func newFalse(for pin: SafePin) -> SafePin { pin == .real ? .falseOne : .spare }
}

/// Which of the Safe's PINs was typed.
enum SafePin: CaseIterable {
    case real, falseOne, spare

    var folder: String {
        switch self {
        case .real: LibraryStore.safe
        case .falseOne: LibraryStore.decoy
        case .spare: LibraryStore.decoyOfDecoy
        }
    }
}

/**
 Wrong PINs in a row. From the fifth on there is a wait before the next try, never longer than a quarter of an hour.
 Not by the time of day: whoever holds the iPhone could set that forward and go on guessing.
 */
struct PinTries: Codable, Equatable {
    var count = 0
    /// By [clock]; nil from an older version, which kept the time of day.
    var since: TimeInterval?

    private var wait: TimeInterval { count < 5 ? 0 : [30, 60, 300][min(count - 5, 3), default: 900] }

    /// Seconds since the iPhone was started, asleep or not. Nobody can set it.
    static func clock() -> TimeInterval {
        var t = timespec()
        clock_gettime(CLOCK_MONOTONIC_RAW, &t)
        return TimeInterval(t.tv_sec) + TimeInterval(t.tv_nsec) / 1e9
    }

    mutating func failed(_ now: TimeInterval = clock()) {
        count += 1
        since = now
    }

    /**
     The seconds until the next try. After a restart of the iPhone the wait begins again. If the iPhone
     has been on for longer than it was then, that can't be told, but it only makes the wait longer.
     */
    mutating func left(_ now: TimeInterval = clock()) -> TimeInterval {
        let from = since.map { $0 <= now ? $0 : now } ?? now
        since = from
        return max(0, wait - (now - from))
    }

    /// Nothing of it matters any more.
    func isOver(_ now: TimeInterval = clock()) -> Bool { since.map { now - $0 > 86400 } ?? false }
}

private extension Array {
    subscript(i: Int, default other: Element) -> Element { indices.contains(i) ? self[i] : other }
}

/// What was entered and is still in use: the kept forms of PINs, and the folder of the Safe that is open.
/// By the kept form a copy of an open document is open too.
struct OpenPins: Equatable {
    var pins: Set<String> = []
    var safe: String?

    /// What the documents and folders [ids], which are open on the screen, use of it.
    func used(by ids: [String], _ tree: DocTree) -> OpenPins {
        let docs = ids.compactMap { tree[$0] }, all = docs.flatMap { tree.around($0) + [$0] }
        let roots = ids.filter(LibraryStore.isSafe) + docs.compactMap(tree.root)
        return OpenPins(pins: pins.intersection(all.compactMap { $0.lock?.pin }), safe: safe.flatMap { roots.contains($0) ? $0 : nil })
    }
}

/// One PIN to be entered: that of a document or folder, or that of the Safe it is in.
struct PinNeed: Equatable {
    var name: String
    var lock: ItemLock?
    var safe: String?

    var key: String { safe ?? lock?.pin ?? "" }

    /**
     What has to be entered before something is done with [docs]: the Safe and locked folders around
     them, their own PINs and, with [inside], those of what they hold: for deleting, sharing, packing
     and moving, but not for opening or renaming. Nothing that is open already. A Safe without a PIN
     asks for none: every one would be wrong.
     */
    static func all(_ docs: [Doc], _ tree: DocTree, open: OpenPins, hasSafe: Bool, inside: Bool) -> [PinNeed] {
        var out: [PinNeed] = []
        for doc in docs.map({ tree[$0.id] ?? $0 }) {
            if hasSafe, let safe = tree.root(doc) { out.append(PinNeed(name: "Safe", safe: safe)) }
            for locked in tree.around(doc) + [doc] + (inside && doc.isFolder ? tree.under(doc.id) : []) {
                if let lock = locked.lock { out.append(PinNeed(name: locked.name, lock: lock)) }
            }
        }
        var seen: Set<String> = []
        return out.filter { need in
            let isOpen = need.lock.map { open.pins.contains($0.pin) } ?? (need.safe == open.safe)
            return !isOpen && seen.insert(need.key).inserted
        }
    }
}

/// What a document is called outside the app: on the Lock Screen, at the printer, in Activity.
enum PublicName {
    static let locked = "Locked document"

    /// What PrintJet adds to the name of a document made from another: "(signed)", "+ more", "(1)", "page 3", ", pages 2-4", ", 5 pages", and an extension.
    private static let ending = try! NSRegularExpression(pattern: "^( \\([^()]*\\)| \\+ more|,? pages? \\d+([-–]\\d+)?|,? \\d+ pages|\\.[A-Za-z0-9]{1,5})*$")

    /// [title] without the name of a private document, or of a file made from one. Only for a title of
    /// which nothing else is known: where the files are known, they decide.
    static func of(_ title: String, _ tree: DocTree) -> String {
        tree.docs.contains { !$0.isFolder && isOf($0.name, title) && tree.isPrivate($0) } ? locked : title
    }

    /// Whether [title] is what a print or file of a document called [name] is called.
    static func isOf(_ name: String, _ title: String) -> Bool {
        guard !name.isEmpty, let start = title.range(of: name, options: [.caseInsensitive, .anchored]) else { return false }
        let rest = String(title[start.upperBound...])
        return ending.firstMatch(in: rest, range: NSRange(rest.startIndex..., in: rest)) != nil
    }
}

/// Who may go on with a private print after PrintJet was left.
enum PrintPin {
    /// Who knows the PINs of its documents.
    case pins
    /// Nobody can say which PIN it is, such as that of a document that is gone: whoever knows the iPhone's own code.
    case owner
    /// It isn't private any more.
    case nobody

    static func of(_ ids: [String], _ tree: DocTree, hasSafe: Bool) -> PrintPin {
        let docs = ids.compactMap { tree[$0] }
        if !PinNeed.all(docs, tree, open: OpenPins(), hasSafe: hasSafe, inside: false).isEmpty { return .pins }
        return ids.isEmpty || docs.count < ids.count || docs.contains(where: tree.isPrivate) ? .owner : .nobody
    }
}

/// When PrintJet locks itself again.
enum AppLockRule {
    /// Long enough to photograph a stack of paper or to choose a file.
    static let away: Duration = .seconds(600)

    static func locks(leftFor time: Duration?) -> Bool { time.map { $0 > away } ?? false }
}
