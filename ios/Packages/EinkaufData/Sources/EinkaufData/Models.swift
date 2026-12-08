import APIClient
import EinkaufCore
import Foundation

public typealias Item = Components.Schemas.Item
public typealias Product = Components.Schemas.Product
public typealias ShoppingList = Components.Schemas.ShoppingList
public typealias ScanResult = Components.Schemas.ScanResult
public typealias Household = Components.Schemas.Household

/// A scan waiting to be sent (`pending_scans`).
public struct PendingScan: Codable, Equatable, Sendable {
    public var clientEventId: String
    public var ean: String
    public var add: Bool
    public var quantity: Int
    public var scannedAt: Date
    public var listId: String?

    public init(clientEventId: String = UUID().uuidString.lowercased(), ean: String, add: Bool, quantity: Int, scannedAt: Date = Date(), listId: String?) {
        self.clientEventId = clientEventId
        self.ean = ean
        self.add = add
        self.quantity = quantity
        self.scannedAt = scannedAt
        self.listId = listId
    }
}

/// Cached list item (`cached_items`).
public struct CachedItem: Codable, Equatable, Identifiable, Sendable {
    public var id: String
    public var listId: String
    public var ean: String?
    public var name: String
    public var quantity: Int
    public var category: ItemCategory
    public var status: ItemStatus
    public var version: Int
    public var needsName: Bool

    public init(id: String, listId: String, ean: String?, name: String, quantity: Int, category: ItemCategory, status: ItemStatus, version: Int, needsName: Bool) {
        self.id = id
        self.listId = listId
        self.ean = ean
        self.name = name
        self.quantity = quantity
        self.category = category
        self.status = status
        self.version = version
        self.needsName = needsName
    }

    public var state: ItemState { ItemState(id: id, version: version, status: status, quantity: quantity, name: name) }
}

/// Cached product (`cached_products`): names for the offline banner.
public struct CachedProduct: Codable, Equatable, Sendable {
    public var ean: String
    public var name: String
    public var category: ItemCategory
    public var needsName: Bool

    public init(ean: String, name: String, category: ItemCategory, needsName: Bool) {
        self.ean = ean
        self.name = name
        self.category = category
        self.needsName = needsName
    }
}

/// Lists as the app shows them (also cached for offline start).
public struct ListInfo: Codable, Equatable, Identifiable, Sendable {
    public var id: String
    public var name: String
    public var isDefault: Bool
    public var openCount: Int

    public init(id: String, name: String, isDefault: Bool, openCount: Int) {
        self.id = id
        self.name = name
        self.isDefault = isDefault
        self.openCount = openCount
    }
}

extension CachedItem {
    public init(_ item: Item) {
        self.init(
            id: item.id,
            listId: item.listId,
            ean: item.ean,
            name: item.name,
            quantity: item.quantity,
            category: ItemCategory(apiValue: item.category.rawValue),
            status: ItemStatus(rawValue: item.status.rawValue) ?? .open,
            version: item.version,
            needsName: item.needsName
        )
    }
}

extension CachedProduct {
    public init(_ product: Product) {
        self.init(ean: product.ean, name: product.name, category: ItemCategory(apiValue: product.category.rawValue), needsName: product.needsName)
    }
}

extension ListInfo {
    public init(_ list: ShoppingList) {
        self.init(id: list.id, name: list.name, isDefault: list.isDefault, openCount: list.openCount)
    }
}
