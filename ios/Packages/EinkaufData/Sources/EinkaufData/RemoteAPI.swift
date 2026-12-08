import EinkaufCore
import Foundation

// Domain view of the API. The app and the sync engine talk to this
// protocol; `GeneratedRemoteAPI` implements it with the client generated
// from openapi/openapi.yaml. Tests use an in-memory fake.

public struct UserInfo: Codable, Equatable, Sendable {
    public var id: String
    public var email: String
    public var name: String

    public init(id: String, email: String, name: String) {
        self.id = id
        self.email = email
        self.name = name
    }
}

public struct MemberInfo: Equatable, Identifiable, Sendable {
    public var id: String
    public var name: String
    public var isOwner: Bool
    public var joinedAt: Date

    public init(id: String, name: String, isOwner: Bool, joinedAt: Date) {
        self.id = id
        self.name = name
        self.isOwner = isOwner
        self.joinedAt = joinedAt
    }
}

public struct HouseholdInfo: Equatable, Sendable {
    public var id: String
    public var name: String
    public var isOwner: Bool
    public var members: [MemberInfo]

    public init(id: String, name: String, isOwner: Bool, members: [MemberInfo]) {
        self.id = id
        self.name = name
        self.isOwner = isOwner
        self.members = members
    }
}

public struct AuthSession: Equatable, Sendable {
    public var token: String
    public var user: UserInfo
    public var household: HouseholdInfo?

    public init(token: String, user: UserInfo, household: HouseholdInfo?) {
        self.token = token
        self.user = user
        self.household = household
    }
}

public struct InviteInfo: Equatable, Sendable {
    public var code: String
    public var url: String
    public var expiresAt: Date

    public init(code: String, url: String, expiresAt: Date) {
        self.code = code
        self.url = url
        self.expiresAt = expiresAt
    }
}

public struct SessionEntry: Equatable, Identifiable, Sendable {
    public var id: String
    public var platform: String
    public var deviceName: String?
    public var createdAt: Date
    public var lastUsedAt: Date?
    public var current: Bool

    public init(id: String, platform: String, deviceName: String?, createdAt: Date, lastUsedAt: Date?, current: Bool) {
        self.id = id
        self.platform = platform
        self.deviceName = deviceName
        self.createdAt = createdAt
        self.lastUsedAt = lastUsedAt
        self.current = current
    }
}

public enum ScanOutcomeStatus: String, Codable, Sendable {
    case added, incremented, removed, decremented, invalid, duplicate
    case notOnList = "not_on_list"

    /// The server has the event for good: remove it from the queue.
    public var isFinal: Bool { ScanBatching.isFinal(rawValue) }
}

public struct ScanOutcome: Equatable, Sendable {
    public var clientEventId: String
    public var status: ScanOutcomeStatus
    public var item: CachedItem?
    public var product: CachedProduct?

    public init(clientEventId: String, status: ScanOutcomeStatus, item: CachedItem?, product: CachedProduct?) {
        self.clientEventId = clientEventId
        self.status = status
        self.item = item
        self.product = product
    }
}

public struct ItemsDelta: Equatable, Sendable {
    public var items: [CachedItem]
    public var deleted: [String]
    public var cursor: String
    public var reset: Bool

    public init(items: [CachedItem], deleted: [String], cursor: String, reset: Bool) {
        self.items = items
        self.deleted = deleted
        self.cursor = cursor
        self.reset = reset
    }
}

public struct HistoryEntry: Equatable, Identifiable, Sendable {
    public var id: String
    public var clientEventId: String
    public var userName: String
    public var ean: String
    public var add: Bool
    public var quantity: Int
    public var scannedAt: Date
    public var status: ScanOutcomeStatus
    public var name: String?
    public var undoneAt: Date?
    public var undoableUntil: Date?

    public init(id: String, clientEventId: String, userName: String, ean: String, add: Bool, quantity: Int, scannedAt: Date, status: ScanOutcomeStatus, name: String?, undoneAt: Date?, undoableUntil: Date?) {
        self.id = id
        self.clientEventId = clientEventId
        self.userName = userName
        self.ean = ean
        self.add = add
        self.quantity = quantity
        self.scannedAt = scannedAt
        self.status = status
        self.name = name
        self.undoneAt = undoneAt
        self.undoableUntil = undoableUntil
    }

    public func canUndo(now: Date = Date()) -> Bool {
        guard undoneAt == nil, let until = undoableUntil else { return false }
        return until > now
    }
}

public struct SuggestionInfo: Equatable, Sendable, Identifiable {
    public var name: String
    public var category: ItemCategory
    public var ean: String?
    public var id: String { name }

    public init(name: String, category: ItemCategory, ean: String?) {
        self.name = name
        self.category = category
        self.ean = ean
    }
}

public struct UnknownProductInfo: Equatable, Sendable, Identifiable {
    public var ean: String
    public var isInstore: Bool
    public var lastScannedAt: Date
    public var id: String { ean }

