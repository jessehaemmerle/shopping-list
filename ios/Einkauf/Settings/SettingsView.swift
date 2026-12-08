import EinkaufData
import SwiftUI

@MainActor
final class SettingsViewModel: ObservableObject {
    @Published private(set) var household: HouseholdInfo?
    @Published private(set) var invite: InviteInfo?
    @Published private(set) var lists: [ListInfo] = []
    @Published private(set) var sessions: [SessionEntry] = []
    @Published var error: String?

    let app: AppModel
    private var env: AppEnvironment { app.env }

    init(app: AppModel) {
        self.app = app
        household = app.household
    }

    func load() async {
        do {
            let household = try await env.api.household()
            self.household = household
            app.householdChanged(household)
        } catch let error {
            if error != .network { self.error = ErrorText.text(error) }
        }
        if let fresh = try? await env.lists.refreshLists() { lists = fresh } else { lists = await env.lists.cachedLists() }
        sessions = (try? await env.api.sessions()) ?? []
    }

    private func run(_ body: () async throws(RemoteError) -> Void) async {
        do {
            try await body()
        } catch let error {
            self.error = ErrorText.text(error)
        }
    }

    func createInvite() async {
        await run { invite = try await env.api.createInvite() }
    }

    func revoke(_ id: String) async {
        await run {
            try await env.api.deleteSession(id)
            sessions.removeAll { $0.id == id }
        }
    }

    func createList(_ name: String) async {
        await run { _ = try await env.lists.createList(name: name) }
        lists = await env.lists.cachedLists()
    }

    func renameList(_ id: String, _ name: String) async {
        await run { try await env.lists.renameList(id: id, name: name) }
        lists = await env.lists.cachedLists()
    }

    func makeDefault(_ id: String) async {
        await run { try await env.lists.makeDefault(id: id) }
        lists = await env.lists.cachedLists()
    }

    func deleteList(_ id: String) async {
        await run { try await env.lists.deleteList(id: id) }
        lists = await env.lists.cachedLists()
    }

    func joinPending() async {
        guard let raw = app.pendingJoinCode, let code = InviteCode.from(raw) else { return }
        await run {
            let household = try await env.api.joinHousehold(code: code)
            await app.joined(household)
        }
        app.pendingJoinCode = nil
    }

    func signOut() async {
        if let token = env.session.state.pushToken { try? await env.api.deletePushToken(token) }
        try? await env.api.signOut()
        await app.reset(to: .signedOut)
    }

    func leave() async {
        await run {
            try await env.api.leaveHousehold()
            await app.reset(to: .needsHousehold)
        }
    }

    func deleteAccount() async {
        await run {
            try await env.api.deleteAccount()
            await app.reset(to: .signedOut)
        }
    }
}

struct SettingsView: View {
    @StateObject private var model: SettingsViewModel
    @State private var confirmLeave = false
    @State private var confirmDelete = false
    @State private var listName = ""
    @State private var listDialog: ListDialog?

    enum ListDialog: Identifiable {
        case create
        case rename(ListInfo)
        var id: String {
            switch self {
            case .create: "create"
            case let .rename(list): list.id
            }
        }
    }

    init(app: AppModel) {
        _model = StateObject(wrappedValue: SettingsViewModel(app: app))
    }

