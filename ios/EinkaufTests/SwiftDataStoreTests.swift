import EinkaufCore
import EinkaufData
import XCTest

/// The SwiftData backend is Apple-only, so the Linux package tests cannot
/// cover it: these run with the app tests in the simulator.
final class SwiftDataStoreTests: XCTestCase {
    private var url: URL!

    override func setUp() {
        url = FileManager.default.temporaryDirectory.appendingPathComponent("store-\(UUID().uuidString).store")
    }

    private func item(_ id: String, status: ItemStatus = .open, quantity: Int = 1) -> CachedItem {
        CachedItem(id: id, listId: "l1", ean: "4012345678901", name: "Milch \(id)", quantity: quantity, category: .milchprodukte, status: status, version: 3, needsName: false)
    }

    func testAllTablesSurviveARestart() async {
        let first = LocalStore(storage: .swiftData(url))
        let scan = PendingScan(ean: "4012345678901", add: true, quantity: 2, listId: "l1")
        await first.addScan(scan)
        await first.upsert([item("a"), item("b")])
        await first.upsert(product: CachedProduct(ean: "4012345678901", name: "Milch", category: .milchprodukte, needsName: false))
        _ = await first.applyLocal(itemId: "a", status: .checked, quantity: nil, name: nil, changedAt: 1)
        _ = await first.applyLocal(itemId: "a", status: nil, quantity: 4, name: nil, changedAt: 2)
        await first.setCursor("l1", "cursor-7")
        await first.setLists([ListInfo(id: "l1", name: "Haushalt", isDefault: true, openCount: 1)])

        let second = LocalStore(storage: .swiftData(url))
        let scans = await second.pendingScans()
        XCTAssertEqual(scans, [scan])
        let changes = await second.pendingChanges()
        XCTAssertEqual(changes.map(\.changedAt), [1, 2], "queue order is kept")
        let a = await second.item("a")
        XCTAssertEqual(a?.status, .checked)
        XCTAssertEqual(a?.quantity, 4)
        let b = await second.item("b")
        XCTAssertEqual(b, item("b"))
        let product = await second.product("4012345678901")
        XCTAssertEqual(product?.name, "Milch")
        let cursor = await second.cursor("l1")
        XCTAssertEqual(cursor, "cursor-7")
        let lists = await second.lists()
        XCTAssertEqual(lists.map(\.name), ["Haushalt"])
    }

    func testDeletionsArePersisted() async {
        let first = LocalStore(storage: .swiftData(url))
        let scan = PendingScan(ean: "4012345678901", add: true, quantity: 1, listId: nil)
        await first.addScan(scan)
        await first.upsert([item("a"), item("b")])
        await first.removeScans([scan.clientEventId])
        await first.deleteItems(["a"])

        let second = LocalStore(storage: .swiftData(url))
        let scans = await second.pendingScans()
        XCTAssertTrue(scans.isEmpty)
        let ids = await second.items(in: "l1").map(\.id)
        XCTAssertEqual(ids, ["b"])

        await second.clearAll()
        let third = LocalStore(storage: .swiftData(url))
        let count = await third.items(in: "l1").count
        XCTAssertEqual(count, 0)
    }

    func testAnUnreadableStoreStartsEmpty() async throws {
        try Data("not a database".utf8).write(to: url)
        let store = LocalStore(storage: .swiftData(url))
        await store.upsert([item("a")])
        let count = await store.items(in: "l1").count
        XCTAssertEqual(count, 1)
    }
}
