#if DEBUG
import EinkaufCore
import EinkaufData
import Foundation

/// Offline stand-in for the backend in UI tests (launch argument `-uiTest`).
final class UITestRemoteAPI: RemoteAPI, @unchecked Sendable {
    private let lock = NSLock()
    private var items: [String: CachedItem] = [:]
    private var version = 0

    func submitScans(_ events: [ScanEventPayload]) async throws(RemoteError) -> [ScanOutcome] {
        lock.withLock {
            events.map { e in
                version += 1
                var item = items[e.ean] ?? CachedItem(id: UUID().uuidString.lowercased(), listId: "list-1", ean: e.ean, name: "Testmilch", quantity: 0, category: .milchprodukte, status: .open, version: 0, needsName: false)
                item.quantity += e.quantity
                item.version = version
                items[e.ean] = item
                return ScanOutcome(clientEventId: e.clientEventId, status: item.quantity == e.quantity ? .added : .incremented, item: item, product: CachedProduct(ean: e.ean, name: item.name, category: item.category, needsName: false))
            }
        }
    }

    func undoScan(clientEventId: String) async throws(RemoteError) -> UndoOutcome { UndoOutcome(item: nil, deletedItemId: nil) }
    func lists() async throws(RemoteError) -> [ListInfo] { [ListInfo(id: "list-1", name: "Einkaufsliste", isDefault: true, openCount: items.count)] }
    func items(listId: String, since: String?) async throws(RemoteError) -> ItemsDelta {
        lock.withLock { ItemsDelta(items: Array(items.values), deleted: [], cursor: "v1.\(version).0", reset: true) }
    }
    func me() async throws(RemoteError) -> (UserInfo, HouseholdInfo?) {
        (UserInfo(id: "u1", email: "test@example.at", name: "Test"), HouseholdInfo(id: "h1", name: "Test", isOwner: true, members: []))
    }
    func household() async throws(RemoteError) -> HouseholdInfo { HouseholdInfo(id: "h1", name: "Test", isOwner: true, members: []) }

    func signUp(email: String, password: String, name: String, deviceName: String?) async throws(RemoteError) -> AuthSession { throw .network }
    func signIn(email: String, password: String, deviceName: String?) async throws(RemoteError) -> AuthSession { throw .network }
    func signOut() async throws(RemoteError) {}
    func deleteAccount() async throws(RemoteError) {}
    func sessions() async throws(RemoteError) -> [SessionEntry] { [] }
    func deleteSession(_ id: String) async throws(RemoteError) {}
    func createHousehold(name: String) async throws(RemoteError) -> HouseholdInfo { throw .network }
    func createInvite() async throws(RemoteError) -> InviteInfo { throw .network }
    func joinHousehold(code: String) async throws(RemoteError) -> HouseholdInfo { throw .network }
    func leaveHousehold() async throws(RemoteError) {}
    func createList(name: String) async throws(RemoteError) -> ListInfo { throw .network }
    func updateList(id: String, name: String?, makeDefault: Bool) async throws(RemoteError) -> ListInfo { throw .network }
    func deleteList(id: String) async throws(RemoteError) {}
    func createItem(listId: String, name: String, quantity: Int, category: ItemCategory?) async throws(RemoteError) -> CachedItem { throw .network }
    func updateItem(id: String, patch: ItemPatch) async throws(RemoteError) -> CachedItem { throw .network }
    func deleteItem(id: String) async throws(RemoteError) {}
    func clearChecked(listId: String) async throws(RemoteError) -> [String] { [] }
    func suggestions(query: String) async throws(RemoteError) -> [SuggestionInfo] { [] }
    func scanHistory(limit: Int) async throws(RemoteError) -> [HistoryEntry] { [] }
    func unknownProducts() async throws(RemoteError) -> [UnknownProductInfo] { [] }
    func product(ean: String) async throws(RemoteError) -> CachedProduct { throw .http(status: 404, code: "not_found") }
    func overrideProduct(ean: String, name: String, category: ItemCategory?) async throws(RemoteError) -> CachedProduct { throw .network }
    func registerPushToken(_ token: String) async throws(RemoteError) {}
    func deletePushToken(_ token: String) async throws(RemoteError) {}
    func events() -> AsyncThrowingStream<ServerEvent, any Error> { AsyncThrowingStream { _ in } }
}
#endif
