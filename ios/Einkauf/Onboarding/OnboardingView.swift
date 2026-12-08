import EinkaufData
import SwiftUI
import UIKit

@MainActor
final class OnboardingViewModel: ObservableObject {
    @Published var signUp = false
    @Published var email = ""
    @Published var password = ""
    @Published var name = ""
    @Published var householdName = String(localized: "household_name_default")
    @Published var joinCode = ""
    @Published private(set) var busy = false
    @Published var error: String?

    private let api: any RemoteAPI
    private let app: AppModel

    init(app: AppModel) {
        self.app = app
        api = app.env.api
        if let code = app.pendingJoinCode { joinCode = code }
    }

    var canSubmit: Bool {
        email.contains("@") && password.count >= 8 && (!signUp || !name.trimmingCharacters(in: .whitespaces).isEmpty)
    }

    func submit() async {
        busy = true
        defer { busy = false }
        let device = UIDevice.current.name
        do {
            let session: AuthSession
            if signUp {
                session = try await api.signUp(email: email, password: password, name: name, deviceName: device)
            } else {
                session = try await api.signIn(email: email, password: password, deviceName: device)
            }
            password = ""
            await app.signedIn(session)
        } catch let error {
            self.error = ErrorText.text(error)
        }
    }

    func createHousehold() async {
        busy = true
        defer { busy = false }
        do {
            await app.joined(try await api.createHousehold(name: householdName))
        } catch let error {
            self.error = ErrorText.text(error)
        }
    }

    func join() async {
        guard let code = InviteCode.from(joinCode) else {
            error = String(localized: "error_invite")
            return
        }
        busy = true
        defer { busy = false }
        do {
            await app.joined(try await api.joinHousehold(code: code))
        } catch let error {
            self.error = error.status == 404 ? String(localized: "error_invite") : ErrorText.text(error)
        }
    }
}

struct AuthView: View {
    @StateObject private var model: OnboardingViewModel

    init(app: AppModel) {
        _model = StateObject(wrappedValue: OnboardingViewModel(app: app))
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Text("onboarding_title").font(.title2.bold())
                }
                Section {
                    if model.signUp {
                        TextField(String(localized: "field_name"), text: $model.name)
                            .textContentType(.name)
                    }
                    TextField(String(localized: "field_email"), text: $model.email)
                        .textContentType(.emailAddress)
                        .keyboardType(.emailAddress)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    SecureField(String(localized: "field_password"), text: $model.password)
                        .textContentType(model.signUp ? .newPassword : .password)
                    if model.signUp {
                        Text("field_password_hint").font(.footnote).foregroundStyle(.secondary)
                    }
                }
                Section {
                    Button {
                        Task { await model.submit() }
                    } label: {
                        model.signUp ? Text("onboarding_sign_up") : Text("onboarding_sign_in")
                    }
                    .disabled(!model.canSubmit || model.busy)
                    Button {
                        model.signUp.toggle()
                    } label: {
                        model.signUp ? Text("onboarding_switch_to_sign_in") : Text("onboarding_switch_to_sign_up")
                    }
                }
            }
            .navigationTitle(Text("app_name"))
            .errorAlert($model.error)
        }
    }
}

struct HouseholdSetupView: View {
    @StateObject private var model: OnboardingViewModel
    @State private var scanningQR = false
    private let sources: any BarcodeSourceFactory

    init(app: AppModel) {
        _model = StateObject(wrappedValue: OnboardingViewModel(app: app))
        sources = app.env.barcodeSources
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Text("household_intro")
                }
                Section(String(localized: "household_create")) {
                    TextField(String(localized: "household_name"), text: $model.householdName)
                    Button(String(localized: "household_create")) { Task { await model.createHousehold() } }
                        .disabled(model.householdName.trimmingCharacters(in: .whitespaces).isEmpty || model.busy)
                }
                Section(String(localized: "household_join")) {
                    TextField(String(localized: "household_join_code"), text: $model.joinCode)
                        .textInputAutocapitalization(.characters)
                        .autocorrectionDisabled()
                    Button(String(localized: "household_join")) { Task { await model.join() } }
                        .disabled(model.joinCode.isEmpty || model.busy)
                    Button(String(localized: "household_scan_qr")) { scanningQR = true }
                }
            }
            .navigationTitle(Text("household_title"))
            .errorAlert($model.error)
            .sheet(isPresented: $scanningQR) {
                sources.viewfinder(
                    target: .qr,
                    torch: false,
                    onDetect: { code in
                        if let invite = InviteCode.from(code.raw) {
                            model.joinCode = invite
                            scanningQR = false
                            Task { await model.join() }
                        }
                    },
                    onUnavailable: { scanningQR = false }
                )
                .ignoresSafeArea()
            }
        }
    }
}
