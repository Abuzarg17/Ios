import Foundation

// Checks for Read aloud's logic on the iPhone; run by Tests/run-listen-checks.sh.

var passed = 0, failed = 0

func check(_ what: String, _ ok: Bool, line: Int = #line) {
    if ok { passed += 1 } else { failed += 1; print("FAILED line \(line): \(what)") }
}

func same<T: Equatable>(_ what: String, _ got: T, _ want: T, line: Int = #line) {
    check("\(what): got \(got), want \(want)", got == want, line: line)
}

func near(_ what: String, _ got: Double, _ want: Double, _ by: Double, line: Int = #line) {
    check("\(what): got \(got), want \(want)", abs(got - want) <= by, line: line)
}

extension ListenScript {
    var said: [String] { sentences.map { words($0.start, $0.end) } }
}

// MARK: - Paragraphs and sentences

do {
    let page = """
    Rental agreement

    The tenant pays the rent on the first day of each month and
    keeps the flat in good order. Small repairs are the respon-
    sibility of the tenant, up to 80 pounds a year.
    1. The keys are given back at the end.
    2. The meter is read by both.
    """
    let joined = [
        "Rental agreement",
        "The tenant pays the rent on the first day of each month and keeps the flat in good order. Small repairs are the responsibility of the tenant, up to 80 pounds a year.",
        "1. The keys are given back at the end.", "2. The meter is read by both.",
    ]
    same("lines of a page", ListenScript.paragraphs(page), joined)
    same("with the line ends of Windows", ListenScript.paragraphs(page.replacingOccurrences(of: "\n", with: "\r\n")), joined)
    same("a sentence that ends before the edge", ListenScript.paragraphs("The rent is due on the first day of a month. The\ndeposit is two months.\nRepairs up to eighty pounds are done by her."),
         ["The rent is due on the first day of a month. The deposit is two months.", "Repairs up to eighty pounds are done by her."])
    let long = "This paragraph is one line of a text file, as they come from Word and from notes: much longer than any line that was broken to fit a page of paper."
    same("lines of a text file", ListenScript.paragraphs("\(long)\n\(long) Really.\nEnd"), [long, "\(long) Really.", "End"])
    same("a double name", ListenScript.paragraphs("Send your E-\nMail to the office\nbefore the end"), ["Send your E-Mail to the office before the end"])
    same("a soft hyphen", ListenScript.paragraphs("The respon\u{AD}\nsibility is\non the ten\u{AD}ant"), ["The responsibility is on the tenant"])
    same("dots and lines", ListenScript.paragraphs("Chapter one ............ 5\n\n____________\n\n•\n\n– – –"), ["Chapter one 5"])
    same("Chinese lines", ListenScript.paragraphs("我们今天去公园\n散步天气很好"), ["我们今天去公园散步天气很好"])

    let s = ListenScript(pages: ["Hello there. How are you?\n\nFine.", "Second page."])
    same("sentences", s.said, ["Hello there.", "How are you?", "Fine.", "Second page."])
    same("their pages", s.sentences.map(\.page), [0, 0, 0, 1])
    same("their paragraphs", s.sentences.map(\.paragraph), [0, 0, 1, 2])
    same("sentences of a paragraph", s.paragraphs.map(\.count), [2, 1, 1])
    same("the text", s.text, "Hello there. How are you?\nFine.\nSecond page.")
    let gaps = ListenScript(pages: ["One.", "", "Three. More."])
    same("where a page begins, or the next with words", (0...3).map(gaps.place), [0, 5, 5, 0])

    func said(_ t: String) -> [String] { ListenScript(pages: [t]).said }
    same("short forms", said("Ask Dr. Miller about No. 5 today. Then go."), ["Ask Dr. Miller about No. 5 today.", "Then go."])
    same("a number of a list", said("1. The keys are here."), ["1. The keys are here."])
    same("a German date", said("Er kommt am 3. August. Dann geht er."), ["Er kommt am 3. August.", "Dann geht er."])
    same("small letters after a full stop", said("Bring pens, paper etc. and a lamp. Now."), ["Bring pens, paper etc. and a lamp.", "Now."])
    same("numbers, addresses", said("It costs 3.50 at www.example.com today. Cheap!"), ["It costs 3.50 at www.example.com today.", "Cheap!"])
    same("quotes", said("“Really?” she asked. “Yes.” He left… Then came back."), ["“Really?”", "she asked.", "“Yes.”", "He left…", "Then came back."])
    same("Chinese", said("这是合同。双方已签字！真的？（是。）好"), ["这是合同。", "双方已签字！", "真的？", "（是。）", "好"])
    same("Hindi and Urdu", said("यह घर है। वह आया।") + said("یہ گھر ہے۔ وہ آیا۔"), ["यह घर है।", "वह आया।", "یہ گھر ہے۔", "وہ آیا۔"])
    same("Arabic", said("هل وصل؟ نعم."), ["هل وصل؟", "نعم."])

    let words = (0..<400).map { "word\($0)" }.joined(separator: " ")
    let cut = ListenScript(pages: [words])
    check("a very long sentence is cut", cut.sentences.count > 3 && cut.sentences.allSatisfy { $0.end - $0.start <= 600 })
    same("nothing of it is lost", cut.said.joined(separator: " "), words)
    let chinese = String(repeating: "汉字", count: 1000)
    same("nor of Chinese", said(chinese).joined(), chinese)
    let rare = "a" + String(repeating: "𠀀", count: 700)
    same("no character is cut in half", said(rare).joined(), rare)
    for t in ["", " \n ", "--- * ---", "…"] { same("nothing to say in “\(t)”", said(t), []) }
    let none = ListenScript(pages: [""])
    same("no words, no place", [none.word(at: 0), none.sentence(at: 0), none.place(at: 5)], [0, -1, 0])
}

