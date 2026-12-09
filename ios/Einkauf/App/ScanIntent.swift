import AppIntents
import UIKit

/// "Scannen" for Siri, Shortcuts and the Action button: opens the scan tab.
struct ScanIntent: AppIntent {
    static let title: LocalizedStringResource = "shortcut_scan_long"
    static let openAppWhenRun = true

    @MainActor
    func perform() async throws -> some IntentResult {
        if let url = URL(string: "piepliste://scan") {
            await UIApplication.shared.open(url)
        }
        return .result()
    }
}

struct EinkaufShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(intent: ScanIntent(), phrases: ["In \(.applicationName) scannen", "\(.applicationName) scannen", "Scan with \(.applicationName)"])
    }
}
