import APIClient
import EinkaufCore
import Foundation
import OpenAPIRuntime

/// `RemoteAPI` on top of the client generated from openapi/openapi.yaml.
/// Enum values are mapped through their raw values, so this file only
/// depends on the contract, not on generated case names.
public struct GeneratedRemoteAPI: RemoteAPI {
    private let client: Client
    private let streamClient: Client

    public init(baseURL: URL, tokens: any TokenProvider, userAgent: String, transport: (any ClientTransport)? = nil) {
        client = APIFactory.makeClient(baseURL: baseURL, tokens: tokens, userAgent: userAgent, transport: transport)
        // SSE: idle timeout above the 20 s ping interval.
        streamClient = APIFactory.makeClient(baseURL: baseURL, tokens: tokens, userAgent: userAgent, transport: transport, idleTimeout: 60)
    }

    // MARK: Error mapping

    static func map(_ error: any Error) -> RemoteError {
        if let remote = error as? RemoteError { return remote }
        if let api = APIError.from(error) {
            if api.status == 409, let conflict = try? APIJSON.decoder().decode(Components.Schemas.ConflictError.self, from: api.body) {
                return .conflict(CachedItem(conflict.item))
            }
            return .http(status: api.status, code: api.code)
        }
        // A 2xx answer the client cannot decode: the server has applied the
        // request, retrying would never help. Status 0 marks it.
        if error is DecodingError || (error as? ClientError)?.underlyingError is DecodingError {
            return .http(status: 0, code: "invalid_response")
        }
        // Offline, timeouts and truncated bodies: retry later.
        return .network
    }

    private func call<T>(_ body: () async throws -> T) async throws(RemoteError) -> T {
        do {
            return try await body()
        } catch {
            throw Self.map(error)
        }
    }

    private static let platform = Components.Schemas.Platform(rawValue: "ios")!

    private static func category(_ value: ItemCategory?) -> Components.Schemas.Category? {
        value.flatMap { Components.Schemas.Category(rawValue: $0.rawValue) }
    }

    // MARK: Auth and account

    public func signUp(email: String, password: String, name: String, deviceName: String?) async throws(RemoteError) -> AuthSession {
        try await call {
            let body = Components.Schemas.SignUpRequest(email: email, password: password, name: name, platform: Self.platform, deviceName: deviceName)
            return AuthSession(try await client.signUp(body: .json(body)).created.body.json)
        }
    }

    public func signIn(email: String, password: String, deviceName: String?) async throws(RemoteError) -> AuthSession {
        try await call {
            let body = Components.Schemas.SignInRequest(email: email, password: password, platform: Self.platform, deviceName: deviceName)
            return AuthSession(try await client.signIn(body: .json(body)).ok.body.json)
        }
    }

    public func signOut() async throws(RemoteError) {
        try await call { _ = try await client.signOut() }
    }

    public func me() async throws(RemoteError) -> (UserInfo, HouseholdInfo?) {
        try await call {
            let me = try await client.getMe().ok.body.json
            return (UserInfo(me.user), me.household.map(HouseholdInfo.init))
        }
    }

    public func deleteAccount() async throws(RemoteError) {
        try await call { _ = try await client.deleteAccount() }
    }

    public func sessions() async throws(RemoteError) -> [SessionEntry] {
        try await call {
            try await client.listSessions().ok.body.json.sessions.map {
                SessionEntry(id: $0.id, platform: $0.platform.rawValue, deviceName: $0.deviceName, createdAt: $0.createdAt, lastUsedAt: $0.lastUsedAt, current: $0.current)
            }
        }
    }

    public func deleteSession(_ id: String) async throws(RemoteError) {
        try await call { _ = try await client.deleteSession(path: .init(id: id)) }
    }

    // MARK: Household

    public func createHousehold(name: String) async throws(RemoteError) -> HouseholdInfo {
        try await call { HouseholdInfo(try await client.createHousehold(body: .json(.init(name: name))).created.body.json) }
    }

    public func household() async throws(RemoteError) -> HouseholdInfo {
        try await call { HouseholdInfo(try await client.getHousehold().ok.body.json) }
    }

    public func createInvite() async throws(RemoteError) -> InviteInfo {
        try await call {
            let invite = try await client.createInvite().created.body.json
            return InviteInfo(code: invite.code, url: invite.url, expiresAt: invite.expiresAt)
        }
    }

