import Foundation

enum ListenStatus { case preparing, playing, paused, ended }

/// Why nothing is spoken.
enum ListenProblem { case noVoice, stopped, soundInUse }

/// What is being read aloud, and where it is.
struct ListenPlaying {
    var title: String
    var script: ListenScript
    /// As voices write it: "de", "en-GB".
    var language: String
    /// That of the voice that really speaks.
    var spoken: String?
    var speed: Double
    /// Where in the script's text it is.
    var place = 0
    var status = ListenStatus.paused
    var problem: ListenProblem?
    /// Counts the times the place or the speed was changed by hand.
    var jumps = 0

    var isOn: Bool { status == .playing || status == .preparing }
    /// Estimated, at the chosen speed.
    var elapsed: Double { script.seconds(at: place) / speed }
    var total: Double { script.seconds / speed }
    /// The sentence that is read, if there is any.
    var sentence: ListenSentence? {
        let n = script.sentence(at: place)
        return n < 0 ? nil : script.sentences[n]
    }
}

/// What a voice tells about the pieces of text it was given.
enum ListenHeard {
    /// It can be used now.
    case ready
    case started(Int)
    /// The word at this place in the piece is spoken; not every voice says so.
    case word(Int, at: Int)
    case finished(Int)
    /// It broke off, for whatever reason but ours.
    case failed(Int)
}

/// Something that speaks.
@MainActor
protocol ListenVoice: AnyObject {
    /// Once, before anything else.
    func open(_ heard: @escaping @MainActor (ListenHeard) -> Void)
    /// What it speaks on this phone, such as "en-GB"; empty until it is ready.
    var languages: [String] { get }
    /// The language of the voice it takes for [language], such as "en-GB" for "en"; nil if it has none.
    func use(_ language: String, speed: Double) -> String?
    /// Speaks [text] after what it was given before, or [now], instead of it.
    func say(_ piece: Int, _ text: String, now: Bool)
    func hush()
}

/// The phone's loudspeaker or headphones, shared with other apps and calls.
@MainActor
protocol ListenSound: AnyObject {
    /// False if a call or something else that can't be interrupted has it.
    func take() -> Bool
    func leave()
}

/**
 Reads a [ListenScript] aloud, sentence by sentence, and knows where it is. It knows nothing of
 the phone: voice, sound and clock are given to it, so that Tests/run-listen-checks.sh can play them.
 */
@MainActor
final class ListenPlayer {
    /// Does something after so many seconds; what it gives back prevents that.
    typealias Later = (_ seconds: Double, _ what: @escaping @MainActor () -> Void) -> () -> Void

    /// A sentence, or the rest of one, that the voice was given.
    private struct Piece {
        var id: Int
        var start: Int
        var end: Int
    }

    static let speeds = [0.5, 0.75, 1, 1.25, 1.5, 2]
    private static let step = 0.5
    /// Seconds; some voices load for a long time before the first word.
    private static let patience = 60.0
    private static let speedKey = "listen.speed"

    private(set) var now: ListenPlaying? { didSet { onChange(now) } }
    var onChange: (ListenPlaying?) -> Void = { _ in }
    /// What the phone's voices speak. They stay known after a voice is gone, to choose another one.
    private(set) var languages: [String] = []

    private let newVoice: () -> ListenVoice
    private let sound: ListenSound
    private let later: Later
    private let defaults: UserDefaults

    private var voice: ListenVoice?
    private var ready = false
    private var count = 0
    /// What is spoken, and what comes after it: without the next one waiting there would be gaps.
    private var given: [Piece] = []
    /// This voice says which word it is at: no need to guess.
    private var tellsWords = false
    /// A call interrupted it, and it goes on afterwards.
    private var resting = false
    private var stopTick: () -> Void = {}
    private var stopLate: () -> Void = {}

    init(voice: @escaping () -> ListenVoice, sound: ListenSound, later: @escaping Later, defaults: UserDefaults = .standard) {
        newVoice = voice
        self.sound = sound
        self.later = later
        self.defaults = defaults
    }

    private func change(_ by: (inout ListenPlaying) -> Void) {
        guard var p = now else { return }
        by(&p)
        now = p
    }

    // MARK: - From the reader and the Lock Screen

    /// Ready to read [script] from [place] on; [play] starts it.
    func load(_ title: String, _ script: ListenScript, language: String, place: Int = 0) {
        silence()
        resting = false
        let speed = defaults.double(forKey: Self.speedKey)
        now = ListenPlaying(title: title, script: script, language: language, speed: Self.speeds.contains(speed) ? speed : 1, place: min(max(0, place), script.count))
    }

    /// The same document with more of its text.
    func extend(_ script: ListenScript) {
        guard let p = now else { return }
        let ended = p.status == .ended
        change {
            $0.script = script
            $0.place = ended ? min($0.place, script.count) : script.word(at: $0.place)
            if ended { $0.status = .paused }
        }
        // A voice that is still starting reads the new text by itself.
        if p.isOn, ready { speak() } else if ended { play() }
    }

    /// Something to read is coming. The sound is taken now, while PrintJet is on the screen: later iOS may refuse it.
    func prepare() { _ = sound.take() }

    func play() {
        guard let p = now, !p.isOn, !p.script.sentences.isEmpty else { return }
        guard sound.take() else { return change { $0.problem = .soundInUse } }
        resting = false
        change {
            if $0.status == .ended { $0.place = 0 }
            $0.status = .preparing
            $0.problem = nil
        }
        if voice == nil {
            let new = newVoice()
            voice = new
            ready = false
            expect(0)
            new.open { [weak self, weak new] heard in
                // One that was closed may still have something to say.
                if let self, let new, self.voice === new { self.hear(heard) }
            }
        } else if ready { speak() } else { expect(0) }
    }

