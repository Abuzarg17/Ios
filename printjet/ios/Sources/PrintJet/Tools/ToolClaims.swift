import Foundation

/// Which screens still need the copies of what was chosen in Photos, the Files app or the camera. One can be handed on to the next tool.
struct ToolClaims {
    /// How many screens need each; those that none has had yet are 0.
    private var claims: [URL: Int] = [:]

    /// These were just chosen: nobody else has them.
    mutating func chosen(_ files: [URL]) { for file in files where claims[file] == nil { claims[file] = 0 } }

    /// A screen needs them. Back come those that are copies: only these are its to give back.
    mutating func claim(_ files: [URL]) -> [URL] {
        let ours = Array(Set(files.filter { claims[$0] != nil }))
        for file in ours { claims[file, default: 0] += 1 }
        return ours
    }

    /// The screen was left.
    mutating func release(_ files: [URL]) { for file in files { if let n = claims[file] { claims[file] = max(0, n - 1) } } }

    /// Those of [files] that no screen needs any more; they are forgotten.
    mutating func free(_ files: [URL]) -> [URL] {
        let out = files.filter { claims[$0] == 0 }
        for file in out { claims[file] = nil }
        return out
    }
}
