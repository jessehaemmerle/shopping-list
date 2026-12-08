import EinkaufCore
import Foundation

/// The four offline tables of SPEC §7 (`pending_scans`, `pending_item_changes`,
/// `cached_items`, `cached_products`) plus sync cursors and the list cache.
///
/// iOS 16 is the minimum (CLAUDE.md), SwiftData needs iOS 17: the tables are
/// kept as one JSON file in Application Support (complete file protection
/// until first unlock), see docs/DECISIONS.md. All access goes through this
/// actor, so writes are serialized.
public actor LocalStore {
    struct Tables: Codable {
        var pendingScans: [PendingScan] = []
        var pendingItemChanges: [ItemChange] = []
        var cachedItems: [String: CachedItem] = [:]
        var cachedProducts: [String: CachedProduct] = [:]
        var cursors: [String: String] = [:]
        var lists: [ListInfo] = []
    }

    private var tables: Tables
    private let file: URL?
    private var observers: [UUID: AsyncStream<Void>.Continuation] = [:]

    /// `file == nil` keeps everything in memory (tests, previews).
    public init(file: URL?) {
        self.file = file
        if let file, let data = try? Data(contentsOf: file), let decoded = try? JSONDecoder().decode(Tables.self, from: data) {
            tables = decoded
        } else {
            tables = Tables()
        }
    }

    public static func defaultFile() -> URL {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir.appendingPathComponent("einkauf-store.json")
    }

    /// Emits after every change (the app re-reads what it shows).
    public func changes() -> AsyncStream<Void> {
        let id = UUID()
        let (stream, continuation) = AsyncStream<Void>.makeStream(bufferingPolicy: .bufferingNewest(1))
        observers[id] = continuation
        continuation.onTermination = { [weak self] _ in
            Task { await self?.removeObserver(id) }
        }
        return stream
    }

    private func removeObserver(_ id: UUID) {
        observers[id] = nil
    }

    private func commit() {
        if let file, let data = try? JSONEncoder().encode(tables) {
            #if os(iOS)
            try? data.write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            #else
            try? data.write(to: file, options: [.atomic])
            #endif
        }
        for continuation in observers.values { continuation.yield() }
    }

    // MARK: pending_scans

    public func addScan(_ scan: PendingScan) {
        guard !tables.pendingScans.contains(where: { $0.clientEventId == scan.clientEventId }) else { return }
        tables.pendingScans.append(scan)
        commit()
    }

    public func pendingScans() -> [PendingScan] { tables.pendingScans.sorted { $0.scannedAt < $1.scannedAt } }

    public func removeScans(_ ids: Set<String>) {
        tables.pendingScans.removeAll { ids.contains($0.clientEventId) }
        commit()
    }

    /// Returns true when the scan was still waiting (undo while offline).
    public func removeScanIfPending(_ id: String) -> Bool {
        let before = tables.pendingScans.count
        tables.pendingScans.removeAll { $0.clientEventId == id }
        let removed = tables.pendingScans.count < before
        if removed { commit() }
        return removed
    }

    // MARK: pending_item_changes

    public func addChange(_ change: ItemChange) {
        tables.pendingItemChanges.append(change)
        commit()
    }

    public func pendingChanges() -> [ItemChange] { tables.pendingItemChanges }

    public func removeChanges(for itemId: String) {
        tables.pendingItemChanges.removeAll { $0.itemId == itemId }
        commit()
    }

    /// Removes the first `count` queued changes of an item (the ones a flush
    /// sent). Later changes were appended behind them and stay queued.
    public func removeChanges(for itemId: String, first count: Int) {
        var left = count
        tables.pendingItemChanges.removeAll { change in
            guard left > 0, change.itemId == itemId else { return false }
            left -= 1
            return true
        }
        commit()
    }

    /// Moves the remaining changes of an item onto the server version just received.
    public func rebaseChanges(for itemId: String, version: Int) {
        for i in tables.pendingItemChanges.indices where tables.pendingItemChanges[i].itemId == itemId {
            tables.pendingItemChanges[i].baseVersion = version
        }
        commit()
    }

    /// Optimistic edit in one step: reads the current row (not a stale UI
    /// copy), applies the edited fields and queues one change. Returns false
    /// when nothing changed or the item is unknown.
    public func applyLocal(itemId: String, status: ItemStatus?, quantity: Int?, name: String?, changedAt: Double) -> Bool {
        guard var item = tables.cachedItems[itemId] else { return false }
        let st = status.flatMap { $0 == item.status ? nil : $0 }
        let q = quantity.flatMap { $0 == item.quantity ? nil : $0 }
        let n = name.flatMap { $0.isEmpty || $0 == item.name ? nil : $0 }
        guard st != nil || q != nil || n != nil else { return false }
        if let st { item.status = st }
        if let q { item.quantity = q }
        if let n {
            item.name = n
            item.needsName = false
        }
        tables.cachedItems[itemId] = item
        tables.pendingItemChanges.append(ItemChange(itemId: itemId, baseVersion: item.version, status: st, quantity: q, name: n, changedAt: changedAt))
        commit()
        return true
    }

    /// Writes server state and re-applies changes still queued for those
    /// items, so a sync answer or live event never reverts an unsent tap.
    public func upsertKeepingLocal(_ items: [CachedItem]) {
        guard !items.isEmpty else { return }
        for item in items { tables.cachedItems[item.id] = item }
        reapplyPending(Set(items.map(\.id)))
        commit()
    }

    /// Re-applies queued changes (all items when `ids` is nil).
    public func reapplyPendingChanges(_ ids: Set<String>? = nil) {
        reapplyPending(ids)
        commit()
    }

    private func reapplyPending(_ ids: Set<String>?) {
        let pending = tables.pendingItemChanges.filter { ids == nil || ids!.contains($0.itemId) }
        for change in ItemSync.coalesce(pending) {
            guard var cached = tables.cachedItems[change.itemId] else { continue }
            let applied = ItemSync.applyLocally(cached.state, change)
            cached.status = applied.status
            cached.quantity = applied.quantity
            cached.name = applied.name
            tables.cachedItems[change.itemId] = cached
        }
    }

    // MARK: cached_items

    public func items(in listId: String) -> [CachedItem] { tables.cachedItems.values.filter { $0.listId == listId } }

    public func item(_ id: String) -> CachedItem? { tables.cachedItems[id] }

    public func upsert(_ items: [CachedItem]) {
        for item in items { tables.cachedItems[item.id] = item }
        commit()
    }

    public func deleteItems(_ ids: [String]) {
        for id in ids { tables.cachedItems[id] = nil }
        commit()
    }

    public func replaceItems(in listId: String, with items: [CachedItem]) {
        tables.cachedItems = tables.cachedItems.filter { $0.value.listId != listId }
        for item in items { tables.cachedItems[item.id] = item }
        commit()
    }

    public func openCount() -> Int { tables.cachedItems.values.filter { $0.status == .open }.count }

    // MARK: cached_products

    public func product(_ ean: String) -> CachedProduct? { tables.cachedProducts[ean] }

    public func upsert(product: CachedProduct) {
        tables.cachedProducts[product.ean] = product
        commit()
    }

    // MARK: cursors and lists

    public func cursor(_ listId: String) -> String? { tables.cursors[listId] }

    public func setCursor(_ listId: String, _ cursor: String?) {
        tables.cursors[listId] = cursor
        commit()
    }

    public func lists() -> [ListInfo] { tables.lists }

    public func setLists(_ lists: [ListInfo]) {
        tables.lists = lists
        commit()
    }

    /// Sign-out, account deletion, household change.
    public func clearAll() {
        tables = Tables()
        commit()
    }
}