// MARK: - Places and times

do {
    let s = ListenScript(pages: ["The first sentence is here. The second one follows it.\n\nA third 😀."])
    same("begins at 0", s.seconds(at: 0), 0)
    same("ends at the end", s.seconds(at: s.count), s.seconds)
    check("places and times belong together", (0...s.count).allSatisfy { s.place(at: s.seconds(at: $0)) == $0 })
    same("past the end", s.place(at: 1e6), s.count)
    near("150 words are about a minute", ListenScript(pages: [Array(repeating: "house", count: 150).joined(separator: " ")]).seconds, 60, 8)

    let w = ListenScript(pages: ["The first sentence is here. The second one."])
    same("at a word", [w.word(at: 6), w.word(at: 2), w.word(at: 27), w.word(at: w.count)], [4, 0, 28, w.count])
    same("at a sentence", [5, 27, 28, 500].map(w.sentence), [0, 1, 1, 1])
    let c = ListenScript(pages: [String(repeating: "汉字", count: 100)])
    same("at any Chinese character", c.word(at: 77), 77)
    let r = ListenScript(pages: [String(repeating: "𠀀", count: 100) + "a"])
    same("not at half of one", r.word(at: 77), 76)

    let start = Date()
    let book = ListenScript(pages: Array(repeating: String(repeating: "The tenant pays the rent on the first day of each month and\n", count: 40), count: 300))
    check("300 pages in \(Date().timeIntervalSince(start)) s", Date().timeIntervalSince(start) < 20 && book.sentences.count > 300)
}

// MARK: - Languages and voices

