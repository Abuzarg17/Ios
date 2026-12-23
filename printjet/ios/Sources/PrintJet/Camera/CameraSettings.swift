import SwiftUI

/// Who takes the photos of paper: in Settings.
struct CameraSettings: View {
    @State private var choice = CameraChoice.chosen()

    var body: some View {
        Section {
            LabeledContent("Camera for photos") {
                Picker("Camera for photos", selection: $choice) {
                    ForEach(CameraChoice.allCases) { Text($0.title).tag($0) }
                }
                .labelsHidden()
                .remadeForAccent()
            }
            .onChange(of: choice) { _, new in new.choose() }
            QualityPicker()
        } header: {
            Text("Documents")
        } footer: {
            Text("PrintJet's camera takes the photo by itself too, and has frames for cards and passports, a grid and zoom.")
        }
    }
}
