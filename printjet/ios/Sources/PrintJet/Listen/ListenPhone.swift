import AVFoundation
import MediaPlayer

/// The iPhone's own voices. They need no internet, and the text stays on the phone.
@MainActor
final class ListenPhoneVoice: NSObject, ListenVoice, AVSpeechSynthesizerDelegate {
    private let speaker = AVSpeechSynthesizer()
    private var voices = ListenVoices(all: [])
    private var voice: AVSpeechSynthesisVoice?
    /// What [voice] was chosen for.
    private var chosen: String?
    private var rate = AVSpeechUtteranceDefaultSpeechRate
    private var heard: @MainActor (ListenHeard) -> Void = { _ in }
    /// What was given and isn't over yet.
    private var given: [(utterance: AVSpeechUtterance, piece: Int)] = []
    /// It was told to be silent and hasn't said yet that it is. What it is given before that can get lost.
    private var stopping: Task<Void, Never>?

    var languages: [String] { voices.languages }

    func open(_ heard: @escaping @MainActor (ListenHeard) -> Void) {
        self.heard = heard
        speaker.delegate = self
        // There can be hundreds, and to list them takes a moment.
        Task {
            let all = await Task.detached(priority: .userInitiated) {
                AVSpeechSynthesisVoice.speechVoices().filter { !$0.voiceTraits.contains(.isNoveltyVoice) }.map { ListenVoices.Voice(id: $0.identifier, language: $0.language, quality: Self.quality($0)) }
            }.value
            voices = ListenVoices(all: all, wanted: [AVSpeechSynthesisVoice.currentLanguageCode()] + Locale.preferredLanguages)
            heard(.ready)
        }
    }

    /// The old voices that sound like a machine come last.
    nonisolated private static func quality(_ voice: AVSpeechSynthesisVoice) -> Int {
        ["com.apple.eloquence.", "com.apple.speech.synthesis.voice."].contains { voice.identifier.hasPrefix($0) } ? 0 : voice.quality.rawValue
    }

    func use(_ language: String, speed: Double) -> String? {
        rate = Float(ListenVoices.rate(speed))
        if language != chosen {
            guard let best = voices.best(for: language) else { return nil }
            // The one the iPhone takes by itself, unless there is a better one.
            let usual = AVSpeechSynthesisVoice(language: best.language)
            voice = usual.map(Self.quality) ?? 0 >= best.quality ? usual : AVSpeechSynthesisVoice(identifier: best.id)
            chosen = voice == nil ? nil : language
        }
        return voice?.language
    }

    func say(_ piece: Int, _ text: String, now: Bool) {
        if now { hush() }
        let utterance = AVSpeechUtterance(string: text)
        utterance.voice = voice
        utterance.rate = rate
        given.append((utterance, piece))
        if stopping == nil { speaker.speak(utterance) }
    }

    func hush() {
        given = []
        guard stopping == nil, speaker.stopSpeaking(at: .immediate) else { return }
        // In case it never says that it is silent.
        stopping = Task { [weak self] in
            try? await Task.sleep(for: .seconds(0.5))
            if !Task.isCancelled { self?.stopped() }
        }
    }

    private func stopped() {
        guard let waiting = stopping else { return }
        waiting.cancel()
        stopping = nil
        given.forEach { speaker.speak($0.utterance) }
    }

    /// The delegate is called on whatever thread it likes.
    nonisolated private func tell(_ utterance: AVSpeechUtterance, _ what: @escaping (Int) -> ListenHeard) {
        nonisolated(unsafe) let said = utterance   // only compared
        DispatchQueue.main.async {
            MainActor.assumeIsolated {
                if let piece = self.given.first(where: { $0.utterance === said })?.piece { self.heard(what(piece)) }
            }
        }
    }

    nonisolated func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didStart utterance: AVSpeechUtterance) { tell(utterance) { .started($0) } }
    nonisolated func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didFinish utterance: AVSpeechUtterance) { tell(utterance) { .finished($0) } }
    nonisolated func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, willSpeakRangeOfSpeechString characterRange: NSRange, utterance: AVSpeechUtterance) {
        tell(utterance) { .word($0, at: characterRange.location) }
    }

    /// When we stop it the piece is forgotten by then: otherwise this is the phone.
    nonisolated func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didCancel utterance: AVSpeechUtterance) {
        tell(utterance) { .failed($0) }
        DispatchQueue.main.async { MainActor.assumeIsolated { self.stopped() } }
    }
}

/// The phone's loudspeaker or headphones. Calls, other apps and headphones pulled out are told to [player].
@MainActor
final class ListenPhoneSound: ListenSound {
    weak var player: ListenPlayer?
    private var watching: [any NSObjectProtocol] = []
    /// One after the other, or the end of one document could silence the next. Giving the sound back can take a while.
    private let line = DispatchQueue(label: "app.printjet.listen.sound", qos: .userInitiated)
    private var leaving: DispatchWorkItem?

    func take() -> Bool {
        watch()
        leaving?.cancel()
        return line.sync {
            do {
                // Spoken: the directions of a map pause it instead of talking over it.
                try AVAudioSession.sharedInstance().setCategory(.playback, mode: .spokenAudio)
                try AVAudioSession.sharedInstance().setActive(true)
                return true
            } catch { return false }
        }
    }