do {
    for (language, text) in [
        ("en", "This is the contract for the flat, and it is signed by both of you."),
        ("de", "Der Vertrag ist für die Wohnung und wird von beiden unterschrieben."),
        ("fr", "Le contrat est signé par les deux et il est valable pour une année."),
        ("es", "El contrato es para la casa y los dos lo firman con su nombre."),
        ("it", "Il contratto è per la casa e non può essere cambiato con una lettera."),
        ("pt", "O contrato é para a casa e não pode ser mudado com uma carta do dono."),
        ("nl", "Het contract is voor de woning en wordt door beide ondertekend, niet later dan de eerste."),
        ("tr", "Bu sözleşme ev için yapılmıştır ve iki taraf için de geçerlidir."),
        ("pl", "Umowa jest na mieszkanie i nie może być zmieniona przez jedną ze stron."),
        ("hu", "Ez a szerződés egy lakásról szól, és nem lehet megváltoztatni."),
        ("hi", "यह घर का अनुबंध है और दोनों ने हस्ताक्षर किए हैं।"),
        ("mr", "हा घराचा करार आहे आणि दोघांनी सही केली आहे."),
        ("ur", "یہ گھر کا معاہدہ ہے اور دونوں نے دستخط کیے ہیں۔"),
        ("ar", "هذا عقد المنزل وقد وقعه الطرفان في اليوم الأول."),
        ("fa", "این قرارداد خانه است و هر دو طرف آن را امضا کرده‌اند. گزارش پیوست."),
        ("ru", "Это договор на квартиру, и мы подписали его вместе."),
        ("uk", "Це договір на квартиру, і ми підписали його разом у її офісі."),
        ("ja", "これは家の契約書です。二人が署名しました。"),
        ("zh", "这是房子的合同，双方都已签字。"),
        ("ko", "이것은 집 계약서이며 두 사람이 서명했습니다."),
        ("el", "Αυτό είναι το συμβόλαιο του σπιτιού."),
    ] {
        same(text, ListenLanguage.of(text), language)
        same("with its accents apart: \(text)", ListenLanguage.of(text.decomposedStringWithCanonicalMapping), language)
    }
    same("numbers", ListenLanguage.of("12345 -- 99"), nil)
    same("one name tells nothing", ListenLanguage.of("Müller GmbH"), nil)
    same("a short English text isn't Hungarian", ListenLanguage.of("Now there is a text."), "en")

    typealias V = ListenVoices.Voice
    let all = [V(id: "a", language: "en-GB"), V(id: "b", language: "en-US"), V(id: "c", language: "en-US", quality: 1), V(id: "d", language: "en-US", quality: 1),
               V(id: "e", language: "de-DE"), V(id: "f", language: "nb-NO"), V(id: "g", language: "zh-TW"), V(id: "h", language: "zh-CN")]
    func best(_ language: String, _ wanted: String...) -> String? { ListenVoices(all: all, wanted: wanted).best(for: language)?.id }
    same("languages, once each", ListenVoices(all: all).languages, ["en-GB", "en-US", "de-DE", "nb-NO", "zh-TW", "zh-CN"])
    same("the user's country", best("en", "de-CH", "en-GB"), "a")
    same("the best voice, the first of equals", best("en", "de-DE"), "c")
    same("the country asked for", best("en-GB", "en-US"), "a")
    same("a country without a voice", best("en-AU"), "c")
    same("a user from elsewhere", best("de", "de-CH"), "e")
    same("another name of a language", best("no"), "f")
    same("most speakers", best("zh"), "h")
    same("no voice", best("ur"), nil)
    near("normal speed", ListenVoices.rate(1), 0.5, 0)
    near("twice", ListenVoices.rate(2), 0.67, 0.01)
    near("slower", ListenVoices.rate(0.75), 0.22, 0.01)
    near("as slow as it can", ListenVoices.rate(0.5), 0, 0)
}

// MARK: - The player

/// The phone, played by hand: a voice that says nothing, its sound, and a clock.
@MainActor
final class Stage {
    final class Voice: ListenVoice {
        let stage: Stage
        var heard: (ListenHeard) -> Void = { _ in }
        /// What it still has to say; the first is being said.
        var waiting: [(piece: Int, text: String)] = []
        var used = ""

        init(_ stage: Stage) { self.stage = stage }

