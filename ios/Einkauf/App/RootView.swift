import SwiftUI

struct RootView: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        @Bindable var app = app
        Group {
            switch app.state {
            case .loading:
                ProgressView()
            case .signedOut:
                AuthView(app: app)
            case .needsHousehold:
                HouseholdSetupView(app: app)
            case .ready:
                MainTabs(app: app)
            }
        }
        .alert(Text("signed_out"), isPresented: $app.signedOutNotice) {
            Button(String(localized: "action_close"), role: .cancel) {}
        }
    }
}

private struct MainTabs: View {
    @Bindable var app: AppModel

    var body: some View {
        TabView(selection: $app.tab) {
            ScanView(env: app.env)
                .tabItem { Label(String(localized: "tab_scan"), systemImage: "barcode.viewfinder") }
                .tag(Tab.scan)
            ListView(env: app.env)
                .tabItem { Label(String(localized: "tab_list"), systemImage: "checklist") }
                .tag(Tab.list)
            HistoryView(env: app.env)
                .tabItem { Label(String(localized: "tab_history"), systemImage: "clock") }
                .tag(Tab.history)
            SettingsView(app: app)
                .tabItem { Label(String(localized: "tab_settings"), systemImage: "gearshape") }
                .tag(Tab.settings)
        }
    }
}