    func leave() {
        if watching.isEmpty { return }
        watching.forEach { NotificationCenter.default.removeObserver($0) }
        watching = []
        // Music that was playing before may go on. In a moment: the voice has to be silent by then, and between a text and its summary the music would only blip.
        let work = DispatchWorkItem { @Sendable in try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation) }
        leaving = work
        line.asyncAfter(deadline: .now() + 0.3, execute: work)
    }

    private func watch() {
        guard watching.isEmpty else { return }
        func on(_ name: Notification.Name, _ what: @escaping @MainActor (ListenPlayer, (String) -> UInt) -> Void) {
            watching.append(NotificationCenter.default.addObserver(forName: name, object: nil, queue: .main) { [weak self] note in
                MainActor.assumeIsolated {
                    if let player = self?.player { what(player) { note.userInfo?[$0] as? UInt ?? 0 } }
                }
            })
        }
        on(AVAudioSession.interruptionNotification) { player, info in
            if info(AVAudioSessionInterruptionTypeKey) == AVAudioSession.InterruptionType.began.rawValue { player.interrupted() } else {
                player.interruptionEnded(goOn: AVAudioSession.InterruptionOptions(rawValue: info(AVAudioSessionInterruptionOptionKey)).contains(.shouldResume))
            }
        }
        on(AVAudioSession.routeChangeNotification) { player, info in
            if info(AVAudioSessionRouteChangeReasonKey) == AVAudioSession.RouteChangeReason.oldDeviceUnavailable.rawValue { player.unplugged() }
        }
        on(AVAudioSession.mediaServicesWereResetNotification) { player, _ in player.soundLost() }
    }
}

/// What is read, with its buttons, on the Lock Screen, in Control Centre and for the buttons of headphones.
@MainActor
final class ListenLockScreen {
    /// What the iPhone was told last: it moves its clock by itself.
    private struct Shown: Equatable {
        var title: String
        var isOn: Bool
        var jumps: Int
        var sentence: Int?
        var total: Double
    }

    private var shown: Shown?
    private var buttons: [(command: MPRemoteCommand, target: Any)] = []

    /// Shows [playing], or nothing any more.
    func show(_ playing: ListenPlaying?, for player: ListenPlayer) {
        guard let playing else {
            guard shown != nil else { return }
            shown = nil
            buttons.forEach { $0.command.removeTarget($0.target) }
            buttons = []
            MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
            return
        }
        let new = Shown(title: playing.title, isOn: playing.isOn, jumps: playing.jumps, sentence: playing.sentence?.start, total: playing.total)
        if new == shown { return }
        shown = new
        if buttons.isEmpty { connect(player) }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = [
            MPMediaItemPropertyTitle: playing.title,
            MPMediaItemPropertyPlaybackDuration: playing.total,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: playing.elapsed,
            MPNowPlayingInfoPropertyPlaybackRate: playing.isOn ? 1.0 : 0.0,
            MPNowPlayingInfoPropertyMediaType: MPNowPlayingInfoMediaType.audio.rawValue,
        ]
    }

    private func connect(_ player: ListenPlayer) {
        func on(_ command: MPRemoteCommand, _ what: @escaping @MainActor (ListenPlayer, MPRemoteCommandEvent) -> Void) {
            command.isEnabled = true
            buttons.append((command, command.addTarget { [weak player] event in
                DispatchQueue.main.async { MainActor.assumeIsolated { if let player { what(player, event) } } }
                return .success
            }))
        }
        let all = MPRemoteCommandCenter.shared()
        on(all.playCommand) { player, _ in player.play() }
        on(all.pauseCommand) { player, _ in player.pause() }
        on(all.stopCommand) { player, _ in player.pause() }
        on(all.togglePlayPauseCommand) { player, _ in if player.now?.isOn == true { player.pause() } else { player.play() } }
        all.skipBackwardCommand.preferredIntervals = [10]
        all.skipForwardCommand.preferredIntervals = [10]
        on(all.skipBackwardCommand) { player, _ in player.skip(-10) }
        on(all.skipForwardCommand) { player, _ in player.skip(10) }
        on(all.changePlaybackPositionCommand) { player, event in
            if let to = event as? MPChangePlaybackPositionCommandEvent { player.seek(seconds: to.positionTime) }
        }
    }
}

/// For the sample screens: it says nothing, and stays at the same word.
@MainActor
final class ListenDemoVoice: ListenVoice {
    private var heard: @MainActor (ListenHeard) -> Void = { _ in }
    let languages = ["de-DE", "en-GB", "en-US", "fr-FR", "hi-IN", "it-IT", "tr-TR"]

    func open(_ heard: @escaping @MainActor (ListenHeard) -> Void) {
        self.heard = heard
        heard(.ready)
    }

    func use(_ language: String, speed: Double) -> String? { ListenVoices(all: languages.map { ListenVoices.Voice(id: $0, language: $0) }, wanted: ["en-GB"]).best(for: language)?.language }
    func say(_ piece: Int, _ text: String, now: Bool) { if now { heard(.started(piece)) } }
    func hush() {}
}
