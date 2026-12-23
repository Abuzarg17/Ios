import SwiftUI

struct WatermarkView: View {
    var start: ToolStart

    init(start: ToolStart) { self.start = start }

    var body: some View { NotHereYet(start: start) }
}
