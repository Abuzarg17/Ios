import UIKit
import SwiftUI

/**
 The share extension's entry point (NSExtensionPrincipalClass in Info.plist): shows ShareSheetView
 over the app that shared, reads the shared items, and closes when the job is sent or cancelled.
 Printing happens here, in the extension, so nothing has to be handed to the app.
 */
@objc(ShareViewController)
final class ShareViewController: UIViewController {
    private let job = ShareJob()

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .systemGroupedBackground
        job.parent = self
        job.hostView = view
        job.onClose = { [weak self] sent in
            guard let context = self?.extensionContext else { return }
            if sent {
                context.completeRequest(returningItems: nil)
            } else {
                context.cancelRequest(withError: NSError(domain: NSCocoaErrorDomain, code: NSUserCancelledError))
            }
        }

        let host = UIHostingController(rootView: ShareSheetView(job: job))
        addChild(host)
        host.view.frame = view.bounds
        host.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        view.addSubview(host.view)
        host.didMove(toParent: self)

        let items = extensionContext?.inputItems.compactMap { $0 as? NSExtensionItem } ?? []
        Task { await job.load(items) }
    }
}
