import SwiftUI

/// Screenshot mode (`-PJScreen share-sheet`): the share extension's sheet as it opens over
/// Photos, with three sample photos and a printer (`share-sheet-sending`: while it sends). App
/// only; the extension has no DemoMode.
struct ShareSheetDemo: View {
    @StateObject private var job: ShareJob = {
        let job = ShareJob(persisting: false)
        var o = PrintOptions()
        o.paper = .a4
        job.options = o
        if let doc = PrintDocument.images([DemoMode.photo(.sunset), DemoMode.photo(.hills), DemoMode.photo(.city)]) {
            job.installDemo(doc, printer: DemoMode.printers[0].name)
        }
        // `-PJScreen share-sheet-sending`: the job going out, with Cancel.
        if DemoMode.screen == "share-sheet-sending" { job.installDemoSending() }
        return job
    }()

    var body: some View {
        Color(uiColor: .systemBackground)
            .ignoresSafeArea()
            .sheet(isPresented: .constant(true)) {
                ShareSheetView(job: job).interactiveDismissDisabled()
            }
    }
}
