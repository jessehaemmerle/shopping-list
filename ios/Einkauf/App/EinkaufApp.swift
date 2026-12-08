import EinkaufData
import SwiftUI
import UIKit
import UserNotifications

@main
struct EinkaufApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var delegate
    @Environment(\.scenePhase) private var scenePhase

    var body: some Scene {
        WindowGroup {
            RootView()
                .environmentObject(delegate.model)
                .onOpenURL { delegate.model.handle($0) }
                .onContinueUserActivity(NSUserActivityTypeBrowsingWeb) { activity in
                    if let url = activity.webpageURL { delegate.model.handle(url) }
                }
                .task { await delegate.model.start() }
        }
        .onChange(of: scenePhase) { phase in
            switch phase {
            case .active: delegate.model.enterForeground()
            case .background: delegate.model.enterBackground()
            default: break
            }
        }
    }
}

@MainActor
final class AppDelegate: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    let model = AppModel(env: AppConfig.isUITest ? .uiTest() : AppEnvironment())
    private let network = NetworkMonitor()

    /// With `@UIApplicationDelegateAdaptor`, `UIApplication.shared.delegate` is SwiftUI's own
    /// delegate, not this one; the scene delegate reaches this instance through here.
    private(set) static weak var shared: AppDelegate?

    func application(_ application: UIApplication, didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        Self.shared = self
        let env = model.env
        BackgroundSync.register { [lists = env.lists] in
            let ids = await lists.cachedLists().map(\.id)
            return await lists.sync(listIds: ids)
        }
        network.start { [sync = env.sync] in sync.kick() }
        UNUserNotificationCenter.current().delegate = self
        if !AppConfig.isUITest {
            Task {
                let granted = (try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge])) ?? false
                if granted { application.registerForRemoteNotifications() }
            }
        }
        return true
    }

    /// Quick action "Scannen" (Info.plist UIApplicationShortcutItems).
    func application(_ application: UIApplication, configurationForConnecting connectingSceneSession: UISceneSession, options: UIScene.ConnectionOptions) -> UISceneConfiguration {
        if let shortcut = options.shortcutItem { handle(shortcut) }
        let config = UISceneConfiguration(name: nil, sessionRole: connectingSceneSession.role)
        config.delegateClass = SceneDelegate.self
        return config
    }

    func handle(_ shortcut: UIApplicationShortcutItem) {
        if shortcut.type == "at.example.einkauf.scan" { model.tab = .scan }
    }

    // MARK: Push (APNs)

    func application(_ application: UIApplication, didRegisterForRemoteNotificationsWithDeviceToken deviceToken: Data) {
        let token = deviceToken.map { String(format: "%02x", $0) }.joined()
        Task { await model.env.push.register(token) }
    }

    func application(_ application: UIApplication, didFailToRegisterForRemoteNotificationsWithError error: any Error) {}

    private func showList() {
        model.tab = .list
    }

    /// Tapping a push opens the list.
    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse) async {
        await showList()
    }

    /// No banner while the app is open: the list updates live.
    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification) async -> UNNotificationPresentationOptions {
        []
    }
}

final class SceneDelegate: NSObject, UIWindowSceneDelegate {
    func windowScene(_ windowScene: UIWindowScene, performActionFor shortcutItem: UIApplicationShortcutItem) async -> Bool {
        AppDelegate.shared?.handle(shortcutItem)
        return true
    }
}
