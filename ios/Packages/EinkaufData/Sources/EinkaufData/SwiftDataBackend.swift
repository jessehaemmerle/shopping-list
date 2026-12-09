#if canImport(SwiftData)
import EinkaufCore
import Foundation
import SwiftData

// SPEC §7 offline tables as SwiftData models. Enums are stored as their raw
// API values so a new case never makes old rows unreadable.

/// `pending_scans`
@Model
final class PendingScanRecord {
    @Attribute(.unique) var clientEventId: String
    var ean: String
    var add: Bool
    var quantity: Int
    var scannedAt: Date
    var listId: String?

    init(_ scan: PendingScan) {
        clientEventId = scan.clientEventId
        ean = scan.ean
        add = scan.add
        quantity = scan.quantity
        scannedAt = scan.scannedAt
        listId = scan.listId
    }

    func update(_ scan: PendingScan) {
        ean = scan.ean
        add = scan.add
        quantity = scan.quantity
        scannedAt = scan.scannedAt
        listId = scan.listId
    }

    var value: PendingScan {
        PendingScan(clientEventId: clientEventId, ean: ean, add: add, quantity: quantity, scannedAt: scannedAt, listId: listId)
    }
}

/// `pending_item_changes`, in queue order (`position`).
@Model
final class PendingItemChangeRecord {
    var position: Int
    var itemId: String
    var baseVersion: Int
    var status: String?
    var quantity: Int?
    var name: String?
    var changedAt: Double

    init(_ change: ItemChange, position: Int) {
        self.position = position
        itemId = change.itemId
        baseVersion = change.baseVersion
        status = change.status?.rawValue
        quantity = change.quantity
        name = change.name
        changedAt = change.changedAt
    }

    var value: ItemChange {
        ItemChange(
            itemId: itemId,
            baseVersion: baseVersion,
            status: status.flatMap(ItemStatus.init(rawValue:)),
            quantity: quantity,
            name: name,
            changedAt: changedAt
        )
    }
}

/// `cached_items`
@Model
final class CachedItemRecord {
    @Attribute(.unique) var itemId: String
    var listId: String
    var ean: String?
    var name: String
    var quantity: Int
    var category: String
    var status: String
    var serverVersion: Int
    var needsName: Bool

    init(_ item: CachedItem) {
        itemId = item.id
        listId = item.listId
        ean = item.ean
        name = item.name
        quantity = item.quantity
        category = item.category.rawValue
        status = item.status.rawValue
        serverVersion = item.version
        needsName = item.needsName
    }

    func update(_ item: CachedItem) {
        listId = item.listId
        ean = item.ean
        name = item.name
        quantity = item.quantity
        category = item.category.rawValue
        status = item.status.rawValue
        serverVersion = item.version
        needsName = item.needsName
    }

    var value: CachedItem {
        CachedItem(
            id: itemId,
            listId: listId,
            ean: ean,
            name: name,
            quantity: quantity,
            category: ItemCategory(apiValue: category),
            status: ItemStatus(rawValue: status) ?? .open,
            version: serverVersion,
            needsName: needsName
        )
    }
}

/// `cached_products`
@Model
final class CachedProductRecord {
    @Attribute(.unique) var ean: String
    var name: String
    var category: String
    var needsName: Bool

    init(_ product: CachedProduct) {
        ean = product.ean
        name = product.name
        category = product.category.rawValue
        needsName = product.needsName
    }

    func update(_ product: CachedProduct) {
        name = product.name
        category = product.category.rawValue
        needsName = product.needsName
    }

    var value: CachedProduct {
        CachedProduct(ean: ean, name: name, category: ItemCategory(apiValue: category), needsName: needsName)
    }
}

/// Small values that are not a table of their own: sync cursors and the
/// cached list overview, stored as JSON under a key.
@Model
final class StoreValueRecord {
    @Attribute(.unique) var key: String
    var json: Data

    init(key: String, json: Data) {
        self.key = key
        self.json = json
    }
}

/// Writes only the rows that changed since the last save.
final class SwiftDataBackend: StoreBackend {
    private let context: ModelContext
    private var saved = LocalStore.Tables()
    private var scanRecords: [String: PendingScanRecord] = [:]
    private var changeRecords: [PendingItemChangeRecord] = []
    private var itemRecords: [String: CachedItemRecord] = [:]
    private var productRecords: [String: CachedProductRecord] = [:]
    private var valueRecords: [String: StoreValueRecord] = [:]