    public func joinHousehold(code: String) async throws(RemoteError) -> HouseholdInfo {
        try await call { HouseholdInfo(try await client.joinHousehold(body: .json(.init(code: code))).ok.body.json) }
    }

    public func leaveHousehold() async throws(RemoteError) {
        try await call { _ = try await client.leaveHousehold() }
    }

    // MARK: Lists and items

    public func lists() async throws(RemoteError) -> [ListInfo] {
        try await call { try await client.getLists().ok.body.json.lists.map(ListInfo.init) }
    }

    public func createList(name: String) async throws(RemoteError) -> ListInfo {
        try await call { ListInfo(try await client.createList(body: .json(.init(name: name))).created.body.json) }
    }

    public func updateList(id: String, name: String?, makeDefault: Bool) async throws(RemoteError) -> ListInfo {
        try await call {
            let body = Components.Schemas.UpdateListRequest(name: name, position: nil, isDefault: makeDefault ? true : nil)
            return ListInfo(try await client.updateList(path: .init(id: id), body: .json(body)).ok.body.json)
        }
    }

    public func deleteList(id: String) async throws(RemoteError) {
        try await call { _ = try await client.deleteList(path: .init(id: id)) }
    }

    public func items(listId: String, since: String?) async throws(RemoteError) -> ItemsDelta {
        try await call {
            let page = try await client.getListItems(path: .init(id: listId), query: .init(since: since)).ok.body.json
            return ItemsDelta(items: page.items.map(CachedItem.init), deleted: page.deleted, cursor: page.cursor, reset: page.reset)
        }
    }

    public func createItem(listId: String, name: String, quantity: Int, category: ItemCategory?) async throws(RemoteError) -> CachedItem {
        try await call {
            let body = Components.Schemas.CreateItemRequest(name: name, quantity: quantity, category: Self.category(category))
            return CachedItem(try await client.createItem(path: .init(id: listId), body: .json(body)).created.body.json)
        }
    }

    public func updateItem(id: String, patch: ItemPatch) async throws(RemoteError) -> CachedItem {
        try await call {
            let body = Components.Schemas.UpdateItemRequest(
                version: patch.version,
                status: patch.status.flatMap { Components.Schemas.ItemStatus(rawValue: $0.rawValue) },
                quantity: patch.quantity,
                name: patch.name,
                category: Self.category(patch.category)
            )
            return CachedItem(try await client.updateItem(path: .init(id: id), body: .json(body)).ok.body.json)
        }
    }

    public func deleteItem(id: String) async throws(RemoteError) {
        try await call { _ = try await client.deleteItem(path: .init(id: id)) }
    }

    public func clearChecked(listId: String) async throws(RemoteError) -> [String] {
        try await call { try await client.clearCheckedItems(path: .init(id: listId)).ok.body.json.deleted }
    }

    public func suggestions(query: String) async throws(RemoteError) -> [SuggestionInfo] {
        try await call {
            try await client.getItemSuggestions(query: .init(q: query)).ok.body.json.suggestions.map {
                SuggestionInfo(name: $0.name, category: ItemCategory(apiValue: $0.category.rawValue), ean: $0.ean)
            }
        }
    }

    // MARK: Scans and products

    public func submitScans(_ events: [ScanEventPayload]) async throws(RemoteError) -> [ScanOutcome] {
        try await call {
            let body = Components.Schemas.ScanBatchRequest(events: events.map {
                Components.Schemas.ScanEvent(
                    clientEventId: $0.clientEventId,
                    ean: $0.ean,
                    mode: Components.Schemas.ScanMode(rawValue: $0.add ? "add" : "remove")!,
                    quantity: $0.quantity,
                    scannedAt: $0.scannedAt,
                    listId: $0.listId
                )
            })
            return try await client.submitScans(body: .json(body)).ok.body.json.results.compactMap { result -> ScanOutcome? in
                guard let status = ScanOutcomeStatus(rawValue: result.status.rawValue) else { return nil }
                return ScanOutcome(
                    clientEventId: result.clientEventId.lowercased(),
                    status: status,
                    item: result.item.map(CachedItem.init),
                    product: result.product.map(CachedProduct.init)
                )
            }
        }
    }

