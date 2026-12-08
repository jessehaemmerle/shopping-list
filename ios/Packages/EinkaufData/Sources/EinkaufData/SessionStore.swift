import APIClient
import Foundation
#if canImport(Security)
import Security
#endif

/// Where the bearer token lives. The app uses the Keychain
/// (`kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`, SPEC §8); tests use memory.
public protocol SecretStore: Sendable {
    func read() -> String?
    func write(_ value: String?)
}

public final class MemorySecretStore: SecretStore, @unchecked Sendable {
    private let lock = NSLock()
    private var value: String?

    public init(_ value: String? = nil) {
        self.value = value
    }

    public func read() -> String? { lock.withLock { value } }
    public func write(_ value: String?) { lock.withLock { self.value = value } }
}

#if canImport(Security)
public struct KeychainSecretStore: SecretStore {
    private let service: String
    private let account: String

    public init(service: String = "at.example.einkauf", account: String = "session-token") {
        self.service = service
        self.account = account
    }

    private var query: [String: Any] {
        [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service, kSecAttrAccount as String: account]
    }

    public func read() -> String? {
        var q = query
        q[kSecReturnData as String] = true
        q[kSecMatchLimit as String] = kSecMatchLimitOne
        var out: CFTypeRef?
        guard SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess, let data = out as? Data else { return nil }
        return String(data: data, encoding: .utf8)
    }

    public func write(_ value: String?) {
        SecItemDelete(query as CFDictionary)
        guard let value else { return }
        var q = query
        q[kSecValueData as String] = Data(value.utf8)
        q[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        SecItemAdd(q as CFDictionary, nil)
    }
}
#endif

/// Non-secret session state (user, household, selected list, push token).
public struct SessionState: Codable, Equatable, Sendable {
    public var userId: String?
    public var userName: String?
    public var householdId: String?
    public var selectedListId: String?
    public var pushToken: String?

    public init(userId: String? = nil, userName: String? = nil, householdId: String? = nil, selectedListId: String? = nil, pushToken: String? = nil) {
        self.userId = userId
        self.userName = userName
        self.householdId = householdId
        self.selectedListId = selectedListId
        self.pushToken = pushToken
    }
}

/// Token in the Keychain, everything else in UserDefaults. Implements the
/// API client's `TokenProvider`: every 401 outside /v1/auth signs out.
public final class SessionStore: TokenProvider, @unchecked Sendable {
    private let secrets: any SecretStore
    private let defaults: UserDefaults
    private let key = "einkauf.session"
    private let lock = NSLock()
    private var cachedToken: String?
    private var unauthorizedHandlers: [@Sendable () async -> Void] = []

    public init(secrets: any SecretStore, defaults: UserDefaults = .standard) {
        self.secrets = secrets
        self.defaults = defaults
        cachedToken = secrets.read()
    }

    public var state: SessionState {
        get {
            lock.withLock {
                defaults.data(forKey: key).flatMap { try? JSONDecoder().decode(SessionState.self, from: $0) } ?? SessionState()
            }
        }
        set {
            lock.withLock { defaults.set(try? JSONEncoder().encode(newValue), forKey: key) }
        }
    }

    public var isSignedIn: Bool { lock.withLock { cachedToken != nil } }

    public func token() async -> String? { lock.withLock { cachedToken } }

    public func unauthorized() async {
        guard lock.withLock({ cachedToken != nil }) else { return }
        clear()
        for handler in lock.withLock({ unauthorizedHandlers }) { await handler() }
    }

    /// Called after a 401 cleared the session (the app shows the sign-in).
    public func onUnauthorized(_ handler: @escaping @Sendable () async -> Void) {
        lock.withLock { unauthorizedHandlers.append(handler) }
    }

    public func signedIn(_ session: AuthSession) {
        lock.withLock { cachedToken = session.token }
        secrets.write(session.token)
        var s = state
        s.userId = session.user.id
        s.userName = session.user.name
        if s.householdId != session.household?.id { s.selectedListId = nil }
        s.householdId = session.household?.id
        state = s
    }

    public func setHousehold(_ id: String?) {
        var s = state
        if s.householdId != id { s.selectedListId = nil }
        s.householdId = id
        state = s
    }

    public func selectList(_ id: String?) {
        var s = state
        s.selectedListId = id
        state = s
    }

    public func setPushToken(_ token: String?) {
        var s = state
        s.pushToken = token
        state = s
    }

    /// Sign-out: forgets the token and the user; keeps the device push token.
    public func clear() {
        lock.withLock { cachedToken = nil }
        secrets.write(nil)
        state = SessionState(pushToken: state.pushToken)
    }
}