    /// The sound stays ours, as with music: the buttons on the Lock Screen go on working.
    func pause() {
        resting = false
        guard now?.isOn == true else { return }
        silence()
        change { $0.status = .paused }
    }

    /// Goes on at [place]; stays paused if it was. After the end it reads on from there.
    func seek(_ place: Int) {
        guard let p = now else { return }
        let at = p.script.word(at: place), ended = p.status == .ended
        change {
            $0.place = at
            $0.jumps += 1
            if ended { $0.status = .paused }
        }
        if at >= p.script.count { end() } else if ended { play() } else if p.isOn, ready { speak() }
    }

    func seek(seconds: Double) {
        if let p = now { seek(p.script.place(at: seconds * p.speed)) }
    }

    func skip(_ seconds: Double) {
        if let p = now { seek(seconds: max(0, p.elapsed + seconds)) }
    }

    func setSpeed(_ speed: Double) {
        defaults.set(speed, forKey: Self.speedKey)
        change {
            $0.speed = speed
            $0.jumps += 1
        }
        if now?.isOn == true, ready { speak() }
    }

    func setLanguage(_ language: String) {
        change {
            $0.language = language
            $0.problem = nil
            // While it is paused no voice is asked.
            if languages.contains(language) { $0.spoken = language }
        }
        if now?.isOn == true, ready { speak() }
    }

    func dismissProblem() { change { $0.problem = nil } }

    /// The reader was left.
    func close() {
        silence()
        voice = nil
        resting = false
        sound.leave()
        if now != nil { now = nil }
    }

    // MARK: - From the phone

    /// A call or another app has taken the sound.
    func interrupted() {
        guard now?.isOn == true else { return }
        pause()
        resting = true
    }

    /// That is over, and [goOn]: the phone thinks we may go on.
    func interruptionEnded(goOn: Bool) {
        guard resting else { return }
        resting = false
        if goOn { play() }
    }

    /// Headphones were pulled out: nothing is read through the loudspeaker by itself, also not after a call.
    func unplugged() { pause() }

    /// The phone's sound service was started anew: what was given to the voice is lost.
    func soundLost() {
        if now?.isOn == true { fail(.stopped) } else { voice = nil }
    }

    // MARK: - With the voice

    private func silence() {
        if !given.isEmpty { voice?.hush() }
        given = []
        stopTick()
        stopLate()
    }

    private func end() {
        silence()
        sound.leave()
        change {
            $0.status = .ended
            $0.place = $0.script.count
        }
    }

    private func fail(_ problem: ListenProblem) {
        silence()
        sound.leave()
        // A new one next time: the user may have added a voice, or this one is broken.
        voice = nil
        change {
            $0.status = .paused
            $0.problem = problem
        }
    }

    /// Reads on from the place where it is, whatever is being said now.
    private func speak() {
        guard let p = now, let voice else { return }
        guard let spoken = voice.use(p.language, speed: p.speed) else { return fail(.noVoice) }
        change { $0.spoken = spoken }
        given = []
        // The clock may have stopped in the middle of a word.
        if give(p, from: p.script.word(at: p.place), now: true) { expect() } else { end() }
    }

    /// What is given next should be heard, or be over, in good time: a voice that died says nothing.
    private func expect(_ seconds: Double? = nil) {
        guard let p = now else { return }
        let long = seconds ?? given.first.map { (p.script.seconds(at: $0.end) - p.script.seconds(at: $0.start)) / p.speed } ?? 0
        stopLate()
        stopLate = later(Self.patience + long * 4) { [weak self] in self?.fail(.stopped) }
    }

    private func give(_ p: ListenPlaying, from place: Int, now: Bool) -> Bool {
        guard place < p.script.count else { return false }
        let s = p.script.sentences[p.script.sentence(at: place)]
        count += 1
        let piece = Piece(id: count, start: max(place, s.start), end: s.end)
        given.append(piece)
        voice?.say(piece.id, p.script.words(piece.start, piece.end), now: now)
        return true
    }

    private func hear(_ heard: ListenHeard) {
        switch heard {
        case .ready:
            ready = true
            languages = voice?.languages ?? []
            // They can be shown now.
            change { _ in }
            if now?.status == .preparing { speak() }
        case .started(let id):
            guard let i = given.firstIndex(where: { $0.id == id }) else { return }
            given.removeFirst(i)
            let piece = given[0]
            change {
                $0.status = .playing
                $0.place = piece.start
            }
            tellsWords = false
            tick()
            expect()
            if given.count == 1, let p = now { _ = give(p, from: piece.end, now: false) }
        case .word(let id, let at):
            guard let piece = given.first, piece.id == id else { return }
            tellsWords = true
            stopTick()
            expect()
            change { $0.place = min(max(piece.start, piece.start + at), piece.end - 1) }
        case .finished(let id):
            guard given.first?.id == id else { return }
            given.removeFirst()
            stopTick()
            if given.isEmpty { end() } else { expect() }
        case .failed(let id):
            if given.contains(where: { $0.id == id }) { fail(.stopped) }
        }
    }

    /// Moves on by the clock within a sentence, for voices that don't say where they are.
    private func tick() {
        stopTick()
        stopTick = later(Self.step) { [weak self] in
            guard let self, let piece = given.first, !tellsWords else { return }
            change { p in
                p.place = min(max(piece.start, p.script.place(at: p.script.seconds(at: p.place) + Self.step * p.speed)), piece.end - 1)
            }
            tick()
        }
    }
}
