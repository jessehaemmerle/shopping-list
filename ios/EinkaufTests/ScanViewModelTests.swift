import EinkaufCore
import EinkaufData
import XCTest
@testable import Einkauf

@MainActor
final class RecordingFeedback: ScanFeedback {
    var successes = 0
    var unknowns = 0
    var announcements: [String] = []
    func success() { successes += 1 }
    func unknown() { unknowns += 1 }
    func announce(_ text: String) { announcements.append(text) }
}

@MainActor
final class ScanViewModelTests: XCTestCase {
    private func makeEnv(api: (any RemoteAPI)? = nil) -> (AppEnvironment, RecordingFeedback) {
        let feedback = RecordingFeedback()
        let defaults = UserDefaults(suiteName: "tests-\(UUID().uuidString)")!
        let env = AppEnvironment(
            api: api ?? UITestRemoteAPI(),
            session: SessionStore(secrets: MemorySecretStore("t"), defaults: defaults),
            store: LocalStore(file: nil),
            barcodeSources: FakeBarcodeSourceFactory(),
            feedback: feedback
        )
        return (env, feedback)
    }

    private func waitFor(_ condition: @MainActor () -> Bool, timeout: Double = 3) async {
        let end = Date().addingTimeInterval(timeout)
        while !condition(), Date() < end { try? await Task.sleep(for: .milliseconds(20)) }
    }

    func testScanShowsBannerWithServerQuantityAndHaptic() async {
        let (env, feedback) = makeEnv()
        let model = ScanViewModel(env: env)
        model.start()
        model.onDetected(DetectedBarcode(raw: "4012345678901", symbology: BarcodeNormalizer.ean13), now: 0)
        await waitFor { model.banner != nil }
        XCTAssertEqual(model.banner?.content, .added(name: "Testmilch", quantity: 1))
        XCTAssertEqual(model.banner?.undoable, true)
        XCTAssertEqual(feedback.successes, 1)
        XCTAssertFalse(feedback.announcements.isEmpty, "VoiceOver hears the result")
    }

    func testSameCodeWithinTwoSecondsCountsOnce() async {
        let (env, _) = makeEnv()
        let model = ScanViewModel(env: env)
        model.start()
        let code = DetectedBarcode(raw: "4012345678901", symbology: BarcodeNormalizer.ean13)
        model.onDetected(code, now: 0)
        model.onDetected(code, now: 1)
        model.onDetected(code, now: 1.9)
        await waitFor { model.banner != nil }
        try? await Task.sleep(for: .milliseconds(200))
        let pending = await env.store.pendingScans().count
        let history = await env.store.items(in: "list-1")
        XCTAssertEqual(pending, 0)
        XCTAssertEqual(history.first?.quantity, 1)
    }

    func testInvalidCodesAreIgnoredAndManualEntryReportsThem() async {
        let (env, feedback) = makeEnv()
        let model = ScanViewModel(env: env)
        model.onDetected(DetectedBarcode(raw: "4012345678902", symbology: BarcodeNormalizer.ean13), now: 0)
        XCTAssertFalse(model.onManualEntry("12345"))
        XCTAssertTrue(model.manualError)
        try? await Task.sleep(for: .milliseconds(100))
        XCTAssertNil(model.banner)
        XCTAssertEqual(feedback.successes, 0)
    }

    func testOfflineScanSaysSavedAndStaysQueued() async {
        let (env, _) = makeEnv(api: OfflineAPI())
        let model = ScanViewModel(env: env)
        model.start()
        XCTAssertTrue(model.onManualEntry("96385074"))
        await waitFor({ model.banner != nil }, timeout: 4)
        XCTAssertEqual(model.banner?.content, .savedOffline)
        let pending = await env.store.pendingScans()
        XCTAssertEqual(pending.map(\.ean), ["96385074"])
    }