    var body: some View {
        NavigationStack {
            Form {
                if let code = model.app.pendingJoinCode {
                    Section(String(localized: "household_join_code")) {
                        Text(code).font(.body.monospaced())
                        Button(String(localized: "household_join")) { Task { await model.joinPending() } }
                    }
                }
                householdSection
                listsSection
                sessionsSection
                Section(String(localized: "settings_data_source")) {
                    Text("settings_data_source_text").font(.footnote)
                    Link(String(localized: "settings_privacy"), destination: AppConfig.privacyURL)
                }
                Section {
                    Button(String(localized: "settings_sign_out")) { Task { await model.signOut() } }
                    Button(String(localized: "settings_leave"), role: .destructive) { confirmLeave = true }
                    Button(String(localized: "settings_delete_account"), role: .destructive) { confirmDelete = true }
                }
            }
            .navigationTitle(Text("tab_settings"))
            .task { await model.load() }
            .refreshable { await model.load() }
            .errorAlert($model.error)
            .confirmationDialog(Text("settings_leave_confirm"), isPresented: $confirmLeave, titleVisibility: .visible) {
                Button(String(localized: "settings_leave"), role: .destructive) { Task { await model.leave() } }
            }
            .confirmationDialog(Text("settings_delete_account_confirm"), isPresented: $confirmDelete, titleVisibility: .visible) {
                Button(String(localized: "settings_delete_account"), role: .destructive) { Task { await model.deleteAccount() } }
            }
            .alert(Text(listDialogTitle), isPresented: Binding(get: { listDialog != nil }, set: { if !$0 { listDialog = nil } })) {
                TextField(String(localized: "list_add_name"), text: $listName)
                Button(String(localized: "action_cancel"), role: .cancel) { listDialog = nil }
                Button(String(localized: "action_save")) {
                    let name = listName
                    let dialog = listDialog
                    listDialog = nil
                    Task {
                        switch dialog {
                        case .create?: await model.createList(name)
                        case let .rename(list)?: await model.renameList(list.id, name)
                        case nil: break
                        }
                    }
                }
            }
        }
    }

    private var listDialogTitle: String {
        if case .rename? = listDialog { return String(localized: "action_rename") }
        return String(localized: "settings_list_new")
    }

    @ViewBuilder private var householdSection: some View {
        if let household = model.household {
            Section(String(localized: "settings_household")) {
                Text(household.name).font(.headline)
                ForEach(household.members) { member in
                    HStack {
                        Text(member.name)
                        Spacer()
                        if member.isOwner { Text("settings_owner").foregroundStyle(.secondary) }
                    }
                }
                Button(String(localized: "settings_invite")) { Task { await model.createInvite() } }
                if let invite = model.invite {
                    Text("settings_invite_text \(Self.formatCode(invite.code)) \(invite.expiresAt.formatted(date: .abbreviated, time: .shortened))")
                    QRCodeView(text: invite.url).frame(maxWidth: .infinity)
                    if let url = URL(string: invite.url) {
                        ShareLink(item: url) { Label(String(localized: "settings_invite_share"), systemImage: "square.and.arrow.up") }
                    }
                }
            }
        }
    }

    private var listsSection: some View {
        Section(String(localized: "settings_lists")) {
            ForEach(model.lists) { list in
                HStack {
                    VStack(alignment: .leading) {
                        Text(list.name)
                        if list.isDefault { Text("settings_list_default").font(.footnote).foregroundStyle(.secondary) }
                    }
                    Spacer()
                }
                .contextMenu {
                    Button(String(localized: "action_rename")) {
                        listName = list.name
                        listDialog = .rename(list)
                    }
                    if !list.isDefault {
                        Button(String(localized: "settings_list_make_default")) { Task { await model.makeDefault(list.id) } }
                        Button(String(localized: "action_delete"), role: .destructive) { Task { await model.deleteList(list.id) } }
                    }
                }
                .swipeActions {
                    if !list.isDefault {
                        Button(String(localized: "action_delete"), role: .destructive) { Task { await model.deleteList(list.id) } }
                    }
                    Button(String(localized: "action_rename")) {
                        listName = list.name
                        listDialog = .rename(list)
                    }
                }
            }
            Button(String(localized: "settings_list_new")) {
                listName = ""
                listDialog = .create
            }
        }
    }

    private var sessionsSection: some View {
        Section(String(localized: "settings_sessions")) {
            ForEach(model.sessions) { session in
                HStack {
                    VStack(alignment: .leading) {
                        Text(session.deviceName ?? session.platform)
                        if session.current {
                            Text("settings_session_current").font(.footnote).foregroundStyle(.secondary)
                        } else if let last = session.lastUsedAt {
                            Text(last.formatted(date: .abbreviated, time: .shortened)).font(.footnote).foregroundStyle(.secondary)
                        }
                    }
                    Spacer()
                    if !session.current {
                        Button(String(localized: "settings_session_revoke")) { Task { await model.revoke(session.id) } }
                    }
                }
            }
        }
    }

    static func formatCode(_ code: String) -> String {
        code.count == 8 ? "\(code.prefix(4))-\(code.suffix(4))" : code
    }
}
