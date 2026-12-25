import AVFoundation
import SwiftUI

/// Reads one web link from a QR code. The page then goes through the filter like any other.
struct ScannerView: View {
    @Environment(\.dismiss) private var dismiss
    let onLink: (URL) -> Void
    @State private var allowed: Bool?
    @State private var message = "Point at a QR code"

    var body: some View {
        NavigationStack {
            Group {
                switch allowed {
                case nil: ProgressView()
                case false?:
                    ContentUnavailableView(
                        "No camera access", systemImage: "camera",
                        description: Text("Turn on Camera for Wisephone in the Settings app."))
                case true?:
                    CameraView(onCode: found).ignoresSafeArea()
                        .overlay(alignment: .bottom) {
                            Text(message).padding().background(.regularMaterial, in: .capsule).padding(.bottom, 40)
                        }
                }
            }
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } } }
        }
        .task { allowed = await AVCaptureDevice.requestAccess(for: .video) }
    }

    private func found(_ text: String) {
        let address = text.contains("://") ? text : "https://\(text)"
        guard let url = URL(string: address), url.isWeb, url.host()?.contains(".") == true else {
            message = "That code isn't a web link"
            return
        }
        onLink(url)
        dismiss()
    }
}

private struct CameraView: UIViewControllerRepresentable {
    let onCode: (String) -> Void
    func makeUIViewController(context: Context) -> CameraController { CameraController(onCode: onCode) }
    func updateUIViewController(_: CameraController, context: Context) {}
}

private final class CameraController: UIViewController, AVCaptureMetadataOutputObjectsDelegate {
    private let session = AVCaptureSession()
    private let onCode: (String) -> Void
    private lazy var preview = AVCaptureVideoPreviewLayer(session: session)
    private var lastCode: String?

    init(onCode: @escaping (String) -> Void) {
        self.onCode = onCode
        super.init(nibName: nil, bundle: nil)
    }

    @available(*, unavailable) required init?(coder _: NSCoder) { fatalError() }

    override func viewDidLoad() {
        super.viewDidLoad()
        preview.videoGravity = .resizeAspectFill
        view.layer.addSublayer(preview)
        guard let camera = AVCaptureDevice.default(for: .video), let input = try? AVCaptureDeviceInput(device: camera),
            session.canAddInput(input)
        else { return }
        session.addInput(input)
        let output = AVCaptureMetadataOutput()
        guard session.canAddOutput(output) else { return }
        session.addOutput(output)
        output.setMetadataObjectsDelegate(self, queue: .main)
        output.metadataObjectTypes = [.qr]
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        preview.frame = view.bounds
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        nonisolated(unsafe) let session = session
        Task.detached { session.startRunning() }  // blocks, so not on the main thread
    }

    override func viewWillDisappear(_ animated: Bool) {
        super.viewWillDisappear(animated)
        nonisolated(unsafe) let session = session
        Task.detached { session.stopRunning() }
    }

    nonisolated func metadataOutput(_: AVCaptureMetadataOutput, didOutput objects: [AVMetadataObject], from _: AVCaptureConnection) {
        guard let code = (objects.first as? AVMetadataMachineReadableCodeObject)?.stringValue else { return }
        MainActor.assumeIsolated {
            guard code != lastCode else { return }  // the same code arrives many times a second
            lastCode = code
            onCode(code)
        }
    }
}
