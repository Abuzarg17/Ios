import Foundation

/// Languages whose letters can be looked for on one page together; English goes with all of them.
enum TextScript: Hashable {
    case any, latin, chinese, japanese, korean, hindi, cyrillic, arabic, hebrew, thai
    /// By its four letters, such as "Grek".
    case other(String)

    init(_ iso: String) {
        self = switch iso {
        case "Latn": .latin
        case "Hans", "Hant": .chinese
        case "Jpan": .japanese
        case "Kore": .korean
        case "Deva": .hindi
        case "Cyrl": .cyrillic
        case "Arab": .arabic
        case "Hebr": .hebrew
        case "Thai": .thai
        default: .other(iso)
        }
    }

    fileprivate var label: String? {
        switch self {
        case .any, .other: nil
        case .latin: "languages in Latin letters"
        case .chinese: "Chinese"
        case .japanese: "Japanese"
        case .korean: "Korean"
        case .hindi: "Hindi"
        case .cyrillic: "Russian and Ukrainian"
        case .arabic: "Arabic"
        case .hebrew: "Hebrew"
        case .thai: "Thai"
        }
    }
}

/// A language that text can be read in, by its own name and in English where that is another.
struct TextLanguage: Hashable, Identifiable {
    var code: String
    var label: String
    var english = ""
    var script: TextScript
    /// What the iPhone's own reader calls it; nil if it can't read it: then only the AI can.
    var phone: String?

    var id: String { code }
    /// In a sentence for the user or for the AI.
    var inEnglish: String { english.isEmpty ? label : english }
    var needsAI: Bool { self != Self.detect && phone == nil }

    static let detect = TextLanguage(code: "", label: "Detect language", script: .any)

    /// Those that PrintJet offers, in this order, if the iPhone or the AI reads them.
    private static let known: [TextLanguage] = [
        TextLanguage(code: "en", label: "English", script: .any),
        TextLanguage(code: "de", label: "Deutsch", english: "German", script: .latin),
        TextLanguage(code: "fr", label: "Français", english: "French", script: .latin),
        TextLanguage(code: "hi", label: "हिन्दी", english: "Hindi", script: .hindi),
        TextLanguage(code: "zh-Hans", label: "简体中文", english: "Chinese, simplified", script: .chinese),
        TextLanguage(code: "zh-Hant", label: "繁體中文", english: "Chinese, traditional", script: .chinese),
        TextLanguage(code: "pt", label: "Português", english: "Portuguese", script: .latin),
        TextLanguage(code: "ar", label: "العربية", english: "Arabic", script: .arabic),
        TextLanguage(code: "id", label: "Bahasa Indonesia", english: "Indonesian", script: .latin),
        TextLanguage(code: "nl", label: "Nederlands", english: "Dutch", script: .latin),
        TextLanguage(code: "af", label: "Afrikaans", script: .latin),
        TextLanguage(code: "th", label: "ไทย", english: "Thai", script: .thai),
        TextLanguage(code: "ms", label: "Bahasa Melayu", english: "Malay", script: .latin),
        TextLanguage(code: "ko", label: "한국어", english: "Korean", script: .korean),
        TextLanguage(code: "sv", label: "Svenska", english: "Swedish", script: .latin),
        TextLanguage(code: "he", label: "עברית", english: "Hebrew", script: .hebrew),
        TextLanguage(code: "tr", label: "Türkçe", english: "Turkish", script: .latin),
        TextLanguage(code: "es", label: "Español", english: "Spanish", script: .latin),
        TextLanguage(code: "uk", label: "Українська", english: "Ukrainian", script: .cyrillic),
        TextLanguage(code: "it", label: "Italiano", english: "Italian", script: .latin),
        TextLanguage(code: "ru", label: "Русский", english: "Russian", script: .cyrillic),
        TextLanguage(code: "no", label: "Norsk", english: "Norwegian", script: .latin),
        TextLanguage(code: "ja", label: "日本語", english: "Japanese", script: .japanese),
        TextLanguage(code: "vi", label: "Tiếng Việt", english: "Vietnamese", script: .latin),
        TextLanguage(code: "yue-Hans", label: "粤语", english: "Cantonese, simplified", script: .chinese),
        TextLanguage(code: "yue-Hant", label: "粵語", english: "Cantonese, traditional", script: .chinese),
    ]

    /**
     What to offer where the iPhone's reader knows [phone] ("de-DE", "zh-Hans"): "Detect language",
     all that it reads, and what only the AI can read, if there is an [ai]. A language that the
     reader learns in a later iOS comes by itself.
     */
    static func offered(phone: [String], ai: Bool) -> [TextLanguage] {
        var codes: [String: String] = [:], extra: [TextLanguage] = []
        for code in phone {
            let short = short(code)
            // Two of one language, such as two sorts of Norwegian, are one here.
            guard codes[short] == nil else { continue }
            codes[short] = code
            if !known.contains(where: { $0.code == short }) { extra.append(other(short, code)) }
        }
        return [detect] + (known + extra).compactMap { language in
            var language = language
            language.phone = codes[language.code]
            return language.phone != nil || ai ? language : nil
        }
    }

