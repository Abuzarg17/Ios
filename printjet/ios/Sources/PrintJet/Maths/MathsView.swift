import SwiftUI

/// Math: a photo of an exercise, a frame around it, and the solution step by step.
struct MathsView: View {
    var start: ToolStart
    @StateObject private var model = MathsModel()
    @EnvironmentObject private var nav: Navigator
    @State private var source: PickSource?
    @State private var deleting = false
    /// How many screens were open with this one on top.
    @State private var depth = 0

    init(start: ToolStart) { self.start = start }

    var body: some View {
        MathsBody(model: model, job: model.job, source: $source, deleting: $deleting)
            .navigationTitle("Math")
            .navigationBarTitleDisplayMode(.inline)
            .picksFiles($source, kinds: Tool.maths.takes, mode: .maths) { files in if let file = files.first { model.open(file) } }
            .alert("Delete this solution?", isPresented: $deleting) {
                Button("Delete", role: .destructive) { model.discard() }
                Button("Cancel", role: .cancel) {}
            } message: { Text("It is lost unless you have saved it.") }
            .task {
                model.begin(MathsDemo.isWanted ? MathsDemo.files : start.files)
                while MathsDemo.isSolved, model.solution == nil, !Task.isCancelled {
                    model.solve()
                    try? await Task.sleep(for: .milliseconds(200))
                }
            }
            .onAppear { depth = nav.path.count }
            // Left with Back; a screen on top of this one, or another tab, leaves it as it is.
            .onDisappear { if nav.path.count < depth { model.close() } }
    }
}

private struct MathsBody: View {
    @ObservedObject var model: MathsModel
    @ObservedObject var job: ToolJob
    @Binding var source: PickSource?
    @Binding var deleting: Bool

    var body: some View {
        if let picture = model.picture {
            let solved = model.solution != nil
            ToolFrame(
                job: job, keeping: Keeping(from: [model.from].compactMap { $0 }, kind: .maths), ready: true,
                summary: solved ? "Solution" : "The exercise in the frame", detail: solved ? nil : "Takes up to a minute",
                first: solved ? nil : ToolStep(title: "Solve") { model.solve() }, doing: "Making the PDF", make: model.pdf,
                onKept: { _ in model.kept() }
            ) {
                if solved { MathsPageView(page: model.page) } else { framing(picture) }
            }
            .toolbar {
                ToolbarItemGroup(placement: .topBarTrailing) {
                    Group { if solved {
                        Button { deleting = true } label: { Image(systemName: "trash") }.accessibilityLabel("Delete the solution")
                    } else {
                        Button { model.turn() } label: { Image(systemName: "rotate.right") }.accessibilityLabel("Turn the photo")
                        Button { source = .photo } label: { Image(systemName: "camera") }.accessibilityLabel("Take another photo")
                    } }
                    .disabled(job.isBusy)
                }
            }
            .asksBeforeLeaving(solved && !job.saved, title: "Leave without saving?", message: "The solution is lost unless you have saved it.")
        } else {
            ToolStartView(tool: .maths, title: "Math", message: "Take a photo of an exercise and get the solution, step by step.", camera: .photo) { files in if let file = files.first { model.open(file) } }
                .disabled(job.isBusy)
                .overlay { if job.isBusy { ProgressView() } }
                .alert("That didn't work", isPresented: Binding(get: { job.problem != nil }, set: { if !$0 { job.problem = nil } })) {
                    Button("OK", role: .cancel) {}
                } message: { Text(job.problem ?? "") }
        }
    }

    private func framing(_ picture: UIImage) -> some View {
        VStack(spacing: 0) {
            Text(job.doing == "Solving" ? "This can take a minute. Keep PrintJet open." : "Fit the frame around the exercise. Only what is inside is sent to Anthropic, the company behind the AI.")
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .frame(maxWidth: 640, alignment: .leading)
                .padding(.horizontal, 20)
                .padding(.vertical, 12)
            CropFrame(picture: picture, corners: $model.frame, label: "Photo with a frame around the exercise", onDone: model.keep)
                .id(ObjectIdentifier(picture))
        }
    }
}
