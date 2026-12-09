@preconcurrency import AVFoundation
import EinkaufCore
import SwiftUI
import Vision
import VisionKit

/// A code the camera saw. Only this string leaves the scanner: camera
/// frames are never stored or sent (CLAUDE.md, SPEC §8).
struct DetectedBarcode: Equatable, Sendable {
    let raw: String
    /// `BarcodeNormalizer.ean13` etc., nil when unknown (e.g. QR).
    let symbology: String?
}

enum ScanTarget: Sendable {
    /// EAN-13, EAN-8, UPC-A, UPC-E.
    case products
    /// Invite QR codes in onboarding.
    case qr
}

/// Camera access behind a protocol, so tests and UI tests can fake it.
@MainActor
protocol BarcodeSourceFactory {
    var needsCameraPermission: Bool { get }
    func viewfinder(target: ScanTarget, torch: Bool, onDetect: @escaping @MainActor (DetectedBarcode) -> Void, onUnavailable: @escaping @MainActor () -> Void) -> AnyView
    func hasTorch() -> Bool
}

// MARK: - System camera

struct SystemBarcodeSourceFactory: BarcodeSourceFactory {
    var needsCameraPermission: Bool { true }

    func viewfinder(target: ScanTarget, torch: Bool, onDetect: @escaping @MainActor (DetectedBarcode) -> Void, onUnavailable: @escaping @MainActor () -> Void) -> AnyView {
        if DataScannerViewController.isSupported, DataScannerViewController.isAvailable {
            return AnyView(DataScannerView(target: target, torch: torch, onDetect: onDetect, onUnavailable: onUnavailable))
        }
        return AnyView(CaptureSessionView(target: target, torch: torch, onDetect: onDetect, onUnavailable: onUnavailable))
    }

    func hasTorch() -> Bool {
        AVCaptureDevice.default(for: .video)?.hasTorch ?? false
    }
}

enum Torch {
    static func set(_ on: Bool) {
        guard let device = AVCaptureDevice.default(for: .video), device.hasTorch, (try? device.lockForConfiguration()) != nil else { return }
        device.torchMode = on ? .on : .off
        device.unlockForConfiguration()
    }
}

/// VisionKit scanner (A12 or newer).
private struct DataScannerView: UIViewControllerRepresentable {
    let target: ScanTarget
    let torch: Bool
    let onDetect: @MainActor (DetectedBarcode) -> Void
    let onUnavailable: @MainActor () -> Void

    func makeUIViewController(context: Context) -> DataScannerViewController {
        let symbologies: [VNBarcodeSymbology] = target == .qr ? [.qr] : [.ean13, .ean8, .upce]
        let controller = DataScannerViewController(
            recognizedDataTypes: [.barcode(symbologies: symbologies)],
            qualityLevel: .balanced,
            recognizesMultipleItems: false,
            isHighFrameRateTrackingEnabled: true,
            isPinchToZoomEnabled: true,
            isGuidanceEnabled: false,
            isHighlightingEnabled: true
        )
        controller.delegate = context.coordinator
        return controller
    }

    func updateUIViewController(_ controller: DataScannerViewController, context: Context) {
        context.coordinator.onDetect = onDetect
        // Start once the controller is in the view hierarchy (next main-queue turn), not in make.
        if !controller.isScanning && !context.coordinator.startRequested {
            context.coordinator.startRequested = true
            let onUnavailable = onUnavailable
            DispatchQueue.main.async {
                do {
                    try controller.startScanning()
                } catch {
                    onUnavailable()
                }
            }
        }
        if context.coordinator.torch != torch {
            context.coordinator.torch = torch
            Torch.set(torch)
        }
    }

    static func dismantleUIViewController(_ controller: DataScannerViewController, coordinator: Coordinator) {
        controller.stopScanning()
        if coordinator.torch { Torch.set(false) }
    }

    func makeCoordinator() -> Coordinator { Coordinator(onDetect: onDetect) }

    @MainActor
    final class Coordinator: NSObject, DataScannerViewControllerDelegate {
        var onDetect: @MainActor (DetectedBarcode) -> Void
        var torch = false
        var startRequested = false

        init(onDetect: @escaping @MainActor (DetectedBarcode) -> Void) {
            self.onDetect = onDetect
        }

        func dataScanner(_ dataScanner: DataScannerViewController, didAdd addedItems: [RecognizedItem], allItems: [RecognizedItem]) {
            report(addedItems)
        }

        func dataScanner(_ dataScanner: DataScannerViewController, didUpdate updatedItems: [RecognizedItem], allItems: [RecognizedItem]) {
            // Keeps the 2 s duplicate window running while the code stays in view.
            report(updatedItems)
        }

        private func report(_ items: [RecognizedItem]) {
            for case let .barcode(code) in items {
                guard let payload = code.payloadStringValue else { continue }
                onDetect(DetectedBarcode(raw: payload, symbology: Self.symbology(code.observation.symbology)))
            }
        }