    /// "de" for "de-DE"; Chinese keeps its writing, "zh-Hans".
    private static func short(_ code: String) -> String {
        let parts = code.split(whereSeparator: { "-_".contains($0) }).map(String.init), first = parts.first ?? code
        // Najdi, a sort of Arabic, and the two written forms of Norwegian.
        let language = ["ars": "ar", "nb": "no", "nn": "no", "iw": "he", "in": "id"][first] ?? first
        guard ["zh", "yue"].contains(language) else { return language }
        return language + (parts.contains("Hant") || parts.contains("TW") || parts.contains("HK") ? "-Hant" : "-Hans")
    }

    private static func other(_ short: String, _ code: String) -> TextLanguage {
        let own = Locale(identifier: short).localizedString(forLanguageCode: short) ?? code
        let english = Locale(identifier: "en").localizedString(forLanguageCode: short) ?? ""
        let script = Locale.Language(identifier: Locale.Language(identifier: code).maximalIdentifier).script?.identifier ?? "Latn"
        return TextLanguage(code: short, label: own.prefix(1).uppercased() + own.dropFirst(), english: english == own ? "" : english, script: TextScript(script), phone: code)
    }
}

/// The languages ticked: one choice for the whole app, remembered. Never empty.
struct TextLanguages: Equatable {
    var chosen: Set<TextLanguage> = [.detect]

    var needsAI: Bool { chosen.contains(where: \.needsAI) }

    /// Those that only the AI reads, for a sentence: "Arabic and Hebrew".
    var onlyAI: String { ordered(first: "").filter(\.needsAI).map(\.inEnglish).formatted(.list(type: .and).locale(Locale(identifier: "en_GB"))) }

    /// What the iPhone's reader is to look for, the most special first; empty: it finds the language out.
    func phone(first own: String? = Locale.current.language.languageCode?.identifier) -> [String] {
        let all = ordered(first: own)
        return (all.filter { $0.script != .any && $0.script != .latin } + all.filter { $0.script == .any || $0.script == .latin }).compactMap(\.phone)
    }

    /// The phone's own language first, then in the order of the list.
    func ordered(first own: String? = Locale.current.language.languageCode?.identifier, in list: [TextLanguage] = TextLanguage.offered(phone: [], ai: true)) -> [TextLanguage] {
        let places = Dictionary(list.enumerated().map { ($1.code, $0) }, uniquingKeysWith: { a, _ in a })
        func place(_ l: TextLanguage) -> (Int, Int, String) { (l != .detect && l.code.split(separator: "-").first.map(String.init) == own ? 0 : 1, places[l.code] ?? .max, l.code) }
        return chosen.sorted { place($0) < place($1) }
    }

    /// "English", or "English +2".
    func label(first own: String? = Locale.current.language.languageCode?.identifier) -> String {
        let all = ordered(first: own)
        return (all.first ?? .detect).label + (all.count > 1 ? " +\(all.count - 1)" : "")
    }

    /// The choice after a tap on [language], and what to tell the user about it, if anything.
    func ticking(_ language: TextLanguage) -> (TextLanguages, String?) {
        if chosen.contains(language) { return chosen.count == 1 ? (self, "Choose at least one language.") : (TextLanguages(chosen: chosen.subtracting([language])), nil) }
        let stay: Set<TextLanguage> = if language == .detect { [] } else if language.script == .any { chosen.subtracting([.detect]) } else { chosen.filter { $0 != .detect && ($0.script == .any || $0.script == language.script) } }
        let gone = chosen.subtracting(stay)
        let note: String? = if gone.isEmpty { nil } else if gone == [.detect] { "“\(TextLanguage.detect.label)” was taken off." } else if language == .detect { "The other languages were taken off." }
            else if language.script == .latin { "These languages can’t be read together. The others were taken off." } else { "Only English goes with \(language.script.label ?? language.inEnglish). The others were taken off." }
        return (TextLanguages(chosen: stay.union([language])), note)
    }

    /// As it is kept, and back: what isn't offered any more is left out.
    var kept: String { chosen.map(\.code).sorted().joined(separator: ",") }

    init(chosen: Set<TextLanguage> = [.detect]) { self.chosen = chosen }

    init(kept: String?, offered: [TextLanguage]) {
        let codes = Set((kept ?? "").split(separator: ",", omittingEmptySubsequences: false).map(String.init)), found = Set(offered.filter { codes.contains($0.code) })
        chosen = found.isEmpty ? [.detect] : found
    }
}
