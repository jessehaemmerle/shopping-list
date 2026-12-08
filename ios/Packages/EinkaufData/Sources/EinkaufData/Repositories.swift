import EinkaufCore
import Foundation

/// Schedules a sync for later (BGAppRefreshTask / network back on iOS).
public protocol SyncScheduler: Sendable {
    func schedule()
}

/// Sends queued work right away when possible and hands over to the
/// scheduler otherwise (SPEC §7: "sofort, sonst bei Netzrückkehr").
public final class SyncCoordinator: Sendable {
    public let engine: SyncEngine
    private let scheduler: any SyncScheduler
    private let offlineState = OfflineState()

    public init(engine: SyncEngine, scheduler: any SyncScheduler) {
        self.engine = engine
        self.scheduler = scheduler
    }

    /// True after the last attempt failed for network reasons.
    public func isOffline() async -> Bool { await offlineState.value }

    public func offlineChanges() async -> AsyncStream<Bool> { await offlineState.stream() }

    @discardableResult
    public func kick() -> Task<Void, Never> {
        Task {
            let a = await engine.flushScans()
            let b = await engine.flushChanges()
            let failed = a == .retry || b == .retry
            await offlineState.set(failed)
            if failed { scheduler.schedule() }
        }
    }

    /// Full sync of the given lists (background refresh, pull-to-refresh, app start).
    @discardableResult
    public func syncNow(listIds: [String]) async -> SyncOutcome {
        let outcome = await engine.syncAll(listIds: listIds)
        await offlineState.set(outcome == .retry)
        if outcome == .retry { scheduler.schedule() }
        return outcome
    }
}

actor OfflineState {
    private(set) var value = false
    private var continuations: [UUID: AsyncStream<Bool>.Continuation] = [:]

    func set(_ new: Bool) {
        guard new != value else { return }
        value = new
        for c in continuations.values { c.yield(new) }
    }

    func stream() -> AsyncStream<Bool> {
        let id = UUID()
        let (stream, continuation) = AsyncStream<Bool>.makeStream(bufferingPolicy: .bufferingNewest(1))
        continuation.yield(value)
        continuations[id] = continuation
        continuation.onTermination = { [weak self] _ in Task { await self?.remove(id) } }
        return stream
    }

    private func remove(_ id: UUID) { continuations[id] = nil }
}

public final class ListRepository: Sendable {
    private let api: any RemoteAPI
    private let store: LocalStore
    private let sync: SyncCoordinator
    private let now: @Sendable () -> Date

    public init(api: any RemoteAPI, store: LocalStore, sync: SyncCoordinator, now: @escaping @Sendable () -> Date = Date.init) {
        self.api = api
        self.store = store
        self.sync = sync
        self.now = now
    }

    /// Lists from the server, the last known ones when offline.
    public func refreshLists() async throws(RemoteError) -> [ListInfo] {
        do {
            let lists = try await api.lists()
            await store.setLists(lists)
            return lists
        } catch let error {
            guard error == .network else { throw error }
            return await store.lists()
        }
    }

    public func cachedLists() async -> [ListInfo] { await store.lists() }

    public func items(in listId: String) async -> [CachedItem] { await store.items(in: listId) }

    public func sync(listIds: [String]) async -> SyncOutcome { await sync.syncNow(listIds: listIds) }

    /// Optimistic local change, sent now or later (SPEC §5.4).
    public func setStatus(_ item: CachedItem, _ status: ItemStatus) async {
        guard item.status != status else { return }
        var copy = item
        copy.status = status
        await store.upsert([copy])
        await store.addChange(ItemChange(itemId: item.id, baseVersion: item.version, status: status, changedAt: now().timeIntervalSince1970))
        sync.kick()
    }

    public func setQuantity(_ item: CachedItem, _ quantity: Int) async {
        let q = min(max(quantity, 1), 999)
        var copy = item
        copy.quantity = q
        await store.upsert([copy])
        await store.addChange(ItemChange(itemId: item.id, baseVersion: item.version, quantity: q, changedAt: now().timeIntervalSince1970))
        sync.kick()
    }

    public func rename(_ item: CachedItem, _ name: String) async {
        let n = String(name.trimmingCharacters(in: .whitespacesAndNewlines).prefix(200))
        guard !n.isEmpty else { return }
        var copy = item
        copy.name = n
        copy.needsName = false
        await store.upsert([copy])
        await store.addChange(ItemChange(itemId: item.id, baseVersion: item.version, name: n, changedAt: now().timeIntervalSince1970))
        sync.kick()
    }

    /// Deleting needs the network (no tombstone queue on the device); restores the row on failure.
    public func delete(_ item: CachedItem) async throws(RemoteError) {
        await store.deleteItems([item.id])
        do {
            try await api.deleteItem(id: item.id)
        } catch let error {
            if error.status != 404 {
                await store.upsert([item])
                throw error
            }
        }
        await store.removeChanges(for: item.id)
    }

    @discardableResult
    public func add(listId: String, name: String, quantity: Int, category: ItemCategory?) async throws(RemoteError) -> CachedItem {
        let item = try await api.createItem(listId: listId, name: name.trimmingCharacters(in: .whitespacesAndNewlines), quantity: min(max(quantity, 1), 999), category: category)
        await store.upsert([item])
        return item
    }

    public func suggestions(_ query: String) async throws(RemoteError) -> [SuggestionInfo] {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty else { return [] }
        return try await api.suggestions(query: q)
    }

