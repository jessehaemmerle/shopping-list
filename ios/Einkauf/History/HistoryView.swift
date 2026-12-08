import EinkaufData
import SwiftUI

@MainActor
final class HistoryViewModel: ObservableObject {
    @Published private(set) var entries: [HistoryEntry] = []
    @Published private(set) var loaded = false
    @Published var error: String?
    private let scans: ScanRepository

    init(env: AppEnvironment) {
        scans = env.scans
    }

    func load() async {
        do {
            entries = try await scans.history()
        } catch let error {
            self.error = ErrorText.text(error)
        }
        loaded = true
    }

    func undo(_ entry: HistoryEntry) async {
        do {
            let result = try await scans.undo(entry.clientEventId)
            if result == .expired { error = String(localized: "banner_undo_expired") }
        } catch let error {
            self.error = ErrorText.text(error)
        }
        await load()
    }
}

/// Last 50 scans of the household with "Rückgängig" while possible (SPEC §7 "Verlauf").
struct HistoryView: View {
    @StateObject private var model: HistoryViewModel

    init(env: AppEnvironment) {
        _model = StateObject(wrappedValue: HistoryViewModel(env: env))
    }

    var body: some View {
        NavigationStack {
            List {
                if model.loaded && model.entries.isEmpty {
                    Text("history_empty").foregroundStyle(.secondary)
                }
                ForEach(model.entries) { entry in
                    HStack {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(entry.name ?? entry.ean).font(.body.weight(.medium))
                            Text("history_entry \(entry.userName) \(Self.status(entry)) \(entry.scannedAt.formatted(date: .abbreviated, time: .shortened))")
                                .font(.footnote)
                                .foregroundStyle(.secondary)
                        }
                        Spacer()
                        if entry.canUndo() {
                            Button(String(localized: "banner_undo")) { Task { await model.undo(entry) } }
                                .buttonStyle(.bordered)
                        }
                    }
                    .accessibilityElement(children: .combine)
                }
            }
            .refreshable { await model.load() }
            .navigationTitle(Text("tab_history"))
            .task { await model.load() }
            .errorAlert($model.error)
        }
    }

    static func status(_ entry: HistoryEntry) -> String {
        if entry.undoneAt != nil { return String(localized: "history_undone") }
        switch entry.status {
        case .added: return String(localized: "history_status_added")
        case .incremented: return String(localized: "history_status_incremented")
        case .removed: return String(localized: "history_status_removed")
        case .decremented: return String(localized: "history_status_decremented")
        case .notOnList: return String(localized: "history_status_not_on_list")
        case .invalid: return String(localized: "history_status_invalid")
        case .duplicate: return String(localized: "history_status_duplicate")
        }
    }
}
