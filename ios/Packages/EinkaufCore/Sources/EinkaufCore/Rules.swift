import Foundation

/// Fixed categories; case order is the order in the shop (SPEC §4).
public enum ItemCategory: String, CaseIterable, Codable, Sendable, Comparable {
    case obstGemuese = "obst_gemuese"
    case brotBackwaren = "brot_backwaren"
    case milchprodukte
    case fleischFisch = "fleisch_fisch"
    case tiefkuehl
    case vorrat
    case getraenke
    case suessesSnacks = "suesses_snacks"
    case drogerie
    case sonstiges

    public init(apiValue: String?) {
        self = apiValue.flatMap(ItemCategory.init(rawValue:)) ?? .sonstiges
    }

    var shopOrder: Int { Self.allCases.firstIndex(of: self) ?? Self.allCases.count }

    public static func < (lhs: ItemCategory, rhs: ItemCategory) -> Bool { lhs.shopOrder < rhs.shopOrder }
}

public enum ItemStatus: String, Codable, Sendable {
    case open
    case checked
}

/// Continuous scanning (SPEC §2 step 4): the same code is ignored for 2 s,
/// a different code is accepted at once.
public struct DuplicateScanFilter: Sendable {
    private let window: Double
    private var lastCode: String?
    private var lastAt: Double = -.infinity

    public init(windowSeconds: Double = 2) {
        window = windowSeconds
    }

    /// `now` in seconds (e.g. `Date().timeIntervalSinceReferenceDate`).
    public mutating func accept(_ ean: String, now: Double) -> Bool {
        if ean == lastCode, now - lastAt < window {
            lastAt = now // keep ignoring while the code stays in view
            return false
        }
        lastCode = ean
        lastAt = now
        return true
    }

    public mutating func reset() {
        lastCode = nil
        lastAt = -.infinity
    }
}

/// Offline scan queue rules (SPEC §5.2, §7 Offline).
public enum ScanBatching {
    public static let maxEventsPerRequest = 100

    public static func batches<T>(_ pending: [T]) -> [[T]] {
        stride(from: 0, to: pending.count, by: maxEventsPerRequest).map {
            Array(pending[$0 ..< min($0 + maxEventsPerRequest, pending.count)])
        }
    }

    /// Results that mean the server has the event for good: remove it from the queue.
    public static func isFinal(_ status: String) -> Bool {
        ["added", "incremented", "removed", "decremented", "not_on_list", "invalid", "duplicate"].contains(status)
    }
}

/// Minimal view of a list item for sync decisions.
public struct ItemState: Equatable, Sendable {
    public var id: String
    public var version: Int
    public var status: ItemStatus
    public var quantity: Int
    public var name: String

    public init(id: String, version: Int, status: ItemStatus, quantity: Int, name: String) {
        self.id = id
        self.version = version
        self.status = status
        self.quantity = quantity
        self.name = name
    }
}

/// An offline change of an item (SPEC §5.4), queued in `pending_item_changes`.
public struct ItemChange: Equatable, Codable, Sendable {
    public var itemId: String
    public var baseVersion: Int
    public var status: ItemStatus?
    public var quantity: Int?
    public var name: String?
    public var changedAt: Double

    public init(itemId: String, baseVersion: Int, status: ItemStatus? = nil, quantity: Int? = nil, name: String? = nil, changedAt: Double) {
        self.itemId = itemId
        self.baseVersion = baseVersion
        self.status = status
        self.quantity = quantity
        self.name = name
        self.changedAt = changedAt
    }
}

public enum ConflictResolution: Equatable, Sendable {
    /// Send the change again on top of the server version.
    case retry(ItemChange)
    /// Drop the local change and keep the server state.
    case takeServer
}

public enum ItemSync {
    /// Merges queued changes of the same item: later values win field by
    /// field, the base version of the first change is kept.
    public static func coalesce(_ changes: [ItemChange]) -> [ItemChange] {
        var order: [String] = []
        var merged: [String: ItemChange] = [:]
        for change in changes.sorted(by: { $0.changedAt < $1.changedAt }) {
            if var acc = merged[change.itemId] {
                acc.status = change.status ?? acc.status
                acc.quantity = change.quantity ?? acc.quantity
                acc.name = change.name ?? acc.name
                acc.changedAt = change.changedAt
                merged[change.itemId] = acc
            } else {
                order.append(change.itemId)
                merged[change.itemId] = change
            }
        }
        return order.compactMap { merged[$0] }
    }

    /// Version conflict (409): a local "checked" always wins (checking off is
    /// never lost); quantities, names and un-checking come from the server.
    public static func resolveConflict(local: ItemChange, server: ItemState) -> ConflictResolution {
        if local.status == .checked, server.status != .checked {
            return .retry(ItemChange(itemId: local.itemId, baseVersion: server.version, status: .checked, changedAt: local.changedAt))
        }
        return .takeServer
    }

    /// Applies a change to a cached item for the optimistic UI.
    public static func applyLocally(_ item: ItemState, _ change: ItemChange) -> ItemState {
        var copy = item
        copy.status = change.status ?? item.status
        copy.quantity = change.quantity ?? item.quantity
        copy.name = change.name ?? item.name
        return copy
    }
}

public struct CategoryGroup<T> {
    public let category: ItemCategory
    public let items: [T]
}

extension CategoryGroup: Sendable where T: Sendable {}

/// Grouping and ordering of list items (SPEC §7 "Liste" and "Einkaufsmodus").
public enum ListLayout {
    public static func groupOpen<T>(
        _ items: [T],
        category: (T) -> ItemCategory,
        status: (T) -> ItemStatus,
        name: (T) -> String
    ) -> [CategoryGroup<T>] {
        let open = items.filter { status($0) == .open }
        let grouped = Dictionary(grouping: open, by: category)
        return grouped.keys.sorted().map { cat in
            CategoryGroup(category: cat, items: grouped[cat]!.sorted { sortKey(name($0)) < sortKey(name($1)) })
        }
    }

    /// Shopping mode: open items in shop order first, checked ones at the bottom.
    public static func shoppingOrder<T>(
        _ items: [T],
        category: (T) -> ItemCategory,
        status: (T) -> ItemStatus,
        name: (T) -> String
    ) -> [T] {
        items.sorted { a, b in
            let ca = status(a) == .checked, cb = status(b) == .checked
            if ca != cb { return !ca }
            if category(a) != category(b) { return category(a) < category(b) }
            return sortKey(name(a)) < sortKey(name(b))
        }
    }

    static func sortKey(_ name: String) -> String {
        name.lowercased()
            .replacingOccurrences(of: "ä", with: "a")
            .replacingOccurrences(of: "ö", with: "o")
            .replacingOccurrences(of: "ü", with: "u")
            .replacingOccurrences(of: "ß", with: "ss")
    }
}
