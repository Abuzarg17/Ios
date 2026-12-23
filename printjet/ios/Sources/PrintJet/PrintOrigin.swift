/// What is printed, as far as My files know it.
struct PrintOrigin: Equatable {
    /// The private documents it is made of; those that aren't known are missing.
    var docs: [String] = []
    /// Whether it is private; nil if nothing is known.
    var isPrivate: Bool?

    /// Several of them as one print; nil for one that nothing is known of.
    static func of(_ parts: [PrintOrigin?]) -> PrintOrigin {
        let isKnown = parts.allSatisfy { $0?.isPrivate != nil }
        return PrintOrigin(docs: parts.flatMap { $0?.docs ?? [] }, isPrivate: parts.contains { $0?.isPrivate == true } ? true : isKnown ? false : nil)
    }
}
