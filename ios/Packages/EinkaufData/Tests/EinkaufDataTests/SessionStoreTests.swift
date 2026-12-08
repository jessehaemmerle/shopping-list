@testable import EinkaufData
import Foundation
import XCTest

final class SessionStoreTests: XCTestCase {
    private func freshDefaults() -> UserDefaults {
        let name = "session-tests-\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: name)!
        defaults.removePersistentDomain(forName: name)
        return defaults
    }

    func testLeftoverTokenIsRemovedOnFirstLaunchAfterReinstall() async {
        let secrets = MemorySecretStore("token-from-old-install")
        let defaults = freshDefaults()
        let store = SessionStore(secrets: secrets, defaults: defaults, wipeSecretsOnFreshInstall: true)
        XCTAssertFalse(store.isSignedIn)
        let token = await store.token()
        XCTAssertNil(token)
        XCTAssertNil(secrets.read())
    }

    func testTokenIsKeptOnLaterLaunches() async {
        let secrets = MemorySecretStore()
        let defaults = freshDefaults()
        _ = SessionStore(secrets: secrets, defaults: defaults, wipeSecretsOnFreshInstall: true)
        secrets.write("current-token")
        let relaunched = SessionStore(secrets: secrets, defaults: defaults, wipeSecretsOnFreshInstall: true)
        XCTAssertTrue(relaunched.isSignedIn)
        let token = await relaunched.token()
        XCTAssertEqual(token, "current-token")
    }

    func testWithoutTheFlagTheTokenIsUsed() {
        let store = SessionStore(secrets: MemorySecretStore("t"), defaults: freshDefaults())
        XCTAssertTrue(store.isSignedIn)
    }
}
