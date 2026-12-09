import EinkaufData
import Foundation
import UIKit

/// Object graph of the app (manual DI: iOS allows no third-party packages
/// besides the OpenAPI generator, CLAUDE.md).
@MainActor
final class AppEnvironment {
    let session: SessionStore
    let api: any RemoteAPI
    let store: LocalStore
    let sync: SyncCoordinator
    let lists: ListRepository
    let scans: ScanRepository
    let products: ProductRepository
    let push: PushRepository
    let live: LiveEvents
    let barcodeSources: any BarcodeSourceFactory
    let feedback: any ScanFeedback

    nonisolated static let appGroup = "group.at.piepliste.app"

    init(
        api: (any RemoteAPI)? = nil,
        session: SessionStore? = nil,
        store: LocalStore? = nil,
        barcodeSources: (any BarcodeSourceFactory)? = nil,
        feedback: (any ScanFeedback)? = nil
    ) {
        let session = session ?? SessionStore(secrets: KeychainSecretStore(), wipeSecretsOnFreshInstall: true)
        let api = api ?? GeneratedRemoteAPI(baseURL: AppConfig.apiURL, tokens: session, userAgent: AppConfig.userAgent)
        let store = store ?? LocalStore(storage: LocalStore.onDevice())
        let sync = SyncCoordinator(engine: SyncEngine(api: api, store: store), scheduler: BackgroundSync.scheduler)
        self.session = session
        self.api = api
        self.store = store
        self.sync = sync
        lists = ListRepository(api: api, store: store, sync: sync)
        scans = ScanRepository(api: api, store: store, sync: sync)
        products = ProductRepository(api: api, store: store)
        push = PushRepository(api: api, session: session)
        live = LiveEvents(api: api)
        self.barcodeSources = barcodeSources ?? SystemBarcodeSourceFactory()
        self.feedback = feedback ?? SystemScanFeedback()
    }

    /// UI tests: no network, a scanner that "sees" a code on request.
    static func uiTest() -> AppEnvironment {
        #if DEBUG
        let defaults = UserDefaults(suiteName: "uitest")!
        defaults.removePersistentDomain(forName: "uitest")
        let session = SessionStore(secrets: MemorySecretStore("uitest-token"), defaults: defaults)
        session.signedIn(AuthSession(
            token: "uitest-token",
            user: UserInfo(id: "u1", email: "test@example.at", name: "Test"),
            household: HouseholdInfo(id: "h1", name: "Test", isOwner: true, members: [])
        ))
        return AppEnvironment(
            api: UITestRemoteAPI(),
            session: session,
            store: LocalStore(file: nil),
            barcodeSources: FakeBarcodeSourceFactory(),
            feedback: SystemScanFeedback()
        )
        #else
        return AppEnvironment()
        #endif
    }
}

enum AppConfig {
    /// From Info.plist (`EinkaufAPIURL`, set per build configuration).
    static var apiURL: URL {
        let raw = Bundle.main.object(forInfoDictionaryKey: "EinkaufAPIURL") as? String ?? "https://fehlt.haemmerle.cloud"
        return URL(string: raw) ?? URL(string: "https://fehlt.haemmerle.cloud")!
    }

    static var privacyURL: URL { apiURL.appendingPathComponent("datenschutz") }

    static var userAgent: String {
        let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "0"
        return "Piepliste-iOS/\(version)"
    }

    static var isUITest: Bool { ProcessInfo.processInfo.arguments.contains("-uiTest") }
}

/// Open item count for the widget (App Group, no network in the widget).
enum WidgetBridge {
    static func publish(openCount: Int) {
        UserDefaults(suiteName: AppEnvironment.appGroup)?.set(openCount, forKey: "openCount")
        #if canImport(WidgetKit)
        WidgetReload.reload()
        #endif
    }
}
