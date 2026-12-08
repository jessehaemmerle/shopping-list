import APIClient
import Foundation
#if canImport(Security)
import Security
import os
#endif

/// Where the bearer token lives. The app uses the Keychain
/// (`kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`, SPEC §8); tests use memory.
public protocol SecretStore: Sendable {
    func read() -> String?
    /// Returns false when the value could not be stored.
    @discardableResult func write(_ value: String?) -> Bool
}

public final class MemorySecretStore: SecretStore, @unchecked Sendable {
    private let lock = NSLock()
    private var value: String?

    public init(_ value: String? = nil) {
        self.value = value
    }

    public func read() -> String? { lock.withLock { value } }
    @discardableResult public func write(_ value: String?) -> Bool {
        lock.withLock { self.value = value }
        return true
    }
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

    @discardableResult public func write(_ value: String?) -> Bool {
        let deleted = SecItemDelete(query as CFDictionary)
        guard let value else {
            if deleted != errSecSuccess && deleted != errSecItemNotFound { Self.log.error("Keychain delete failed: \(deleted)") }
            return deleted == errSecSuccess || deleted == errSecItemNotFound
        }
        var q = query
        q[kSecValueData as String] = Data(value.utf8)
        q[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        let status = SecItemAdd(q as CFDictionary, nil)
        if status != errSecSuccess { Self.log.error("Keychain add failed: \(status)") }
        return status == errSecSuccess
    }

    private static let log = Logger(subsystem: "at.example.einkauf", category: "keychain")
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
    private static let installedKey = "einkauf.installed"
    private let lock = NSLock()
    private var cachedToken: String?
    private var unauthorizedHandlers: [@Sendable () async -> Void] = []

    /// - Parameter wipeSecretsOnFreshInstall: Keychain items survive deleting
    ///   the app, UserDefaults do not. With `true`, a token left over from an
    ///   earlier installation is removed on the first launch, so a reinstall
    ///   always starts signed out.
    public init(secrets: any SecretStore, defaults: UserDefaults = .standard, wipeSecretsOnFreshInstall: Bool = false) {
        self.secrets = secrets
        self.defaults = defaults
        if wipeSecretsOnFreshInstall && !defaults.bool(forKey: Self.installedKey) {
            secrets.write(nil)
            defaults.set(true, forKey: Self.installedKey)
        }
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
        // If the Keychain refuses the token, the session still works until the app restarts.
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
