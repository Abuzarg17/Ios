import LocalAuthentication
import UIKit

/// Face ID, Touch ID or Optic ID in the place of a PIN, and the iPhone's own code for one who forgot it.
@MainActor
enum FaceCheck {
    enum Support { case ready, notSetUp, none }

    /// While iOS asks, PrintJet isn't active, but hasn't been left either.
    private(set) static var isAsking = false

    /// Without this sentence in Info.plist, iOS ends an app that asks for Face ID.
    private static let isDescribed = Bundle.main.object(forInfoDictionaryKey: "NSFaceIDUsageDescription") != nil

    static var support: Support {
        let context = LAContext()
        var error: NSError?
        let can = context.canEvaluatePolicy(.deviceOwnerAuthenticationWithBiometrics, error: &error)
        guard isDescribed, context.biometryType != .none else { return .none }
        if can { return .ready }
        // Locked out after wrong faces: the PIN is asked for, and there is nothing to set up.
        return error?.code == LAError.Code.biometryLockout.rawValue ? .none : .notSetUp
    }

    private static var kind: LABiometryType {
        let context = LAContext()
        _ = context.canEvaluatePolicy(.deviceOwnerAuthenticationWithBiometrics, error: nil)
        return context.biometryType
    }

    static var name: String {
        switch kind {
        case .touchID: "Touch ID"
        case .opticID: "Optic ID"
        default: "Face ID"
        }
    }

    static var symbol: String {
        switch kind {
        case .touchID: "touchid"
        case .opticID: "opticid"
        default: "faceid"
        }
    }

    /// Whether the iPhone has a code of its own, which takes PINs away that were forgotten.
    static var hasCode: Bool { isDescribed && LAContext().canEvaluatePolicy(.deviceOwnerAuthentication, error: nil) }

    static func ask(_ reason: String) async -> Bool { await ask(.deviceOwnerAuthenticationWithBiometrics, reason) }

    /// Face ID or the iPhone's code.
    static func askOwner(_ reason: String) async -> Bool { await ask(.deviceOwnerAuthentication, reason) }

    private static func ask(_ policy: LAPolicy, _ reason: String) async -> Bool {
        guard !isAsking else { return false }
        isAsking = true
        defer { isAsking = false }
        let context = LAContext()
        // PrintJet's PIN pad is behind it; iOS needs no button for it.
        if policy == .deviceOwnerAuthenticationWithBiometrics { context.localizedFallbackTitle = "" }
        return (try? await context.evaluatePolicy(policy, localizedReason: reason)) == true
    }
}