    public init(ean: String, isInstore: Bool, lastScannedAt: Date) {
        self.ean = ean
        self.isInstore = isInstore
        self.lastScannedAt = lastScannedAt
    }
}

public struct UndoOutcome: Equatable, Sendable {
    public var item: CachedItem?
    public var deletedItemId: String?

    public init(item: CachedItem?, deletedItemId: String?) {
        self.item = item
        self.deletedItemId = deletedItemId
    }
}

/// Errors of `RemoteAPI` calls.
public enum RemoteError: Error, Equatable, Sendable {
    /// No connection, timeout, truncated body: the request may or may not
    /// have reached the server. Retry later (scans are idempotent).
    case network
    /// HTTP error with the API's error code.
    case http(status: Int, code: String?)
    /// 409 on PATCH /v1/items/{id}: the current server item.
    case conflict(CachedItem)

    public var status: Int? {
        switch self {
        case .network: nil
        case let .http(status, _): status
        case .conflict: 409
        }
    }

    public var code: String? {
        if case let .http(_, code) = self { return code }
        return nil
    }
}

public struct ScanEventPayload: Equatable, Sendable {
    public var clientEventId: String
    public var ean: String
    public var add: Bool
    public var quantity: Int
    public var scannedAt: Date
    public var listId: String?

    public init(_ scan: PendingScan) {
        clientEventId = scan.clientEventId
        ean = scan.ean
        add = scan.add
        quantity = scan.quantity
        scannedAt = scan.scannedAt
        listId = scan.listId
    }
}

public struct ItemPatch: Equatable, Sendable {
    public var version: Int
    public var status: ItemStatus?
    public var quantity: Int?
    public var name: String?
    public var category: ItemCategory?

    public init(version: Int, status: ItemStatus? = nil, quantity: Int? = nil, name: String? = nil, category: ItemCategory? = nil) {
        self.version = version
        self.status = status
        self.quantity = quantity
        self.name = name
        self.category = category
    }
}

/// Server-Sent Event of `GET /v1/events`.
public enum ServerEvent: Equatable, Sendable {
    case ready
    case itemUpserted(CachedItem)
    case itemDeleted(id: String, listId: String)
    case listChanged(listId: String, deleted: Bool)
}

public protocol RemoteAPI: Sendable {
    // Auth and account
    func signUp(email: String, password: String, name: String, deviceName: String?) async throws(RemoteError) -> AuthSession
    func signIn(email: String, password: String, deviceName: String?) async throws(RemoteError) -> AuthSession
    func signOut() async throws(RemoteError)
    func me() async throws(RemoteError) -> (UserInfo, HouseholdInfo?)
    func deleteAccount() async throws(RemoteError)
    func sessions() async throws(RemoteError) -> [SessionEntry]
    func deleteSession(_ id: String) async throws(RemoteError)

    // Household
    func createHousehold(name: String) async throws(RemoteError) -> HouseholdInfo
    func household() async throws(RemoteError) -> HouseholdInfo
    func createInvite() async throws(RemoteError) -> InviteInfo
    func joinHousehold(code: String) async throws(RemoteError) -> HouseholdInfo
    func leaveHousehold() async throws(RemoteError)

    // Lists and items
    func lists() async throws(RemoteError) -> [ListInfo]
    func createList(name: String) async throws(RemoteError) -> ListInfo
    func updateList(id: String, name: String?, makeDefault: Bool) async throws(RemoteError) -> ListInfo
    func deleteList(id: String) async throws(RemoteError)
    func items(listId: String, since: String?) async throws(RemoteError) -> ItemsDelta
    func createItem(listId: String, name: String, quantity: Int, category: ItemCategory?) async throws(RemoteError) -> CachedItem
    func updateItem(id: String, patch: ItemPatch) async throws(RemoteError) -> CachedItem
    func deleteItem(id: String) async throws(RemoteError)
    func clearChecked(listId: String) async throws(RemoteError) -> [String]
    func suggestions(query: String) async throws(RemoteError) -> [SuggestionInfo]

    // Scans and products
    func submitScans(_ events: [ScanEventPayload]) async throws(RemoteError) -> [ScanOutcome]
    func scanHistory(limit: Int) async throws(RemoteError) -> [HistoryEntry]
    func undoScan(clientEventId: String) async throws(RemoteError) -> UndoOutcome
    func unknownProducts() async throws(RemoteError) -> [UnknownProductInfo]
    func product(ean: String) async throws(RemoteError) -> CachedProduct
    func overrideProduct(ean: String, name: String, category: ItemCategory?) async throws(RemoteError) -> CachedProduct

    // Push and events
    func registerPushToken(_ token: String) async throws(RemoteError)
    func deletePushToken(_ token: String) async throws(RemoteError)
    /// One SSE connection; ends when the connection ends.
    func events() -> AsyncThrowingStream<ServerEvent, any Error>
}
