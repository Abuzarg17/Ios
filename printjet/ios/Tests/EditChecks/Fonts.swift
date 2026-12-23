/// The names of the app's fonts, for the checks on machines without Core Text (Tools/PageFont.swift).
enum PageFont: String, CaseIterable, Codable {
    case sans = "SANS", serif = "SERIF", mono = "MONO"
    case officeSans = "OFFICE_SANS", officeSerif = "OFFICE_SERIF"
    case greatVibes = "GREAT_VIBES", dancing = "DANCING", sacramento = "SACRAMENTO", caveat = "CAVEAT"
}
