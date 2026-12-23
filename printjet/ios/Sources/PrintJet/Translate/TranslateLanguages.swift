import Foundation

/// A language to translate into: its BCP 47 [code], its [name] in English and its [own] name.
struct TranslateLanguage: Hashable, Identifiable {
    var code: String
    var name: String
    var own: String
    var id: String { code }

    /// Written from right to left.
    var isRightToLeft: Bool { ["ar", "he", "fa", "ur", "ps", "sd", "ug", "yi"].contains(code) }
}

/// Kept as its code; one that a later version knows and this one doesn't can't be read.
extension TranslateLanguage: Codable {
    init(from decoder: Decoder) throws {
        let box = try decoder.singleValueContainer(), code = try box.decode(String.self)
        guard let known = TranslateLanguages.of(code) else { throw DecodingError.dataCorruptedError(in: box, debugDescription: "unknown language") }
        self = known
    }

    func encode(to encoder: Encoder) throws {
        var box = encoder.singleValueContainer()
        try box.encode(code)
    }
}

enum TranslateLanguages {
    static let all = popular + others

    static func of(_ code: String) -> TranslateLanguage? { all.first { $0.code == code } }

    /// Those with [text] in one of their names, without a look at capitals and accents.
    static func find(_ text: String) -> [TranslateLanguage] {
        let wanted = plain(text.trimmingCharacters(in: .whitespacesAndNewlines))
        // Letter by letter as it is typed: in Hindi, the next one may still change how the last one looks.
        func has(_ name: String) -> Bool { wanted.isEmpty || plain(name).range(of: wanted, options: .literal) != nil }
        return all.filter { has($0.name) || has($0.own) }
    }

    private static func plain(_ s: String) -> String {
        String(String.UnicodeScalarView(s.lowercased().decomposedStringWithCanonicalMapping.unicodeScalars.filter { !(0x300...0x36F).contains($0.value) && !"'’ʻ".unicodeScalars.contains($0) }))
    }

    /// The most used ones, in the order they are offered.
    static let popular: [TranslateLanguage] = [
        .init(code: "en", name: "English", own: "English"),
        .init(code: "de", name: "German", own: "Deutsch"),
        .init(code: "fr", name: "French", own: "Français"),
        .init(code: "hi", name: "Hindi", own: "हिन्दी"),
        .init(code: "zh-Hans", name: "Chinese (Simplified)", own: "简体中文"),
        .init(code: "zh-Hant", name: "Chinese (Traditional)", own: "繁體中文"),
        .init(code: "pt", name: "Portuguese", own: "Português"),
        .init(code: "ar", name: "Arabic", own: "العربية"),
        .init(code: "id", name: "Indonesian", own: "Bahasa Indonesia"),
        .init(code: "nl", name: "Dutch", own: "Nederlands"),
        .init(code: "af", name: "Afrikaans", own: "Afrikaans"),
        .init(code: "th", name: "Thai", own: "ไทย"),
        .init(code: "ms", name: "Malay", own: "Bahasa Melayu"),
        .init(code: "ko", name: "Korean", own: "한국어"),
        .init(code: "sv", name: "Swedish", own: "Svenska"),
        .init(code: "he", name: "Hebrew", own: "עברית"),
        .init(code: "tr", name: "Turkish", own: "Türkçe"),
        .init(code: "es", name: "Spanish", own: "Español"),
        .init(code: "uk", name: "Ukrainian", own: "Українська"),
        .init(code: "it", name: "Italian", own: "Italiano"),
        .init(code: "ru", name: "Russian", own: "Русский"),
        .init(code: "no", name: "Norwegian", own: "Norsk"),
        .init(code: "ja", name: "Japanese", own: "日本語")
    ]

