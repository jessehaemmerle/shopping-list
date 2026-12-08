import EinkaufCore
@testable import EinkaufData
import XCTest

final class SyncEngineTests: XCTestCase {
    private var api: FakeRemoteAPI!
    private var store: LocalStore!
    private var engine: SyncEngine!
    private var scheduler: RecordingScheduler!
    private var scans: ScanRepository!
    private var lists: ListRepository!

    override func setUp() {
        api = FakeRemoteAPI()
        store = LocalStore(file: nil)
        engine = SyncEngine(api: api, store: store)
        scheduler = RecordingScheduler()
        let sync = SyncCoordinator(engine: engine, scheduler: scheduler)
        scans = ScanRepository(api: api, store: store, sync: sync)
        lists = ListRepository(api: api, store: store, sync: sync)
    }

    private func queue(_ count: Int, ean: String = "4012345678901") async {
        for i in 0 ..< count {
            await store.addScan(PendingScan(ean: ean, add: true, quantity: 1, scannedAt: Date(timeIntervalSince1970: Double(i)), listId: "list-1"))
        }
    }

    /// SPEC §10 Phase 2: "10 Scans offline → nach Reconnect genau 10 Events, keine Duplikate".
    func testTenOfflineScansBecomeExactlyTenEvents() async {
        api.online = false
        await queue(10)
        let offline = await engine.flushScans()
        XCTAssertEqual(offline, .retry)
        let stillQueued = await store.pendingScans().count
        XCTAssertEqual(stillQueued, 10)

        api.online = true
        // Two triggers at once (network back + app resumed) must not double-send.
        // Local copy: the child tasks must not capture the (non-Sendable) test case.
        let engine = self.engine!
        async let a = engine.flushScans()
        async let b = engine.flushScans()
        let outcomes = await [a, b]
        XCTAssertEqual(outcomes, [.done, .done])

        XCTAssertEqual(api.receivedEvents.count, 10)
        XCTAssertEqual(Set(api.processedIds).count, 10)
        XCTAssertEqual(api.serverItems["item-4012345678901"]?.quantity, 10)
        let left = await store.pendingScans().count
        XCTAssertEqual(left, 0)
    }

    func testLostResponseIsResentWithTheSameIdsAndCountedOnce() async {
        await queue(3)
        api.loseNextScanResponse = true
        let first = await engine.flushScans()
        XCTAssertEqual(first, .retry)
        let second = await engine.flushScans()
        XCTAssertEqual(second, .done)
        XCTAssertEqual(api.receivedEvents.count, 6, "the same three events were sent twice")
        XCTAssertEqual(Set(api.receivedEvents.map(\.clientEventId)).count, 3)
        XCTAssertEqual(api.serverItems["item-4012345678901"]?.quantity, 3, "the server counted each event once")
    }

    func testBatchesHoldAtMostOneHundredEvents() async {
        await queue(250)
        let outcome = await engine.flushScans()
        XCTAssertEqual(outcome, .done)
        XCTAssertEqual(api.scanCalls, 3)
        XCTAssertEqual(api.receivedEvents.count, 250)
    }

    func testTapDuringAnInFlightPatchIsKeptRebasedAndSentNext() async {
        let item = CachedItem(id: "i1", listId: "list-1", ean: nil, name: "Milch", quantity: 1, category: .milchprodukte, status: .open, version: 1, needsName: false)
        api.serverItems["i1"] = item
        await store.upsert([item])
        // Store calls directly: a repository would also kick a background sync and race the test.
        _ = await store.applyLocal(itemId: "i1", status: .checked, quantity: nil, name: nil, changedAt: 1)
        // While the "check" is on its way, the user unchecks again.
        let store = self.store!
        api.duringPatch = { _ = await store.applyLocal(itemId: "i1", status: .open, quantity: nil, name: nil, changedAt: 2) }

        let first = await engine.flushChanges()
        XCTAssertEqual(first, .done)
        XCTAssertEqual(api.serverItems["i1"]?.status, .checked)
        let pending = await store.pendingChanges()
        XCTAssertEqual(pending.count, 1, "the later tap is still queued")
        XCTAssertEqual(pending.first?.baseVersion, 2, "and rebased onto the server version")
        let visible = await store.item("i1")
        XCTAssertEqual(visible?.status, .open, "the server answer does not revert the visible tap")

        let second = await engine.flushChanges()
        XCTAssertEqual(second, .done)
        XCTAssertEqual(api.serverItems["i1"]?.status, .open)
        XCTAssertEqual(api.serverItems["i1"]?.version, 3, "sent without a conflict")
        let left = await store.pendingChanges()
        XCTAssertTrue(left.isEmpty)
    }

