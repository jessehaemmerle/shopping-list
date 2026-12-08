import EinkaufCore
import XCTest

final class RulesTests: XCTestCase {
    func testDuplicateFilterIgnoresSameCodeWhileInView() {
        var filter = DuplicateScanFilter()
        XCTAssertTrue(filter.accept("4012345678901", now: 0))
        XCTAssertFalse(filter.accept("4012345678901", now: 1.5))
        XCTAssertFalse(filter.accept("4012345678901", now: 3.0), "window restarts while the code stays in view")
        XCTAssertTrue(filter.accept("96385074", now: 3.1), "another code is accepted at once")
        XCTAssertTrue(filter.accept("4012345678901", now: 3.2))
        filter.reset()
        XCTAssertTrue(filter.accept("4012345678901", now: 3.3))
    }

    func testBatchesOf100() {
        let batches = ScanBatching.batches(Array(0 ..< 250))
        XCTAssertEqual(batches.map(\.count), [100, 100, 50])
        XCTAssertTrue(ScanBatching.isFinal("not_on_list"))
        XCTAssertFalse(ScanBatching.isFinal("pending"))
    }

    func testCheckedWinsQuantityFromServer() {
        let local = ItemChange(itemId: "a", baseVersion: 1, status: .checked, changedAt: 5)
        let server = ItemState(id: "a", version: 3, status: .open, quantity: 7, name: "Milch")
        XCTAssertEqual(ItemSync.resolveConflict(local: local, server: server), .retry(ItemChange(itemId: "a", baseVersion: 3, status: .checked, changedAt: 5)))
        let qty = ItemChange(itemId: "a", baseVersion: 1, quantity: 2, changedAt: 5)
        XCTAssertEqual(ItemSync.resolveConflict(local: qty, server: server), .takeServer)
        let alreadyChecked = ItemState(id: "a", version: 3, status: .checked, quantity: 7, name: "Milch")
        XCTAssertEqual(ItemSync.resolveConflict(local: local, server: alreadyChecked), .takeServer)
    }

    func testCoalesceKeepsFirstBaseVersionAndLatestValues() {
        let merged = ItemSync.coalesce([
            ItemChange(itemId: "a", baseVersion: 1, status: .checked, changedAt: 1),
            ItemChange(itemId: "b", baseVersion: 4, quantity: 2, changedAt: 2),
            ItemChange(itemId: "a", baseVersion: 2, quantity: 3, changedAt: 3),
            ItemChange(itemId: "a", baseVersion: 2, status: .open, changedAt: 4),
        ])
        XCTAssertEqual(merged.count, 2)
        XCTAssertEqual(merged[0], ItemChange(itemId: "a", baseVersion: 1, status: .open, quantity: 3, changedAt: 4))
    }

    func testShopOrderAndCheckedAtBottom() {
        struct Row { let name: String; let category: ItemCategory; let status: ItemStatus }
        let rows = [
            Row(name: "Spülmittel", category: .drogerie, status: .open),
            Row(name: "Zucchini", category: .obstGemuese, status: .open),
            Row(name: "Äpfel", category: .obstGemuese, status: .open),
            Row(name: "Milch", category: .milchprodukte, status: .checked),
        ]
        let order = ListLayout.shoppingOrder(rows, category: \.category, status: \.status, name: \.name).map(\.name)
        XCTAssertEqual(order, ["Äpfel", "Zucchini", "Spülmittel", "Milch"])
        let groups = ListLayout.groupOpen(rows, category: \.category, status: \.status, name: \.name)
        XCTAssertEqual(groups.map(\.category), [.obstGemuese, .drogerie])
        XCTAssertEqual(ItemCategory(apiValue: "unbekannt"), .sonstiges)
    }
}