        var languages: [String] { stage.languages }
        func open(_ heard: @escaping @MainActor (ListenHeard) -> Void) {
            self.heard = heard
            if stage.quick { heard(.ready) }
        }
        func use(_ language: String, speed: Double) -> String? {
            used = "\(language) \(speed)"
            return languages.contains(language) ? language : languages.first { ListenVoices.code($0) == ListenVoices.code(language) }
        }
        func say(_ piece: Int, _ text: String, now: Bool) {
            if now { waiting = [] }
            waiting.append((piece, text))
            stage.said.append(text)
            if now, stage.quick { heard(.started(piece)) }
        }
        func hush() { waiting = [] }
    }

    final class Sound: ListenSound {
        var free = true, taken = false
        func take() -> Bool {
            if free { taken = true }
            return free
        }
        func leave() { taken = false }
    }

    var languages = ["en-GB", "en-US", "de-DE"]
    /// It is ready, and begins to speak, at once.
    var quick = true
    var said: [String] = []
    var voices: [Voice] = []
    let sound = Sound()
    private var time = 0.0
    private var timers: [Int: (at: Double, what: @MainActor () -> Void)] = [:]
    private var count = 0
    private(set) var player: ListenPlayer!
    let defaults: UserDefaults

    init() {
        defaults = UserDefaults(suiteName: "listen-checks")!
        defaults.removePersistentDomain(forName: "listen-checks")
        player = ListenPlayer(voice: { [unowned self] in
            voices.append(Voice(self))
            return voices.last!
        }, sound: sound, later: { [unowned self] seconds, what in
            count += 1
            let id = count
            timers[id] = (time + seconds, what)
            return { [unowned self] in timers[id] = nil }
        }, defaults: defaults)
    }

    var voice: Voice { voices.last! }
    var now: ListenPlaying { player.now! }
    var timersLeft: Int { timers.count }

    func wait(_ seconds: Double) {
        let end = time + seconds
        while let next = timers.min(by: { $0.value.at < $1.value.at }), next.value.at <= end {
            time = next.value.at
            timers[next.key] = nil
            next.value.what()
        }
        time = end
    }

    func word(_ at: Int) { voice.heard(.word(voice.waiting[0].piece, at: at)) }

    /// The sentence is over, and the next begins.
    func next() {
        voice.heard(.finished(voice.waiting.removeFirst().piece))
        if let n = voice.waiting.first { voice.heard(.started(n.piece)) }
    }

    func play(_ script: ListenScript, _ language: String = "en") {
        player.load("Contract", script, language: language)
        player.play()
    }
}

let script = ListenScript(pages: ["The first sentence is here. The second one follows.\n\nA third."])

