import UIKit

/// Haptics and VoiceOver announcements after a scan (SPEC §7 "Scannen", §9 a11y).
@MainActor
protocol ScanFeedback {
    func success()
    func unknown()
    func announce(_ text: String)
}

struct SystemScanFeedback: ScanFeedback {
    func success() {
        UINotificationFeedbackGenerator().notificationOccurred(.success)
    }

    func unknown() {
        UINotificationFeedbackGenerator().notificationOccurred(.warning)
    }

    func announce(_ text: String) {
        UIAccessibility.post(notification: .announcement, argument: text)
    }
}
