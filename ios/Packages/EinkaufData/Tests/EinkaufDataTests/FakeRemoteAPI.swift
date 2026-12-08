import EinkaufCore
@testable import EinkaufData
import Foundation

/// In-memory server with the backend's rules that matter for sync:
/// idempotent scans by client_event_id, item versions, 409 with the current item.
final class FakeRemoteAPI: RemoteAPI, @unchecked Sendable {
    private let lock = NSLock()
    var online = true
    /// Process the next submitScans call, then fail as if the response was lost.
    var loseNextScanResponse = false
    var receivedEvents: [ScanEventPayload] = []
    var processedIds: [String] = []
    var serverItems: [String: CachedItem] = [:]
    var patches: [(String, ItemPatch)] = []
    var cursorCounter = 0
    var undone: Set<String> = []
    var scanCalls = 0
    /// Runs once while a PATCH is "in flight" (simulates a tap during the request).
    var duringPatch: (@Sendable () async -> Void)?

    func locked<T>(_ body: () -> T) -> T { lock.withLock(body) }

    private func check() throws(RemoteError) {
        if !locked({ online }) { throw .network }
    }

    // MARK: Scans

    func submitScans(_ events: [ScanEventPayload]) async throws(RemoteError) -> [ScanOutcome] {
        try check()
        // Give a parallel caller the chance to interleave (tests the engine lock).
        await Task.yield()
        let (outcomes, lose): ([ScanOutcome], Bool) = locked {
            scanCalls += 1
            receivedEvents += events
            var out: [ScanOutcome] = []
            for e in events {
                if processedIds.contains(e.clientEventId) {
                    out.append(ScanOutcome(clientEventId: e.clientEventId, status: .duplicate, item: nil, product: nil))
                    continue
                }
                processedIds.append(e.clientEventId)
                let id = "item-\(e.ean)"
                var item = serverItems[id] ?? CachedItem(id: id, listId: e.listId ?? "list-1", ean: e.ean, name: "Produkt \(e.ean)", quantity: 0, category: .vorrat, status: .open, version: 0, needsName: false)
                let existed = item.quantity > 0
                item.quantity += e.quantity
                item.version += 1
                serverItems[id] = item
                out.append(ScanOutcome(
                    clientEventId: e.clientEventId,
                    status: existed ? .incremented : .added,
                    item: item,
                    product: CachedProduct(ean: e.ean, name: item.name, category: .vorrat, needsName: false)
                ))
            }
            let lose = loseNextScanResponse
            loseNextScanResponse = false
            return (out, lose)
        }
        if lose { throw .network }
        return outcomes
    }

    func undoScan(clientEventId: String) async throws(RemoteError) -> UndoOutcome {
        try check()
        let ok: Bool = locked {
            guard processedIds.contains(clientEventId), !undone.contains(clientEventId) else { return false }
            undone.insert(clientEventId)
            return true
        }
        if !ok { throw .http(status: 409, code: "undo_expired") }
        return UndoOutcome(item: nil, deletedItemId: nil)
    }

    // MARK: Items

    func updateItem(id: String, patch: ItemPatch) async throws(RemoteError) -> CachedItem {
        try check()
        let hook: (@Sendable () async -> Void)? = locked {
            defer { duringPatch = nil }
            return duringPatch
        }
        if let hook { await hook() }
        let result: Result<CachedItem, RemoteError> = locked {
            patches.append((id, patch))
            guard var item = serverItems[id] else { return .failure(.http(status: 404, code: "not_found")) }
            if item.version != patch.version { return .failure(.conflict(item)) }
            if let s = patch.status { item.status = s }
            if let q = patch.quantity { item.quantity = q }
            if let n = patch.name { item.name = n }
            item.version += 1
            serverItems[id] = item
            return .success(item)
        }
        return try result.get()
    }

    func items(listId: String, since: String?) async throws(RemoteError) -> ItemsDelta {
        try check()
        return locked {
            cursorCounter += 1
            let items = serverItems.values.filter { $0.listId == listId }.sorted { $0.id < $1.id }
            return ItemsDelta(items: items, deleted: [], cursor: "v1.\(cursorCounter).0", reset: false)
        }
    }

    func deleteItem(id: String) async throws(RemoteError) {
        try check()
        locked { serverItems[id] = nil }
    }

    // MARK: Not used by these tests

    func signUp(email: String, password: String, name: String, deviceName: String?) async throws(RemoteError) -> AuthSession { throw .network }
    func signIn(email: String, password: String, deviceName: String?) async throws(RemoteError) -> AuthSession { throw .network }
    func signOut() async throws(RemoteError) {}
    func me() async throws(RemoteError) -> (UserInfo, HouseholdInfo?) { throw .network }
    func deleteAccount() async throws(RemoteError) {}
    func sessions() async throws(RemoteError) -> [SessionEntry] { [] }
    func deleteSession(_ id: String) async throws(RemoteError) {}
    func createHousehold(name: String) async throws(RemoteError) -> HouseholdInfo { throw .network }
    func household() async throws(RemoteError) -> HouseholdInfo { throw .network }
    func createInvite() async throws(RemoteError) -> InviteInfo { throw .network }
    func joinHousehold(code: String) async throws(RemoteError) -> HouseholdInfo { throw .network }
    func leaveHousehold() async throws(RemoteError) {}
    func lists() async throws(RemoteError) -> [ListInfo] {
        try check()
        return [ListInfo(id: "list-1", name: "Einkaufsliste", isDefault: true, openCount: 0)]
    }
    func createList(name: String) async throws(RemoteError) -> ListInfo { throw .network }
    func updateList(id: String, name: String?, makeDefault: Bool) async throws(RemoteError) -> ListInfo { throw .network }
    func deleteList(id: String) async throws(RemoteError) {}
    func createItem(listId: String, name: String, quantity: Int, category: ItemCategory?) async throws(RemoteError) -> CachedItem { throw .network }
    func clearChecked(listId: String) async throws(RemoteError) -> [String] { [] }
    func suggestions(query: String) async throws(RemoteError) -> [SuggestionInfo] { [] }
    func scanHistory(limit: Int) async throws(RemoteError) -> [HistoryEntry] { [] }
    func unknownProducts() async throws(RemoteError) -> [UnknownProductInfo] { [] }
    func product(ean: String) async throws(RemoteError) -> CachedProduct { throw .http(status: 404, code: "not_found") }
    func overrideProduct(ean: String, name: String, category: ItemCategory?) async throws(RemoteError) -> CachedProduct { throw .network }
    func registerPushToken(_ token: String) async throws(RemoteError) {}
    func deletePushToken(_ token: String) async throws(RemoteError) {}
    func events() -> AsyncThrowingStream<ServerEvent, any Error> { AsyncThrowingStream { $0.finish() } }
}

final class RecordingScheduler: SyncScheduler, @unchecked Sendable {
    private let lock = NSLock()
    private var count = 0
    var scheduled: Int { lock.withLock { count } }
    func schedule() { lock.withLock { count += 1 } }
}