do {
    do {
        let s = Stage()
        s.play(script)
        same("it reads", s.now.status, .playing)
        same("with the voice of a country", s.now.spoken, "en-GB")
        same("the next one waits already", s.voice.waiting.map(\.text), ["The first sentence is here.", "The second one follows."])
        s.word(4)
        same("at a word", s.now.place, 4)
        s.next()
        same("at the next sentence", s.now.place, 28)
        s.next()
        s.next()
        same("all of it", s.said, ["The first sentence is here.", "The second one follows.", "A third."])
        same("the end", s.now.status, .ended)
        same("all its time", s.now.elapsed, s.now.total)
        check("the sound is free again", !s.sound.taken)
        same("no clock is left", s.timersLeft, 0)
        s.player.play()
        same("again from the beginning", s.now.place, 0)
        same("and it reads", s.now.status, .playing)
    }
    do {
        let s = Stage()
        s.quick = false
        s.play(script)
        same("waits for the voice", s.now.status, .preparing)
        s.player.extend(ListenScript(pages: [script.text, "Another page."]))
        same("nothing is said to a voice that isn't there yet", s.said, [])
        same("still waiting", s.now.status, .preparing)
        s.voice.heard(.ready)
        same("until it speaks", s.now.status, .preparing)
        s.voice.heard(.started(s.voice.waiting[0].piece))
        same("then it reads", s.now.status, .playing)
        same("its languages", s.player.languages.count, 3)
        for _ in 0..<4 { s.next() }
        same("the new page, too", s.said.last, "Another page.")
        same("to the end", s.now.status, .ended)
    }
    do {
        let s = Stage()
        s.quick = false
        s.play(script)
        s.player.pause()
        s.wait(90)
        same("nobody waits for the voice", s.now.problem, nil)
        s.player.play()
        s.wait(90)
        same("a voice that never comes", s.now.problem, .stopped)
        same("doesn't read", s.now.status, .paused)
        let old = s.voice
        s.player.play()
        old.heard(.ready)
        same("the old one is forgotten", s.said, [])
        same("a new one was asked", s.voices.count, 2)
    }
    do {
        let s = Stage()
        s.play(script)
        s.word(10)
        s.player.pause()
        same("paused", s.now.status, .paused)
        check("silent", s.voice.waiting.isEmpty)
        s.wait(500)
        same("and nothing is missed", s.now.problem, nil)
        s.player.play()
        same("on at the word", s.voice.waiting[0].text, "sentence is here.")
        same("where it was", s.now.place, 10)
        s.word(9)
        same("words of the rest", s.now.place, 19)
    }
    do {
        let s = Stage()
        s.play(script)
        s.wait(1)
        near("by the clock", s.now.elapsed, 1, 0.2)
        s.player.pause()
        s.player.play()
        check("on at a whole word: \(s.voice.waiting[0].text)", " ".utf16.first == script.text.utf16[script.text.utf16.index(script.text.utf16.startIndex, offsetBy: s.now.place - 1)])
        s.wait(50)
        same("not beyond the sentence", s.now.place, 26)
        s.next()
        same("the next one", s.now.place, 28)
        s.wait(90)
        same("a voice that falls silent", s.now.problem, .stopped)
        s.player.play()
        for _ in 0..<2 {
            s.wait(50)
            s.next()
        }
        same("a slow one isn't stopped", s.now.problem, nil)
    }
    do {
        let s = Stage()
        s.play(script)
        s.player.seek(35)
        same("to a word", s.voice.waiting[0].text, "second one follows.")
        s.player.pause()
        s.player.seek(5)
        same("paused stays paused", s.now.status, .paused)
        same("at the word", s.now.place, 4)
        s.player.skip(-10)
        same("not before the beginning", s.now.place, 0)
        s.player.skip(10)
        same("past the end", s.now.status, .ended)
        s.player.seek(seconds: 0.5)
        same("after the end it reads on from there", s.now.status, .playing)
        same("from the word", s.now.place, 4)
        let jumps = s.now.jumps
        s.next()
        same("reading on isn't a jump", s.now.jumps, jumps)
    }
    do {
        let s = Stage()
        let long = ListenScript(pages: [Array(repeating: "house", count: 500).joined(separator: " ")])
        for speed in ListenPlayer.speeds {
            s.player.load("Long", long, language: "en")
            s.player.setSpeed(speed)
            s.player.skip(10)
            near("ten seconds at \(speed)", s.now.elapsed, 10, 0.8)
            near("all of it at \(speed)", s.now.total, long.seconds / speed, 0.01)
        }
    }
    do {
        let s = Stage()
        s.play(script)
        s.word(10)
        s.player.setSpeed(1.5)
        same("faster", s.voice.used, "en 1.5")
        same("on at the word", s.voice.waiting[0].text, "sentence is here.")
        s.player.setLanguage("de-DE")
        same("another language", s.voice.used, "de-DE 1.5")
        s.player.pause()
        s.player.setLanguage("en-US")
        check("chosen while it is paused: it shows, and stays silent", s.now.spoken == "en-US" && s.now.status == .paused && s.voice.waiting.isEmpty)
        s.player.load("Other", script, language: "en")
        same("the speed is remembered", s.now.speed, 1.5)
        s.defaults.set(7, forKey: "listen.speed")
        s.player.load("Other", script, language: "en")
        same("but no nonsense", s.now.speed, 1)
    }
    do {
        let s = Stage()
        s.languages = ["de-DE"]
        s.play(script)
        same("no voice", s.now.problem, .noVoice)
        same("doesn't read", s.now.status, .paused)
        check("the sound is free", !s.sound.taken)
        same("another one can still be chosen", s.player.languages, ["de-DE"])
        s.languages = ["en-US"]
        s.player.play()
        same("a new voice was asked", s.voices.count, 2)
        same("reads", s.now.status, .playing)
        same("no problem any more", s.now.problem, nil)
        s.voice.heard(.failed(s.voice.waiting[0].piece))
        same("it broke off", s.now.problem, .stopped)
        s.player.play()
        s.voice.heard(.failed(1))
        same("what an old piece says doesn't matter", s.now.status, .playing)
        s.player.soundLost()
        same("the phone's sound began anew", s.now.problem, .stopped)
        s.player.dismissProblem()
        same("read", s.now.problem, nil)
    }
    do {
        let s = Stage()
        s.play(script)
        s.player.interrupted()
        same("a call pauses it", s.now.status, .paused)
        s.player.interruptionEnded(goOn: true)
        same("then it goes on", s.now.status, .playing)
        s.player.interrupted()
        s.player.interruptionEnded(goOn: false)
        same("unless the phone says no", s.now.status, .paused)
        s.player.interruptionEnded(goOn: true)
        same("once is enough", s.now.status, .paused)
        s.player.play()
        s.player.pause()
        s.player.interrupted()
        s.player.interruptionEnded(goOn: true)
        same("what the user paused stays paused", s.now.status, .paused)
        s.sound.free = false
        s.player.play()
        same("the sound is taken", s.now.problem, .soundInUse)
        same("no reading", s.now.status, .paused)
        s.sound.free = true
        s.player.play()
        same("free again", s.now.status, .playing)
        s.player.interrupted()
        s.player.load("Other", script, language: "en")
        s.player.interruptionEnded(goOn: true)
        same("another document doesn't begin by itself", s.now.status, .paused)
    }
    do {
        let s = Stage()
        s.play(script)
        s.player.unplugged()
        same("headphones out", s.now.status, .paused)
        s.player.play()
        s.player.interrupted()
        s.player.unplugged()
        s.player.interruptionEnded(goOn: true)
        same("headphones out during a call", s.now.status, .paused)
        s.player.play()
        same("the user starts it again", s.now.status, .playing)
    }
    do {
        let s = Stage()
        s.play(script)
        s.word(10)
        s.player.extend(ListenScript(pages: [script.text, "Another page."]))
        same("more text, where it is", s.voice.waiting[0].text, "sentence is here.")
        for _ in 0..<4 { s.next() }
        same("the new page", s.said.last, "Another page.")
        same("the end", s.now.status, .ended)
        s.player.extend(ListenScript(pages: [script.text, "Another page.", "And one more."]))
        same("after the end it goes on with the new page", s.voice.waiting[0].text, "And one more.")
        var told = 0
        s.player.onChange = { if $0 == nil { told += 1 } }
        let v = s.voice
        s.player.close()
        check("closed", s.player.now == nil && told == 1 && v.waiting.isEmpty && !s.sound.taken)
        same("no clock is left", s.timersLeft, 0)
        s.player.play()
        s.player.seek(3)
        s.player.skip(10)
        s.player.close()
        check("nothing happens without a document", s.player.now == nil && told == 1)
        s.play(ListenScript(pages: [""]))
        same("nothing to say", s.now.status, .paused)
        s.player.seek(3)
        s.player.skip(-10)
    }
}

