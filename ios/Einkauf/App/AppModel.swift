import EinkaufData
import Foundation
import SwiftUI

enum RootState: Equatable {
    case loading
    case signedOut
    case needsHousehold
    case ready
}

enum Tab: Hashable {
    case scan, list, history, settings
}

enum DeepLink: Equatable {
    case scan
    case list
    case join(code: String)

    /// `piepliste://scan`, `piepliste://join/CODE`, `https://<host>/join/CODE`.
    static func parse(_ url: URL) -> DeepLink? {
        let parts = url.pathComponents.filter { $0 != "/" }
        if url.scheme == "piepliste" {
            if url.host == "scan" { return .scan }
            if url.host == "list" { return .list }
            if url.host == "join", let code = parts.first { return .join(code: code) }
            return nil
        }
        if url.scheme == "https", parts.count == 2, parts[0] == "join" { return .join(code: parts[1]) }
        return nil
    }
}

/// Root state: sign-in, household, tabs, deep links and live updates.
@MainActor
@Observable
final class AppModel {
    private(set) var state: RootState = .loading
    var tab: Tab = .scan
    var pendingJoinCode: String?
    var signedOutNotice = false
    private(set) var household: HouseholdInfo?

    let env: AppEnvironment
    @ObservationIgnored private var liveTask: Task<Void, Never>?
    /// The scene is active; live updates run whenever this and `.ready` hold.
    @ObservationIgnored private var isActive = false
    @ObservationIgnored private var storeTask: Task<Void, Never>?

    init(env: AppEnvironment) {
        self.env = env
        env.session.onUnauthorized { [weak self] in
            await self?.didLoseSession()
        }
        storeTask = Task { [weak self, store = env.store] in
            for await _ in await store.changes() {
                WidgetBridge.publish(openCount: await store.openCount())
                if self == nil { break }
            }
        }
    }

    func start() async {
        guard env.session.isSignedIn else {
            state = .signedOut
            return
        }
        state = env.session.state.householdId == nil ? .needsHousehold : .ready
        do {
            let (user, household) = try await env.api.me()
            var s = env.session.state
            s.userName = user.name
            env.session.state = s
            // Household changed on another device: cached items and unsent scans belong to the old one.
            if household?.id != env.session.state.householdId { await env.store.clearAll() }
            self.household = household
            env.session.setHousehold(household?.id)
            state = household == nil ? .needsHousehold : .ready
        } catch {
            // Offline start: keep the last known state (SPEC §7 Offline).
        }
        if state == .ready { await becameReady() }
    }

    func signedIn(_ session: AuthSession) async {
        env.session.signedIn(session)
        household = session.household
        state = session.household == nil ? .needsHousehold : .ready
        await env.push.registerStored()
        if state == .ready { await becameReady() }
    }

    func joined(_ household: HouseholdInfo) async {
        await env.store.clearAll()
        env.session.setHousehold(household.id)
        self.household = household
        pendingJoinCode = nil
        state = .ready
        await becameReady()
    }

    func householdChanged(_ household: HouseholdInfo?) {
        self.household = household
    }

    /// Sign-out, account deletion, leaving the household.
    func reset(to newState: RootState) async {
        liveTask?.cancel()
        liveTask = nil
        await env.store.clearAll()
        if newState == .signedOut {
            env.session.clear()
        } else {
            env.session.setHousehold(nil)
        }
        household = nil
        tab = .scan
        state = newState
    }

    private func didLoseSession() async {
        guard state != .signedOut else { return }
        await reset(to: .signedOut)
        signedOutNotice = true
    }

    private func becameReady() async {
        if isActive { startLive() }
        let lists = (try? await env.lists.refreshLists()) ?? []
        await env.sync.syncNow(listIds: lists.map(\.id))
        BackgroundSync.schedule()
    }

    func handle(_ url: URL) {
        switch DeepLink.parse(url) {
        case .scan?:
            tab = .scan
        case .list?:
            tab = .list
        case let .join(code)?:
            pendingJoinCode = code
            if state == .ready { tab = .settings }
        case nil:
            break
        }
    }

    // MARK: Live updates (SSE while in the foreground, SPEC §5.3)

    func enterForeground() {
        isActive = true
        startLive()
        env.sync.kick()
    }

    /// Also called when the app becomes ready (sign-in, join, cold start finishing after `.active`).
    private func startLive() {
        guard isActive, state == .ready, liveTask == nil else { return }
        let env = env
        liveTask = Task {
            for await event in env.live.stream() {
                switch event {
                case .connected:
                    let ids = await env.lists.cachedLists().map(\.id)
                    await env.sync.syncNow(listIds: ids)
                case let .event(.itemUpserted(item)):
                    await env.lists.applyRemote(item)
                case let .event(.itemDeleted(id, _)):
                    await env.lists.applyRemoteDelete(id)
                case .event(.listChanged):
                    _ = try? await env.lists.refreshLists()
                case .event(.ready):
                    break
                }
            }
        }
    }

    func enterBackground() {
        isActive = false
        liveTask?.cancel()
        liveTask = nil
        BackgroundSync.schedule()
    }
}
