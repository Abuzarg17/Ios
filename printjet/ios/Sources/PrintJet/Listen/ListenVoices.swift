import Foundation

/// Which of the phone's voices reads a language.
struct ListenVoices {
    struct Voice: Equatable {
        var id: String
        /// "en-GB"
        var language: String
        /// The higher, the better it sounds.
        var quality = 0
    }

    /// The best ones that are on the phone, in the phone's own order.
    var all: [Voice]
    /// The languages of the phone's user, the most wanted first: "en-GB", "de-CH".
    var wanted: [String] = []

    /// Each language there is a voice for, once.
    var languages: [String] {
        var seen: Set<String> = []
        return all.map(\.language).filter { seen.insert($0).inserted }
    }

    /// "en" of "en-GB". Some languages have more than one short name.
    static func code(_ language: String) -> String {
        let code = language.split(whereSeparator: { $0 == "-" || $0 == "_" }).first.map { $0.lowercased() } ?? ""
        return ["no": "nb", "iw": "he", "in": "id", "cmn": "zh"][code] ?? code
    }

    /// The best voice for [language]. Without a country in it that of the user is taken, else the one with most speakers.
    func best(for language: String) -> Voice? {
        let fitting = all.filter { Self.code($0.language) == Self.code(language) }
        let countries = [language] + wanted.filter { Self.code($0) == Self.code(language) } + [Self.usual[Self.code(language)]].compactMap { $0 }
        let there = countries.lazy.map { c in fitting.filter { $0.language == c } }.first { !$0.isEmpty } ?? fitting
        // The first of equals: the one the phone uses itself.
        return there.max { $0.quality < $1.quality }
    }

    private static let usual = ["en": "en-US", "es": "es-ES", "fr": "fr-FR", "pt": "pt-BR", "zh": "zh-CN", "nl": "nl-NL", "de": "de-DE", "ar": "ar-001"]

    /**
     The number Apple's voices want for a [speed], 1 being normal. It isn't a factor: 0.5 is
     normal, 1 nearly four times as fast, and 0 still more than half as fast. So 0.5× is really
     about 0.56×.
     */
    static func rate(_ speed: Double) -> Double { speed >= 1 ? min(1, 0.5 + (speed - 1) / 6) : max(0, (speed - 0.56) / 0.88) }
}