    public func clearChecked(listId: String) async throws(RemoteError) {
        let deleted = try await api.clearChecked(listId: listId)
        await store.deleteItems(deleted)
    }

    public func createList(name: String) async throws(RemoteError) -> ListInfo {
        let list = try await api.createList(name: name.trimmingCharacters(in: .whitespacesAndNewlines))
        _ = try await refreshLists()
        return list
    }

    public func renameList(id: String, name: String) async throws(RemoteError) {
        _ = try await api.updateList(id: id, name: name.trimmingCharacters(in: .whitespacesAndNewlines), makeDefault: false)
        _ = try await refreshLists()
    }

    public func makeDefault(id: String) async throws(RemoteError) {
        _ = try await api.updateList(id: id, name: nil, makeDefault: true)
        _ = try await refreshLists()
    }

    public func deleteList(id: String) async throws(RemoteError) {
        try await api.deleteList(id: id)
        await store.replaceItems(in: id, with: [])
        await store.setCursor(id, nil)
        _ = try await refreshLists()
    }

    /// Applies a live event (SSE) to the cache; stale versions are ignored.
    public func applyRemote(_ item: CachedItem) async {
        if let local = await store.item(item.id), local.version > item.version { return }
        var fresh = item
        // A change that is still queued stays visible until it is sent.
        for change in ItemSync.coalesce(await store.pendingChanges()) where change.itemId == item.id {
            let applied = ItemSync.applyLocally(fresh.state, change)
            fresh.status = applied.status
            fresh.quantity = applied.quantity
            fresh.name = applied.name
        }
        await store.upsert([fresh])
    }

    public func applyRemoteDelete(_ id: String) async {
        await store.deleteItems([id])
    }
}

/// What the device knows about a scan right away.
public struct LocalScan: Equatable, Sendable {
    public init(clientEventId: String, ean: String, add: Bool, quantity: Int, cached: CachedProduct?) {
        self.clientEventId = clientEventId
        self.ean = ean
        self.add = add
        self.quantity = quantity
        self.cached = cached
    }

    public var clientEventId: String
    public var ean: String
    public var add: Bool
    public var quantity: Int
    public var cached: CachedProduct?
}

public enum ScanUndo: Equatable, Sendable {
    case undone
    case expired
}

public final class ScanRepository: Sendable {
    private let api: any RemoteAPI
    private let store: LocalStore
    private let sync: SyncCoordinator
    private let now: @Sendable () -> Date

    public init(api: any RemoteAPI, store: LocalStore, sync: SyncCoordinator, now: @escaping @Sendable () -> Date = Date.init) {
        self.api = api
        self.store = store
        self.sync = sync
        self.now = now
    }

    public func results() async -> AsyncStream<ScanOutcome> { await sync.engine.scanResults() }

    public func pendingCount() async -> Int { await store.pendingScans().count }

    /// Queues a normalized EAN (SPEC §7: always `pending_scans` first) and starts sending.
    @discardableResult
    public func submit(ean: String, add: Bool, quantity: Int, listId: String?, clientEventId: String = UUID().uuidString.lowercased()) async -> LocalScan {
        let scan = PendingScan(clientEventId: clientEventId, ean: ean, add: add, quantity: min(max(quantity, 1), 99), scannedAt: now(), listId: listId)
        await store.addScan(scan)
        sync.kick()
        return LocalScan(clientEventId: scan.clientEventId, ean: ean, add: add, quantity: scan.quantity, cached: await store.product(ean))
    }

    public func undo(_ clientEventId: String) async throws(RemoteError) -> ScanUndo {
        if await sync.engine.cancelPending(clientEventId) { return .undone }
        do {
            let outcome = try await api.undoScan(clientEventId: clientEventId)
            if let item = outcome.item { await store.upsert([item]) }
            if let id = outcome.deletedItemId { await store.deleteItems([id]) }
            return .undone
        } catch let error {
            if error.status == 409 || error.status == 404 { return .expired }
            throw error
        }
    }

    public func history() async throws(RemoteError) -> [HistoryEntry] { try await api.scanHistory(limit: 50) }

    public func cachedProduct(_ ean: String) async -> CachedProduct? { await store.product(ean) }
}

public final class ProductRepository: Sendable {
    private let api: any RemoteAPI
    private let store: LocalStore

    public init(api: any RemoteAPI, store: LocalStore) {
        self.api = api
        self.store = store
    }

    public func unknown() async throws(RemoteError) -> [UnknownProductInfo] { try await api.unknownProducts() }

    @discardableResult
    public func name(ean: String, name: String, category: ItemCategory?) async throws(RemoteError) -> CachedProduct {
        let product = try await api.overrideProduct(ean: ean, name: name.trimmingCharacters(in: .whitespacesAndNewlines), category: category)
        await store.upsert(product: product)
        return product
    }
}

public final class PushRepository: Sendable {
    private let api: any RemoteAPI
    private let session: SessionStore

    public init(api: any RemoteAPI, session: SessionStore) {
        self.api = api
        self.session = session
    }

    /// Registers the APNs token (hex); called at start and whenever it changes.
    public func register(_ token: String) async {
        session.setPushToken(token)
        guard session.isSignedIn else { return }
        try? await api.registerPushToken(token)
    }

    /// Server-side push tokens belong to a session; a new sign-in needs the device token again.
    public func registerStored() async {
        if let token = session.state.pushToken { await register(token) }
    }
}