    func testEditingNameAndQuantityQueuesOneChangeFromTheCurrentRow() async {
        let item = CachedItem(id: "i2", listId: "list-1", ean: nil, name: "Milch", quantity: 1, category: .milchprodukte, status: .open, version: 4, needsName: true)
        await store.upsert([item])
        api.online = false
        await lists.update("i2", quantity: 3, name: "Hafermilch")
        let row = await store.item("i2")
        XCTAssertEqual(row?.name, "Hafermilch")
        XCTAssertEqual(row?.quantity, 3)
        XCTAssertEqual(row?.needsName, false)
        let pending = await store.pendingChanges()
        XCTAssertEqual(pending.count, 1)
        XCTAssertEqual(pending.first?.baseVersion, 4)
    }

    func testCheckedWinsOverAConcurrentServerChange() async {
        let item = CachedItem(id: "i1", listId: "list-1", ean: nil, name: "Milch", quantity: 1, category: .milchprodukte, status: .open, version: 1, needsName: false)
        api.serverItems["i1"] = CachedItem(id: "i1", listId: "list-1", ean: nil, name: "Milch", quantity: 3, category: .milchprodukte, status: .open, version: 2, needsName: false)
        await store.upsert([item])
        api.online = false
        await lists.setStatus(item, .checked)
        try? await Task.sleep(for: .milliseconds(50))
        api.online = true

        let outcome = await engine.flushChanges()
        XCTAssertEqual(outcome, .done)
        XCTAssertEqual(api.serverItems["i1"]?.status, .checked, "checking off is never lost")
        XCTAssertEqual(api.serverItems["i1"]?.quantity, 3, "the other device's quantity stays")
        let pending = await store.pendingChanges()
        XCTAssertTrue(pending.isEmpty)
    }

    func testQuantityConflictTakesTheServerValue() async {
        let item = CachedItem(id: "i1", listId: "list-1", ean: nil, name: "Milch", quantity: 1, category: .milchprodukte, status: .open, version: 1, needsName: false)
        api.serverItems["i1"] = CachedItem(id: "i1", listId: "list-1", ean: nil, name: "Milch", quantity: 5, category: .milchprodukte, status: .open, version: 2, needsName: false)
        await store.upsert([item])
        api.online = false
        await lists.setQuantity(item, 2)
        try? await Task.sleep(for: .milliseconds(50))
        api.online = true

        _ = await engine.flushChanges()
        XCTAssertEqual(api.serverItems["i1"]?.quantity, 5)
        let cached = await store.item("i1")
        XCTAssertEqual(cached?.quantity, 5)
        XCTAssertEqual(cached?.version, 2)
    }

    func testOfflineCheckOffIsVisibleAndSchedulesASync() async {
        let item = CachedItem(id: "i1", listId: "list-1", ean: nil, name: "Brot", quantity: 1, category: .brotBackwaren, status: .open, version: 1, needsName: false)
        await store.upsert([item])
        api.online = false
        await lists.setStatus(item, .checked)
        let cached = await store.item("i1")
        XCTAssertEqual(cached?.status, .checked)
        for _ in 0 ..< 50 where scheduler.scheduled == 0 { try? await Task.sleep(for: .milliseconds(10)) }
        XCTAssertGreaterThan(scheduler.scheduled, 0)
    }

    func testPullKeepsQueuedLocalChangesVisible() async {
        api.serverItems["i1"] = CachedItem(id: "i1", listId: "list-1", ean: nil, name: "Brot", quantity: 1, category: .brotBackwaren, status: .open, version: 1, needsName: false)
        await store.addChange(ItemChange(itemId: "i1", baseVersion: 1, status: .checked, changedAt: 1))
        let outcome = await engine.pull(listId: "list-1")
        XCTAssertEqual(outcome, .done)
        let cached = await store.item("i1")
        XCTAssertEqual(cached?.status, .checked)
        let cursor = await store.cursor("list-1")
        XCTAssertNotNil(cursor)
    }

    func testUndoWhileOfflineRemovesTheQueuedScan() async {
        api.online = false
        let scan = await scans.submit(ean: "4012345678901", add: true, quantity: 1, listId: nil)
        try? await Task.sleep(for: .milliseconds(50))
        let result = try? await scans.undo(scan.clientEventId)
        XCTAssertEqual(result, .undone)
        let pending = await store.pendingScans()
        XCTAssertTrue(pending.isEmpty)
        api.online = true
        _ = await engine.flushScans()
        XCTAssertTrue(api.receivedEvents.isEmpty, "an undone offline scan never reaches the server")
    }

