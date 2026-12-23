import SwiftUI

/// The sheet that makes a signature: drawn, typed or from a photo. It is saved already when [onMade] gets it.
struct SignatureMaker: View {
    var onMade: (Signature) -> Void

    var body: some View { NotHereYet(start: ToolStart(tool: .sign)) }
}
