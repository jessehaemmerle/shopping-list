import XCTest

/// SPEC §10 Phase 2: scan → banner within one second, undo works.
/// Runs with a test scanner and an offline stand-in server (`-uiTest`).
final class ScanBannerUITests: XCTestCase {
    override func setUp() {
        continueAfterFailure = false
    }

    // XCUIApplication is main-actor isolated in the Xcode 16 SDK.
    @MainActor
    func testScanShowsBannerAndUndo() {
        let app = XCUIApplication()
        app.launchArguments = ["-uiTest", "-AppleLanguages", "(de)", "-AppleLocale", "de_AT"]
        app.launch()

        let scan = app.buttons["uitest_simulate_scan"]
        XCTAssertTrue(scan.waitForExistence(timeout: 10))
        scan.tap()

        let banner = app.staticTexts["scan_banner"]
        XCTAssertTrue(banner.waitForExistence(timeout: 2))
        XCTAssertTrue(banner.label.contains("Testmilch"), banner.label)

        app.buttons["scan_undo"].tap()
        let undone = NSPredicate(format: "label CONTAINS %@", "Rückgängig gemacht")
        expectation(for: undone, evaluatedWith: banner)
        waitForExpectations(timeout: 3)
    }
}