    func testUndoAfterTheWindowIsExpired() async {
        let scan = await scans.submit(ean: "4012345678901", add: true, quantity: 1, listId: nil)
        _ = await engine.flushScans()
        let first = try? await scans.undo(scan.clientEventId)
        XCTAssertEqual(first, .undone)
        let second = try? await scans.undo(scan.clientEventId)
        XCTAssertEqual(second, .expired)
    }

    func testScanResultsReachSubscribers() async {
        let results = await scans.results()
        await queue(1)
        _ = await engine.flushScans()
        var iterator = results.makeAsyncIterator()
        let first = await iterator.next()
        XCTAssertEqual(first?.status, .added)
        XCTAssertEqual(first?.product?.name, "Produkt 4012345678901")
    }

    func testStorePersistsAcrossInstances() async throws {
        let file = FileManager.default.temporaryDirectory.appendingPathComponent("einkauf-\(UUID().uuidString).json")
        defer { try? FileManager.default.removeItem(at: file) }
        let first = LocalStore(file: file)
        await first.addScan(PendingScan(ean: "96385074", add: false, quantity: 2, listId: nil))
        let second = LocalStore(file: file)
        let restored = await second.pendingScans()
        XCTAssertEqual(restored.map(\.ean), ["96385074"])
        XCTAssertEqual(restored.first?.add, false)
    }

    func testServerEventParsing() {
        let json = #"{"item":{"id":"1b4e28ba-2fa1-11d2-883f-0016d3cca427","list_id":"2b4e28ba-2fa1-11d2-883f-0016d3cca427","ean":null,"name":"Milch","quantity":2,"category":"milchprodukte","status":"open","checked_at":null,"added_by_user_id":null,"version":3,"needs_name":false,"created_at":"2026-12-08T10:00:00.000Z","updated_at":"2026-12-08T10:00:00.000Z"}}"#
        guard case let .itemUpserted(item)? = ServerEventParser.parse(event: "item.upserted", data: json) else {
            return XCTFail("item.upserted not parsed")
        }
        XCTAssertEqual(item.name, "Milch")
        XCTAssertEqual(item.category, .milchprodukte)
        XCTAssertEqual(ServerEventParser.parse(event: "ready", data: "{}"), .ready)
        XCTAssertEqual(
            ServerEventParser.parse(event: "list.changed", data: #"{"list_id":"l","deleted":true}"#),
            .listChanged(listId: "l", deleted: true)
        )
        XCTAssertNil(ServerEventParser.parse(event: "unknown", data: "{}"))
    }
}

final class ScanBannerRulesTests: XCTestCase {
    private let scan = LocalScan(clientEventId: "e1", ean: "4012345678901", add: true, quantity: 2, cached: nil)

    func testNoLocalBannerWithoutCachedProduct() {
        XCTAssertNil(ScanBannerRules.local(scan))
    }

    func testLocalBannerFromCache() {
        var s = scan
        s.cached = CachedProduct(ean: s.ean, name: "Milch", category: .milchprodukte, needsName: false)
        XCTAssertEqual(ScanBannerRules.local(s), .added(name: "Milch", quantity: 2))
        s.add = false
        XCTAssertEqual(ScanBannerRules.local(s), .removed(name: "Milch"))
        s.add = true
        s.cached?.needsName = true
        XCTAssertEqual(ScanBannerRules.local(s), .unknown(quantity: 2))
    }

    func testServerBannerShowsMergedQuantity() {
        let item = CachedItem(id: "i", listId: "l", ean: scan.ean, name: "Milch", quantity: 5, category: .milchprodukte, status: .open, version: 2, needsName: false)
        let outcome = ScanOutcome(clientEventId: "e1", status: .incremented, item: item, product: nil)
        XCTAssertEqual(ScanBannerRules.server(outcome, scan: scan), .added(name: "Milch", quantity: 5))
        XCTAssertNil(ScanBannerRules.server(ScanOutcome(clientEventId: "e1", status: .duplicate, item: nil, product: nil), scan: scan))
        let notOnList = ScanBannerRules.server(ScanOutcome(clientEventId: "e1", status: .notOnList, item: nil, product: nil), scan: scan)
        XCTAssertEqual(notOnList, .notOnList(name: scan.ean))
        XCTAssertEqual(notOnList?.undoable, false)
    }
}