    public func scanHistory(limit: Int) async throws(RemoteError) -> [HistoryEntry] {
        try await call {
            try await client.getScanHistory(query: .init(limit: limit)).ok.body.json.scans.compactMap { entry -> HistoryEntry? in
                guard let status = ScanOutcomeStatus(rawValue: entry.status.rawValue) else { return nil }
                return HistoryEntry(
                    id: entry.id,
                    clientEventId: entry.clientEventId.lowercased(),
                    userName: entry.userName,
                    ean: entry.ean,
                    add: entry.mode.rawValue == "add",
                    quantity: entry.quantity,
                    scannedAt: entry.scannedAt,
                    status: status,
                    name: entry.name,
                    undoneAt: entry.undoneAt,
                    undoableUntil: entry.undoableUntil
                )
            }
        }
    }

    public func undoScan(clientEventId: String) async throws(RemoteError) -> UndoOutcome {
        try await call {
            let result = try await client.undoScan(path: .init(id: clientEventId)).ok.body.json
            return UndoOutcome(item: result.item.map(CachedItem.init), deletedItemId: result.deletedItemId)
        }
    }

    public func unknownProducts() async throws(RemoteError) -> [UnknownProductInfo] {
        try await call {
            try await client.getUnknownProducts().ok.body.json.products.map {
                UnknownProductInfo(ean: $0.ean, isInstore: $0.isInstore, lastScannedAt: $0.lastScannedAt)
            }
        }
    }

    public func product(ean: String) async throws(RemoteError) -> CachedProduct {
        try await call { CachedProduct(try await client.getProduct(path: .init(ean: ean)).ok.body.json) }
    }

    public func overrideProduct(ean: String, name: String, category: ItemCategory?) async throws(RemoteError) -> CachedProduct {
        try await call {
            let body = Components.Schemas.ProductOverrideRequest(name: name, category: Self.category(category))
            return CachedProduct(try await client.putProductOverride(path: .init(ean: ean), body: .json(body)).ok.body.json)
        }
    }

    // MARK: Push and events

    public func registerPushToken(_ token: String) async throws(RemoteError) {
        try await call {
            let body = Components.Schemas.PushTokenRequest(platform: Components.Schemas.PushTokenRequest.PlatformPayload(rawValue: "apns")!, token: token)
            _ = try await client.registerPushToken(body: .json(body))
        }
    }

    public func deletePushToken(_ token: String) async throws(RemoteError) {
        try await call { _ = try await client.deletePushToken(query: .init(token: token)) }
    }

    public func events() -> AsyncThrowingStream<ServerEvent, any Error> {
        let client = streamClient
        return AsyncThrowingStream { continuation in
            let task = Task {
                do {
                    let body = try await client.streamEvents().ok.body.textEventStream
                    for try await event in body.asDecodedServerSentEvents() {
                        if let parsed = ServerEventParser.parse(event: event.event, data: event.data) {
                            continuation.yield(parsed)
                        }
                    }
                    continuation.finish()
                } catch {
                    continuation.finish(throwing: Self.map(error))
                }
            }
            continuation.onTermination = { _ in task.cancel() }
        }
    }
}

/// Parses `GET /v1/events` payloads (SseItemUpserted, SseItemDeleted, SseListChanged).
public enum ServerEventParser {
    public static func parse(event: String?, data: String?) -> ServerEvent? {
        let bytes = Data((data ?? "{}").utf8)
        let decoder = APIJSON.decoder()
        switch event {
        case "ready":
            return .ready
        case "item.upserted":
            return (try? decoder.decode(Components.Schemas.SseItemUpserted.self, from: bytes)).map { .itemUpserted(CachedItem($0.item)) }
        case "item.deleted":
            return (try? decoder.decode(Components.Schemas.SseItemDeleted.self, from: bytes)).map { .itemDeleted(id: $0.id, listId: $0.listId) }
        case "list.changed":
            return (try? decoder.decode(Components.Schemas.SseListChanged.self, from: bytes)).map { .listChanged(listId: $0.listId, deleted: $0.deleted) }
        default:
            return nil
        }
    }
}

extension AuthSession {
    init(_ response: Components.Schemas.AuthResponse) {
        self.init(token: response.token, user: UserInfo(response.user), household: response.household.map(HouseholdInfo.init))
    }
}

extension UserInfo {
    init(_ user: Components.Schemas.User) {
        self.init(id: user.id, email: user.email, name: user.name)
    }
}

extension HouseholdInfo {
    init(_ household: Components.Schemas.Household) {
        self.init(
            id: household.id,
            name: household.name,
            isOwner: household.role.rawValue == "owner",
            members: household.members.map {
                MemberInfo(id: $0.userId, name: $0.name, isOwner: $0.role.rawValue == "owner", joinedAt: $0.joinedAt)
            }
        )
    }
}