// MARK: - The model

final class ListenPhoneVoice: ListenVoice {
    private var heard: (ListenHeard) -> Void = { _ in }
    let languages = ["en-GB"]
    func open(_ heard: @escaping @MainActor (ListenHeard) -> Void) {
        self.heard = heard
        heard(.ready)
    }
    func use(_ language: String, speed: Double) -> String? { "en-GB" }
    func say(_ piece: Int, _ text: String, now: Bool) { if now { heard(.started(piece)) } }
    func hush() {}
}

typealias ListenDemoVoice = ListenPhoneVoice

@MainActor
final class ListenPhoneSound: ListenSound {
    weak var player: ListenPlayer?
    func take() -> Bool { true }
    func leave() {}
}

@MainActor
final class ListenLockScreen {
    static var title: String?
    func show(_ playing: ListenPlaying?, for player: ListenPlayer) { Self.title = playing?.title }
}

/// Enough to tell texts apart.
enum SHA256 { static func hash(data: Data) -> [UInt8] { Array(data) } }

do {
    let model = ListenModel(), library = Library.shared
    defer { try? FileManager.default.removeItem(at: ToolFolder.root) }
    func file(_ name: String, _ text: String) throws -> URL {
        let file = ToolFolder.new().appendingPathComponent(name)
        try Data(text.utf8).write(to: file)
        return file
    }
    let book = try file("Book.pdf", (1...40).map { $0 == 13 ? "" : "This is page \($0) of the book." }.joined(separator: "\n"))
    var page: Int? { model.now?.sentence.map { $0.page + 1 } }

    model.open(ToolFile(url: book))
    await Phone.rest()
    check("from the beginning, ten pages", page == 1 && model.reading?.pages.count == 10 && model.reading?.more == true)
    model.open(ToolFile(url: book), at: 12)
    await Phone.rest()
    check("from the page in view on, which is empty, and ten more", page == 14 && model.reading?.pages.count == 22)
    model.read(from: 0)
    model.readAll()
    await Phone.rest()
    check("the rest comes behind it, and it goes on where it is", page == 1 && model.reading?.pages.count == 40)
    model.open(ToolFile(url: book), at: 39)
    await Phone.rest()
    check("the last page", page == 40 && model.reading?.more == false)

    Phone.passwords["Book.pdf"] = "open"
    model.open(ToolFile(url: book), at: 4)
    await Phone.rest()
    check("asks for the password", model.locked != nil && model.reading == nil)
    model.unlock("open")
    await Phone.rest()
    check("then the page that was in view", page == 5)
    same("no name on the Lock Screen", ListenLockScreen.title, "PrintJet")

    // Left while it is being opened.
    model.open(ToolFile(url: try file("Letter.txt", "Dear all.")))
    model.close()
    await Phone.rest()
    check("nothing begins afterwards", model.reading == nil && model.now == nil && ListenLockScreen.title == nil)

    guard let doc = try library.change({ try $0.add([NewDoc(file("Letter.txt", "Dear all. Goodbye."))]) }).first else { fatalError("not saved") }
    model.open(ToolFile(doc))
    await Phone.rest()
    same("its name on the Lock Screen", ListenLockScreen.title, "Letter")
    try library.change { _ = try $0.update(doc.id) { $0.lock = ItemLock(pin: "1", face: false) } }
    model.player.skip(1)
    same("not once it has a PIN", ListenLockScreen.title, "PrintJet")
    model.close()
}

do {
    let answer = """
    ## The agreement in short

    A flat is let, for **living** only.
    ---
    - **Rent:** 740 a month
    2. Notice: three months

    | What | How much |
    |---|:--:|
    | Rent | 740 |
    | Deposit | |

    A | B, 2 * 3 and `code`.
    """
    same("a summary without its signs", ListenSummary.words(answer), ["The agreement in short", "A flat is let, for living only.", "Rent: 740 a month", "2. Notice: three months", "What, How much", "Rent, 740", "Deposit", "A | B, 2 * 3 and code."].joined(separator: "\n\n"))
    same("plain sentences stay", ListenSummary.words("Two rooms are let.\nThe rent is 740.\n\nNotice is three months."), "Two rooms are let.\n\nThe rent is 740.\n\nNotice is three months.")
    same("nothing", ListenSummary.words("---\n\n**"), "")
}

print("\(passed) passed, \(failed) failed")
exit(failed == 0 ? 0 : 1)
