import SwiftUI
import UIKit
import VisionKit
import AVFoundation

/// The system document camera: finds the page edges, straightens them, and takes several pages.
struct DocScanCamera: UIViewControllerRepresentable {
    var onScan: (VNDocumentCameraScan) -> Void
    var onCancel: () -> Void

    func makeUIViewController(context: Context) -> VNDocumentCameraViewController {
        let camera = VNDocumentCameraViewController()
        camera.delegate = context.coordinator
        return camera
    }

    func updateUIViewController(_ controller: VNDocumentCameraViewController, context: Context) {}

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    final class Coordinator: NSObject, VNDocumentCameraViewControllerDelegate {
        let parent: DocScanCamera
        init(_ parent: DocScanCamera) { self.parent = parent }

        func documentCameraViewController(_ controller: VNDocumentCameraViewController, didFinishWith scan: VNDocumentCameraScan) {
            parent.onScan(scan)
        }

        func documentCameraViewControllerDidCancel(_ controller: VNDocumentCameraViewController) {
            parent.onCancel()
        }

        func documentCameraViewController(_ controller: VNDocumentCameraViewController, didFailWithError error: Error) {
            NSLog("PrintJet: document camera failed: %@", error.localizedDescription)
            parent.onCancel()
        }
    }

    /// Whether the camera can open: asks for access the first time. False when it was turned off
    /// in Settings.
    static func requestAccess() async -> Bool {
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized: return true
        case .notDetermined: return await AVCaptureDevice.requestAccess(for: .video)
        default: return false
        }
    }
}

/// Whether this iPhone can scan with its camera.
enum ScanSession {
    static var cameraAvailable: Bool { VNDocumentCameraViewController.isSupported }
}
