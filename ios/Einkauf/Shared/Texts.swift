import EinkaufCore
import EinkaufData
import SwiftUI

extension ItemCategory {
    var title: String {
        switch self {
        case .obstGemuese: String(localized: "category_obst_gemuese")
        case .brotBackwaren: String(localized: "category_brot_backwaren")
        case .milchprodukte: String(localized: "category_milchprodukte")
        case .fleischFisch: String(localized: "category_fleisch_fisch")
        case .tiefkuehl: String(localized: "category_tiefkuehl")
        case .vorrat: String(localized: "category_vorrat")
        case .getraenke: String(localized: "category_getraenke")
        case .suessesSnacks: String(localized: "category_suesses_snacks")
        case .drogerie: String(localized: "category_drogerie")
        case .sonstiges: String(localized: "category_sonstiges")
        }
    }
}

enum ErrorText {
    static func text(_ error: RemoteError) -> String {
        switch error {
        case .network: return String(localized: "error_network")
        case .conflict: return String(localized: "error_generic")
        case let .http(status, code):
            switch code {
            case "invalid_credentials": return String(localized: "error_invalid_credentials")
            case "email_taken": return String(localized: "error_email_taken")
            case "invalid_invite_code": return String(localized: "error_invite")
            case "rate_limited": return String(localized: "error_rate_limited")
            case "validation_failed": return String(localized: "error_invalid_input")
            default:
                if status == 429 { return String(localized: "error_rate_limited") }
                if status == 400 { return String(localized: "error_invalid_input") }
                return String(localized: "error_generic")
            }
        }
    }

    static func text(_ error: any Error) -> String {
        (error as? RemoteError).map { text($0) } ?? String(localized: "error_generic")
    }
}

/// Shows the first error of a screen as an alert.
struct ErrorAlert: ViewModifier {
    @Binding var message: String?

    func body(content: Content) -> some View {
        content.alert(
            Text(message ?? ""),
            isPresented: Binding(get: { message != nil }, set: { if !$0 { message = nil } })
        ) {
            Button(String(localized: "action_close"), role: .cancel) { message = nil }
        }
    }
}

extension View {
    func errorAlert(_ message: Binding<String?>) -> some View {
        modifier(ErrorAlert(message: message))
    }
}