        static func symbology(_ s: VNBarcodeSymbology) -> String? {
            switch s {
            case .ean13: BarcodeNormalizer.ean13
            case .ean8: BarcodeNormalizer.ean8
            case .upce: BarcodeNormalizer.upce
            default: nil
            }
        }
    }
}

/// AVFoundation fallback for devices without DataScanner support.
private struct CaptureSessionView: UIViewRepresentable {
    let target: ScanTarget
    let torch: Bool
    let onDetect: @MainActor (DetectedBarcode) -> Void
    let onUnavailable: @MainActor () -> Void

    func makeUIView(context: Context) -> PreviewView {
        let view = PreviewView()
        let session = AVCaptureSession()
        guard let device = AVCaptureDevice.default(for: .video),
              let input = try? AVCaptureDeviceInput(device: device),
              session.canAddInput(input) else {
            Task { @MainActor in onUnavailable() }
            return view
        }
        session.addInput(input)
        let output = AVCaptureMetadataOutput()
        guard session.canAddOutput(output) else {
            Task { @MainActor in onUnavailable() }
            return view
        }
        session.addOutput(output)
        output.setMetadataObjectsDelegate(context.coordinator, queue: .main)
        let wanted: [AVMetadataObject.ObjectType] = target == .qr ? [.qr] : [.ean13, .ean8, .upce]
        output.metadataObjectTypes = wanted.filter(output.availableMetadataObjectTypes.contains)
        view.previewLayer.session = session
        view.previewLayer.videoGravity = .resizeAspectFill
        context.coordinator.session = session
        DispatchQueue.global(qos: .userInitiated).async { session.startRunning() }
        return view
    }

    func updateUIView(_ view: PreviewView, context: Context) {
        context.coordinator.onDetect = onDetect
        if context.coordinator.torch != torch {
            context.coordinator.torch = torch
            Torch.set(torch)
        }
    }

    static func dismantleUIView(_ view: PreviewView, coordinator: Coordinator) {
        if coordinator.torch { Torch.set(false) }
        if let session = coordinator.session {
            DispatchQueue.global(qos: .userInitiated).async { session.stopRunning() }
        }
    }

    func makeCoordinator() -> Coordinator { Coordinator(onDetect: onDetect) }

    final class PreviewView: UIView {
        override class var layerClass: AnyClass { AVCaptureVideoPreviewLayer.self }
        var previewLayer: AVCaptureVideoPreviewLayer { layer as! AVCaptureVideoPreviewLayer }
    }

    final class Coordinator: NSObject, AVCaptureMetadataOutputObjectsDelegate, @unchecked Sendable {
        var onDetect: @MainActor (DetectedBarcode) -> Void
        var torch = false
        var startRequested = false
        var session: AVCaptureSession?

        init(onDetect: @escaping @MainActor (DetectedBarcode) -> Void) {
            self.onDetect = onDetect
        }

        nonisolated func metadataOutput(_ output: AVCaptureMetadataOutput, didOutput metadataObjects: [AVMetadataObject], from connection: AVCaptureConnection) {
            // Only Sendable values cross into the main-actor closure.
            let codes: [DetectedBarcode] = metadataObjects.compactMap { object in
                guard let code = object as? AVMetadataMachineReadableCodeObject, let value = code.stringValue else { return nil }
                return DetectedBarcode(raw: value, symbology: Self.symbology(code.type))
            }
            // Delivered on the main queue (setMetadataObjectsDelegate above).
            MainActor.assumeIsolated {
                for code in codes { onDetect(code) }
            }
        }

        static func symbology(_ type: AVMetadataObject.ObjectType) -> String? {
            switch type {
            case .ean13: BarcodeNormalizer.ean13
            case .ean8: BarcodeNormalizer.ean8
            case .upce: BarcodeNormalizer.upce
            default: nil
            }
        }
    }
}

// MARK: - Fake (UI tests, previews)

/// Shows a button instead of the camera; tapping it "scans" a fixed code.
struct FakeBarcodeSourceFactory: BarcodeSourceFactory {
    var code = ProcessInfo.processInfo.environment["UITEST_EAN"] ?? "4012345678901"
    var needsCameraPermission: Bool { false }

    func viewfinder(target: ScanTarget, torch: Bool, onDetect: @escaping @MainActor (DetectedBarcode) -> Void, onUnavailable: @escaping @MainActor () -> Void) -> AnyView {
        let code = code
        return AnyView(
            ZStack {
                Color.black
                Button { onDetect(DetectedBarcode(raw: code, symbology: BarcodeNormalizer.ean13)) } label: { Text(verbatim: "Test-Scan") }
                    .buttonStyle(.borderedProminent)
                    .accessibilityIdentifier("uitest_simulate_scan")
            }
        )
    }

    func hasTorch() -> Bool { false }
}
