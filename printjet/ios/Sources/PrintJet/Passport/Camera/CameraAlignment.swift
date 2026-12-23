import Foundation
#if canImport(CoreGraphics)
import CoreGraphics
#endif

/// The face in one live camera frame, in fractions of the passport frame the preview shows:
/// (0, 0) is its top-left corner, (1, 1) its bottom-right.
struct CameraFace: Equatable {
    var eyeX: CGFloat
    var eyeY: CGFloat
    /// The two eyes' heights, for the level check.
    var leftEyeY: CGFloat
    var rightEyeY: CGFloat
    var chinY: CGFloat
    /// Degrees, from Vision; nil when it didn't say.
    var yaw: Double?
    var pitch: Double?

    /// Crown to chin as a fraction of the frame height, estimated the way FaceMarks.headPx does
    /// (eyes to chin is Passport.eyesToChin of the head).
    var head: CGFloat { max(0.001, (chinY - eyeY) / Passport.eyesToChin) }
    /// The top of the head (hair included), estimated the same way; below 0 it is cut off.
    var crownY: CGFloat { chinY - head }
}

/// What the camera saw in one analysed frame.
struct CameraReading: Equatable {
    var face: CameraFace?
    /// Faces big enough to be someone in the photo, not someone far behind.
    var faces: Int
    /// The camera is near its highest ISO: the photo will be grainy.
    var dark: Bool
}

/// The one hint the camera shows, most important first.
enum CameraHint: Equatable {
    case noFace, several, closer, back, centre, level, straight, light, holdStill, ready

    var text: String {
        switch self {
        case .noFace: "Fit your face in the oval"
        case .several: "One person at a time"
        case .closer: "Move closer"
        case .back: "Move back"
        case .centre: "Centre your face"
        case .level: "Level your eyes"
        case .straight: "Look straight"
        case .light: "More light"
        case .holdStill: "Hold still"
        case .ready: "Looks good"
        }
    }

    var symbol: String {
        switch self {
        case .noFace, .several: "person.crop.circle"
        case .closer: "arrow.down.left.and.arrow.up.right"
        case .back: "arrow.up.right.and.arrow.down.left"
        case .centre: "plus.viewfinder"
        case .level: "level"
        case .straight: "eye"
        case .light: "sun.max"
        case .holdStill: "hand.raised"
        case .ready: "checkmark.circle.fill"
        }
    }
}

/// The live checks against a passport preset. The editor's Auto-fit still places the face
/// exactly afterwards; these make sure the photo has the face big, straight and in the middle.
enum CameraAlignment {
    /// Head size may be this much outside the preset's pass range (Auto-fit nudges it).
    static let headSlack = 0.03
    /// Eyes within this much of the eye line, as a fraction of the frame height.
    static let eyeLineSlack: CGFloat = 0.06
    /// Chin within this much of the chin line, as a fraction of the frame height.
    static let chinLineSlack: CGFloat = 0.05
    /// The top of the head must be at least this far inside the frame (hair not cut off).
    static let crownMargin: CGFloat = 0.01
    /// The photo check's "Face is centred" limit.
    static let centreSlack: CGFloat = 0.05
    /// The photo check's "Eyes are level" limit.
    static let levelSlack: CGFloat = 0.045
    static let maxYaw = 12.0
    static let maxPitch = 15.0
    /// Largest movement between two analysed frames (about 1/8 s apart) that counts as still.
    static let steadySlack: CGFloat = 0.02

    static func hint(_ reading: CameraReading?, preset: PassportPreset, steady: Bool) -> CameraHint {
        guard let reading, let face = reading.face else { return .noFace }
        if reading.faces > 1 { return .several }
        let head = Double(face.head)
        if head < preset.headLow - headSlack { return .closer }
        if head > preset.headHigh + headSlack { return .back }
        // Eyes on the green line, chin on the chin line and the whole head inside the frame.
        if abs(face.eyeX - 0.5) > centreSlack || abs(face.eyeY - CGFloat(preset.eyeLine)) > eyeLineSlack
            || abs(face.chinY - CGFloat(preset.chinLine)) > chinLineSlack || face.crownY < crownMargin { return .centre }
        if abs(face.leftEyeY - face.rightEyeY) / face.head > levelSlack { return .level }
        if let yaw = face.yaw, abs(yaw) > maxYaw { return .straight }
        if let pitch = face.pitch, abs(pitch) > maxPitch { return .straight }
        if reading.dark { return .light }
        if !steady { return .holdStill }
        return .ready
    }

    /// Whether the face moved less than [steadySlack] between two readings.
    static func isSteady(_ a: CameraFace?, _ b: CameraFace?) -> Bool {
        guard let a, let b else { return false }
        return max(abs(a.eyeX - b.eyeX), abs(a.eyeY - b.eyeY), abs(a.head - b.head)) < steadySlack
    }

    /**
     A point in the upright camera image (fractions, origin top-left) as a fraction of the
     passport frame, when the frame shows the middle of the image scaled to fill it (the preview
     layer's resizeAspectFill). [image] is the upright image's size; [frameAspect] is the
     frame's width / height.
     */
    static func inFrame(_ p: CGPoint, image: CGSize, frameAspect: CGFloat) -> CGPoint {
        guard image.width > 0, image.height > 0, frameAspect > 0 else { return p }
        let imageAspect = image.width / image.height
        // The share of the image's width and height the frame shows.
        let cw = imageAspect > frameAspect ? frameAspect / imageAspect : 1
        let ch = imageAspect > frameAspect ? 1 : imageAspect / frameAspect
        return CGPoint(x: (p.x - (1 - cw) / 2) / cw, y: (p.y - (1 - ch) / 2) / ch)
    }
}
