import Foundation

/// The letters a character belongs to.
enum ListenWriting: Hashable {
    case latin, greek, cyrillic, armenian, hebrew, arabic, devanagari, bengali, gurmukhi, gujarati, odia, tamil, telugu, kannada
    case malayalam, sinhala, thai, lao, burmese, georgian, hangul, ethiopic, khmer, kana, han

    init?(_ u: Unicode.Scalar) {
        switch u.value {
        case 0x41...0x5A, 0x61...0x7A, 0xAA, 0xBA, 0xC0...0x2AF, 0x1E00...0x1EFF, 0xFB00...0xFB06, 0xFF21...0xFF5A: self = .latin
        case 0x370...0x3FF, 0x1F00...0x1FFF: self = .greek
        case 0x400...0x52F: self = .cyrillic
        case 0x530...0x58F: self = .armenian
        case 0x590...0x5FF, 0xFB1D...0xFB4F: self = .hebrew
        case 0x600...0x6FF, 0x750...0x77F, 0x8A0...0x8FF, 0xFB50...0xFDFF, 0xFE70...0xFEFE: self = .arabic
        case 0x900...0x97F: self = .devanagari
        case 0x980...0x9FF: self = .bengali
        case 0xA00...0xA7F: self = .gurmukhi
        case 0xA80...0xAFF: self = .gujarati
        case 0xB00...0xB7F: self = .odia
        case 0xB80...0xBFF: self = .tamil
        case 0xC00...0xC7F: self = .telugu
        case 0xC80...0xCFF: self = .kannada
        case 0xD00...0xD7F: self = .malayalam
        case 0xD80...0xDFF: self = .sinhala
        case 0xE00...0xE7F: self = .thai
        case 0xE80...0xEFF: self = .lao
        case 0x1000...0x109F: self = .burmese
        case 0x10A0...0x10FF, 0x1C90...0x1CBF: self = .georgian
        case 0x1100...0x11FF, 0x3130...0x318F, 0xA960...0xA97F, 0xAC00...0xD7FF: self = .hangul
        case 0x1200...0x139F: self = .ethiopic
        case 0x1780...0x17FF: self = .khmer
        case 0x3040...0x30FF, 0x31F0...0x31FF, 0xFF66...0xFF9F: self = .kana
        case 0x2E80...0x2FDF, 0x3005...0x3007, 0x3400...0x4DBF, 0x4E00...0x9FFF, 0xF900...0xFAFF, 0x20000...0x3FFFF: self = .han
        default: return nil
        }
    }
}

/// Which language a text is in: by its letters, and among those written alike by its most common words.
enum ListenLanguage {
    /// Enough to be sure, and quick.
    private static let lookAt = 6000

    /// The language of [text] as its short code, such as "de", or nil if it can't be told.
    static func of(_ text: String) -> String? {
        // PDFs may have ü as u and two dots.
        let part = String(text.prefix(lookAt)).precomposedStringWithCanonicalMapping.lowercased()
        let letters = part.unicodeScalars.filter(\.properties.isAlphabetic)
        var counts: [ListenWriting: Int] = [:]
        for u in letters { if let w = ListenWriting(u) { counts[w, default: 0] += 1 } }
        func has(_ chars: String) -> Bool {
            let some = Set(chars.unicodeScalars)
            return letters.reduce(0) { $0 + (some.contains($1) ? 1 : 0) } * 200 > letters.count
        }
        switch counts.max(by: { $0.value < $1.value })?.key {
        case nil: return nil
        case .latin: return latin(part)
        case .kana: return "ja"
        case .han: return counts[.kana, default: 0] * 20 > letters.count ? "ja" : "zh"
        case .hangul: return "ko"
        case .cyrillic: return has("іїєґ") ? "uk" : has("јљњђћџ") ? "sr" : has("ыэё") ? "ru" : has("ъ") ? "bg" : "ru"
        case .arabic: return has("ٹڈڑںےہھ") ? "ur" : has("پچژگکی") ? "fa" : "ar"
        case .devanagari: return words(part).contains { $0 == "आहे" || $0 == "आणि" } ? "mr" : "hi"
        case .greek: return "el"
        case .hebrew: return "he"
        case .thai: return "th"
        case .bengali: return "bn"
        case .gurmukhi: return "pa"
        case .gujarati: return "gu"
        case .odia: return "or"
        case .tamil: return "ta"
        case .telugu: return "te"
        case .kannada: return "kn"
        case .malayalam: return "ml"
        case .sinhala: return "si"
        case .georgian: return "ka"
        case .armenian: return "hy"
        case .khmer: return "km"
        case .lao: return "lo"
        case .burmese: return "my"
        case .ethiopic: return "am"
        }
    }

    private static func words(_ text: String) -> [String] {
        text.unicodeScalars.split { u in
            !u.properties.isAlphabetic && u.properties.generalCategory != .nonspacingMark && u.properties.generalCategory != .spacingMark
        }.map { String($0) }
    }

    private static func latin(_ text: String) -> String? {
        var found: [String: Int] = [:]
        for w in words(text) { found[w, default: 0] += 1 }
        var best: (language: String, hits: Int)?
        for (language, list) in common {
            let hits = list.split(separator: " ").reduce(0) { $0 + (found[String($1)] ?? 0) }
            if hits > best?.hits ?? 1 { best = (language, hits) }
        }
        return best?.language
    }

    private static let common = [
        ("en", "the and of to is that for with this are was you not have from by at be on it a there we will if or"),
        ("de", "der die und das ist nicht mit den von ein eine für auf sich dem im zu werden auch sie"),
        ("fr", "le les et des est une dans que pour pas vous sur qui avec au du sont ce nous plus"),
        ("es", "el los y las una que por con para del es en se no su como más está al lo"),
        ("it", "il di che è per una sono con non della gli del le nel alla questo si anche più dei"),
        ("pt", "o os e uma que não para com do da em é um dos das ao são na no você"),
        ("nl", "de het een en van is dat niet op voor met zijn aan er te ook wordt bij naar deze"),
        ("pl", "i w nie na się że do jest z to o jak po przez od dla są oraz być może"),
        ("tr", "ve bir bu için ile da de çok olarak daha olan gibi kadar sonra değil ne var veya en her"),
        ("sv", "och att det som en är av för med på inte den har till ett om jag var kan från"),
        ("da", "og at det som en er af for med på ikke den har til et om jeg var kan fra"),
        ("nb", "og at det som en er av for med på ikke den har til et om jeg var kan fra"),
        ("fi", "ja on ei se että oli hän mutta ovat myös kun tai joka ole niin sekä voi kuin sen jos"),
        ("cs", "a se na je že v z to s do o jsou není jako by pro jeho ale podle také"),
        ("sk", "a sa na je že v z to s do o sú nie ako by pre jeho ale podľa tiež"),
        ("hu", "a az és hogy nem is egy van meg ez volt csak de ha már vagy el mint még kell"),
        ("ro", "și în de la cu nu este pe că un o din pentru sunt mai se care să au prin"),
        ("hr", "i je u se na da su za od s kao koji nije ne bi ili ali o što će"),
        ("id", "yang dan di dengan untuk ini itu dari pada adalah tidak akan ke dalam juga atau oleh kami anda ada"),
        ("vi", "và của là có không được cho các một người trong những với này khi để đã từ như về"),
        ("ca", "el els i les una que per amb no és del en al són més com aquest seva o a"),
        ("sw", "ya na wa kwa ni katika za la kuwa hii cha au kama si ili hiyo yake lakini hayo kutoka"),
    ]
}