    func testDeepLinks() {
        XCTAssertEqual(DeepLink.parse(URL(string: "einkauf://scan")!), .scan)
        XCTAssertEqual(DeepLink.parse(URL(string: "einkauf://join/ABCD2345")!), .join(code: "ABCD2345"))
        XCTAssertEqual(DeepLink.parse(URL(string: "https://einkauf.example.at/join/ABCD2345")!), .join(code: "ABCD2345"))
        XCTAssertNil(DeepLink.parse(URL(string: "https://einkauf.example.at/liste")!))
        XCTAssertEqual(InviteCode.from(" abcd-2345 "), "ABCD2345")
        XCTAssertEqual(InviteCode.from("https://einkauf.example.at/join/abcd2345"), "ABCD2345")
        XCTAssertNil(InviteCode.from("ABC"))
    }
}

/// Every call fails like a missing connection.
final class OfflineAPI: RemoteAPI, @unchecked Sendable {
    func submitScans(_ events: [ScanEventPayload]) async throws(RemoteError) -> [ScanOutcome] { throw .network }
    func undoScan(clientEventId: String) async throws(RemoteError) -> UndoOutcome { throw .network }
    func lists() async throws(RemoteError) -> [ListInfo] { throw .network }
    func items(listId: String, since: String?) async throws(RemoteError) -> ItemsDelta { throw .network }
    func me() async throws(RemoteError) -> (UserInfo, HouseholdInfo?) { throw .network }
    func household() async throws(RemoteError) -> HouseholdInfo { throw .network }
    func signUp(email: String, password: String, name: String, deviceName: String?) async throws(RemoteError) -> AuthSession { throw .network }
    func signIn(email: String, password: String, deviceName: String?) async throws(RemoteError) -> AuthSession { throw .network }
    func signOut() async throws(RemoteError) { throw .network }
    func deleteAccount() async throws(RemoteError) { throw .network }
    func sessions() async throws(RemoteError) -> [SessionEntry] { throw .network }
    func deleteSession(_ id: String) async throws(RemoteError) { throw .network }
    func createHousehold(name: String) async throws(RemoteError) -> HouseholdInfo { throw .network }
    func createInvite() async throws(RemoteError) -> InviteInfo { throw .network }
    func joinHousehold(code: String) async throws(RemoteError) -> HouseholdInfo { throw .network }
    func leaveHousehold() async throws(RemoteError) { throw .network }
    func createList(name: String) async throws(RemoteError) -> ListInfo { throw .network }
    func updateList(id: String, name: String?, makeDefault: Bool) async throws(RemoteError) -> ListInfo { throw .network }
    func deleteList(id: String) async throws(RemoteError) { throw .network }
    func createItem(listId: String, name: String, quantity: Int, category: ItemCategory?) async throws(RemoteError) -> CachedItem { throw .network }
    func updateItem(id: String, patch: ItemPatch) async throws(RemoteError) -> CachedItem { throw .network }
    func deleteItem(id: String) async throws(RemoteError) { throw .network }
    func clearChecked(listId: String) async throws(RemoteError) -> [String] { throw .network }
    func suggestions(query: String) async throws(RemoteError) -> [SuggestionInfo] { throw .network }
    func scanHistory(limit: Int) async throws(RemoteError) -> [HistoryEntry] { throw .network }
    func unknownProducts() async throws(RemoteError) -> [UnknownProductInfo] { throw .network }
    func product(ean: String) async throws(RemoteError) -> CachedProduct { throw .network }
    func overrideProduct(ean: String, name: String, category: ItemCategory?) async throws(RemoteError) -> CachedProduct { throw .network }
    func registerPushToken(_ token: String) async throws(RemoteError) { throw .network }
    func deletePushToken(_ token: String) async throws(RemoteError) { throw .network }
    func events() -> AsyncThrowingStream<ServerEvent, any Error> { AsyncThrowingStream { $0.finish(throwing: RemoteError.network) } }
}