    /// All others, by their English names.
    static let others: [TranslateLanguage] = [
        .init(code: "sq", name: "Albanian", own: "Shqip"),
        .init(code: "am", name: "Amharic", own: "አማርኛ"),
        .init(code: "hy", name: "Armenian", own: "Հայերեն"),
        .init(code: "az", name: "Azerbaijani", own: "Azərbaycanca"),
        .init(code: "eu", name: "Basque", own: "Euskara"),
        .init(code: "be", name: "Belarusian", own: "Беларуская"),
        .init(code: "bn", name: "Bengali", own: "বাংলা"),
        .init(code: "bs", name: "Bosnian", own: "Bosanski"),
        .init(code: "bg", name: "Bulgarian", own: "Български"),
        .init(code: "ca", name: "Catalan", own: "Català"),
        .init(code: "ceb", name: "Cebuano", own: "Cebuano"),
        .init(code: "ny", name: "Chichewa", own: "Chichewa"),
        .init(code: "co", name: "Corsican", own: "Corsu"),
        .init(code: "hr", name: "Croatian", own: "Hrvatski"),
        .init(code: "cs", name: "Czech", own: "Čeština"),
        .init(code: "da", name: "Danish", own: "Dansk"),
        .init(code: "eo", name: "Esperanto", own: "Esperanto"),
        .init(code: "et", name: "Estonian", own: "Eesti"),
        .init(code: "fil", name: "Filipino", own: "Filipino"),
        .init(code: "fi", name: "Finnish", own: "Suomi"),
        .init(code: "fy", name: "Frisian", own: "Frysk"),
        .init(code: "gl", name: "Galician", own: "Galego"),
        .init(code: "ka", name: "Georgian", own: "ქართული"),
        .init(code: "el", name: "Greek", own: "Ελληνικά"),
        .init(code: "gu", name: "Gujarati", own: "ગુજરાતી"),
        .init(code: "ht", name: "Haitian Creole", own: "Kreyòl ayisyen"),
        .init(code: "ha", name: "Hausa", own: "Hausa"),
        .init(code: "haw", name: "Hawaiian", own: "ʻŌlelo Hawaiʻi"),
        .init(code: "hmn", name: "Hmong", own: "Hmoob"),
        .init(code: "hu", name: "Hungarian", own: "Magyar"),
        .init(code: "is", name: "Icelandic", own: "Íslenska"),
        .init(code: "ig", name: "Igbo", own: "Igbo"),
        .init(code: "ga", name: "Irish", own: "Gaeilge"),
        .init(code: "jv", name: "Javanese", own: "Basa Jawa"),
        .init(code: "kn", name: "Kannada", own: "ಕನ್ನಡ"),
        .init(code: "kk", name: "Kazakh", own: "Қазақ тілі"),
        .init(code: "km", name: "Khmer", own: "ខ្មែរ"),
        .init(code: "rw", name: "Kinyarwanda", own: "Ikinyarwanda"),
        .init(code: "ku", name: "Kurdish", own: "Kurdî"),
        .init(code: "ky", name: "Kyrgyz", own: "Кыргызча"),
        .init(code: "lo", name: "Lao", own: "ລາວ"),
        .init(code: "la", name: "Latin", own: "Latina"),
        .init(code: "lv", name: "Latvian", own: "Latviešu"),
        .init(code: "lt", name: "Lithuanian", own: "Lietuvių"),
        .init(code: "lb", name: "Luxembourgish", own: "Lëtzebuergesch"),
        .init(code: "mk", name: "Macedonian", own: "Македонски"),
        .init(code: "mg", name: "Malagasy", own: "Malagasy"),
        .init(code: "ml", name: "Malayalam", own: "മലയാളം"),
        .init(code: "mt", name: "Maltese", own: "Malti"),
        .init(code: "mi", name: "Maori", own: "Te reo Māori"),
        .init(code: "mr", name: "Marathi", own: "मराठी"),
        .init(code: "mn", name: "Mongolian", own: "Монгол"),
        .init(code: "my", name: "Myanmar (Burmese)", own: "မြန်မာ"),
        .init(code: "ne", name: "Nepali", own: "नेपाली"),
        .init(code: "or", name: "Odia", own: "ଓଡ଼ିଆ"),
        .init(code: "ps", name: "Pashto", own: "پښتو"),
        .init(code: "fa", name: "Persian", own: "فارسی"),
        .init(code: "pl", name: "Polish", own: "Polski"),
        .init(code: "pa", name: "Punjabi", own: "ਪੰਜਾਬੀ"),
        .init(code: "ro", name: "Romanian", own: "Română"),
        .init(code: "sm", name: "Samoan", own: "Gagana Sāmoa"),
        .init(code: "gd", name: "Scots Gaelic", own: "Gàidhlig"),
        .init(code: "sr", name: "Serbian", own: "Српски"),
        .init(code: "st", name: "Sesotho", own: "Sesotho"),
        .init(code: "sn", name: "Shona", own: "ChiShona"),
        .init(code: "sd", name: "Sindhi", own: "سنڌي"),
        .init(code: "si", name: "Sinhala", own: "සිංහල"),
        .init(code: "sk", name: "Slovak", own: "Slovenčina"),
        .init(code: "sl", name: "Slovenian", own: "Slovenščina"),
        .init(code: "so", name: "Somali", own: "Soomaali"),
        .init(code: "su", name: "Sundanese", own: "Basa Sunda"),
        .init(code: "sw", name: "Swahili", own: "Kiswahili"),
        .init(code: "tg", name: "Tajik", own: "Тоҷикӣ"),
        .init(code: "ta", name: "Tamil", own: "தமிழ்"),
        .init(code: "tt", name: "Tatar", own: "Татарча"),
        .init(code: "te", name: "Telugu", own: "తెలుగు"),
        .init(code: "tk", name: "Turkmen", own: "Türkmençe"),
        .init(code: "ur", name: "Urdu", own: "اردو"),
        .init(code: "ug", name: "Uyghur", own: "ئۇيغۇرچە"),
        .init(code: "uz", name: "Uzbek", own: "Oʻzbekcha"),
        .init(code: "vi", name: "Vietnamese", own: "Tiếng Việt"),
        .init(code: "cy", name: "Welsh", own: "Cymraeg"),
        .init(code: "xh", name: "Xhosa", own: "isiXhosa"),
        .init(code: "yi", name: "Yiddish", own: "ייִדיש"),
        .init(code: "yo", name: "Yoruba", own: "Yorùbá"),
        .init(code: "zu", name: "Zulu", own: "isiZulu")
    ]
}