    init(url: URL) throws {
        let schema = Schema([
            PendingScanRecord.self,
            PendingItemChangeRecord.self,
            CachedItemRecord.self,
            CachedProductRecord.self,
            StoreValueRecord.self,
        ])
        // Local only; files get the app's default protection (until first unlock).
        let configuration = ModelConfiguration(schema: schema, url: url, cloudKitDatabase: .none)
        let container = try ModelContainer(for: schema, configurations: [configuration])
        context = ModelContext(container)
        context.autosaveEnabled = false
    }

    static func removeStore(at url: URL) {
        for suffix in ["", "-wal", "-shm"] {
            try? FileManager.default.removeItem(at: URL(fileURLWithPath: url.path + suffix))
        }
    }

    func load() -> LocalStore.Tables {
        scanRecords = [:]
        itemRecords = [:]
        productRecords = [:]
        valueRecords = [:]
        var tables = LocalStore.Tables()
        for record in fetch(PendingScanRecord.self) {
            scanRecords[record.clientEventId] = record
            tables.pendingScans.append(record.value)
        }
        tables.pendingScans.sort { $0.scannedAt < $1.scannedAt }
        changeRecords = fetch(PendingItemChangeRecord.self).sorted { $0.position < $1.position }
        tables.pendingItemChanges = changeRecords.map(\.value)
        for record in fetch(CachedItemRecord.self) {
            itemRecords[record.itemId] = record
            tables.cachedItems[record.itemId] = record.value
        }
        for record in fetch(CachedProductRecord.self) {
            productRecords[record.ean] = record
            tables.cachedProducts[record.ean] = record.value
        }
        for record in fetch(StoreValueRecord.self) {
            valueRecords[record.key] = record
        }
        tables.cursors = value([String: String].self, "cursors") ?? [:]
        tables.lists = value([ListInfo].self, "lists") ?? []
        saved = tables
        return tables
    }

    func save(_ tables: LocalStore.Tables) {
        guard tables != saved else { return }
        if tables.pendingScans != saved.pendingScans {
            reconcile(
                keyed(tables.pendingScans, by: \.clientEventId),
                keyed(saved.pendingScans, by: \.clientEventId),
                &scanRecords,
                make: { PendingScanRecord($0) },
                update: { $0.update($1) }
            )
        }
        if tables.pendingItemChanges != saved.pendingItemChanges {
            // A short queue whose order matters: rewrite it.
            for record in changeRecords { context.delete(record) }
            changeRecords = tables.pendingItemChanges.enumerated().map { PendingItemChangeRecord($0.element, position: $0.offset) }
            for record in changeRecords { context.insert(record) }
        }
        if tables.cachedItems != saved.cachedItems {
            reconcile(tables.cachedItems, saved.cachedItems, &itemRecords, make: { CachedItemRecord($0) }, update: { $0.update($1) })
        }
        if tables.cachedProducts != saved.cachedProducts {
            reconcile(tables.cachedProducts, saved.cachedProducts, &productRecords, make: { CachedProductRecord($0) }, update: { $0.update($1) })
        }
        if tables.cursors != saved.cursors { put("cursors", tables.cursors) }
        if tables.lists != saved.lists { put("lists", tables.lists) }
        do {
            try context.save()
            saved = tables
        } catch {
            // Back to what is on disk; the next change writes the difference again.
            context.rollback()
            _ = load()
        }
    }

    private func fetch<Record: PersistentModel>(_: Record.Type) -> [Record] {
        (try? context.fetch(FetchDescriptor<Record>())) ?? []
    }

    private func keyed<Value>(_ values: [Value], by key: (Value) -> String) -> [String: Value] {
        Dictionary(values.map { (key($0), $0) }, uniquingKeysWith: { first, _ in first })
    }

    private func reconcile<Value: Equatable, Record: PersistentModel>(
        _ new: [String: Value],
        _ old: [String: Value],
        _ records: inout [String: Record],
        make: (Value) -> Record,
        update: (Record, Value) -> Void
    ) {
        for (key, record) in records where new[key] == nil {
            context.delete(record)
            records[key] = nil
        }
        for (key, value) in new where old[key] != value {
            if let record = records[key] {
                update(record, value)
            } else {
                let record = make(value)
                context.insert(record)
                records[key] = record
            }
        }
    }

    private func value<Value: Decodable>(_: Value.Type, _ key: String) -> Value? {
        valueRecords[key].flatMap { try? JSONDecoder().decode(Value.self, from: $0.json) }
    }

    private func put<Value: Encodable>(_ key: String, _ value: Value) {
        guard let json = try? JSONEncoder().encode(value) else { return }
        if let record = valueRecords[key] {
            record.json = json
        } else {
            let record = StoreValueRecord(key: key, json: json)
            context.insert(record)
            valueRecords[key] = record
        }
    }
}
#endif
