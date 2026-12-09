import EinkaufCore
import EinkaufData
import Foundation
import Observation

/// The shared list (SPEC §7 "Liste", "Einkaufsmodus").
@MainActor
@Observable
final class ListViewModel {
    private(set) var lists: [ListInfo] = []
    private(set) var selectedListId: String?
    private(set) var open: [CategoryGroup<CachedItem>] = []
    private(set) var checked: [CachedItem] = []
    private(set) var shopping: [CachedItem] = []
    private(set) var offline = false
    private(set) var suggestions: [SuggestionInfo] = []
    var error: String?

    private let repo: ListRepository
    private let session: SessionStore
    private let store: LocalStore
    private let sync: SyncCoordinator
    @ObservationIgnored private var tasks: [Task<Void, Never>] = []
    @ObservationIgnored private var suggestionTask: Task<Void, Never>?

    init(env: AppEnvironment) {
        repo = env.lists
        session = env.session
        store = env.store
        sync = env.sync
    }

    func start() {
        guard tasks.isEmpty else { return }
        tasks.append(Task { [weak self, store] in
            for await _ in await store.changes() { await self?.reload() }
        })
        tasks.append(Task { [weak self, sync] in
            for await value in await sync.offlineChanges() { self?.offline = value }
        })
        Task { await refresh() }
    }

    func stop() {
        tasks.forEach { $0.cancel() }
        tasks = []
    }

    func refresh() async {
        do {
            lists = try await repo.refreshLists()
        } catch {
            lists = await repo.cachedLists()
        }
        await reload()
        _ = await repo.sync(listIds: lists.map(\.id))
    }

    private func reload() async {
        if lists.isEmpty { lists = await repo.cachedLists() }
        let stored = session.state.selectedListId
        selectedListId = lists.first(where: { $0.id == stored })?.id ?? lists.first(where: \.isDefault)?.id ?? lists.first?.id
        guard let id = selectedListId else {
            open = []
            checked = []
            shopping = []
            return
        }
        let rows = await repo.items(in: id)
        open = ListLayout.groupOpen(rows, category: \.category, status: \.status, name: \.name)
        checked = rows.filter { $0.status == .checked }.sorted { $0.name.lowercased() < $1.name.lowercased() }
        shopping = ListLayout.shoppingOrder(rows, category: \.category, status: \.status, name: \.name)
    }

    var selectedListName: String { lists.first { $0.id == selectedListId }?.name ?? "" }

    func select(_ id: String) {
        session.selectList(id)
        Task { await reload() }
    }

    func toggle(_ item: CachedItem) {
        Task { await repo.setStatus(item, item.status == .open ? .checked : .open) }
    }

    func setQuantity(_ item: CachedItem, _ quantity: Int) {
        Task { await repo.setQuantity(item, quantity) }
    }

    func rename(_ item: CachedItem, _ name: String) {
        Task { await repo.rename(item, name) }
    }

    /// Name and quantity from the edit sheet as one queued change.
    func edit(_ item: CachedItem, name: String, quantity: Int) {
        Task { await repo.update(item.id, quantity: quantity, name: name) }
    }

    /// Deleting is online-only (no delete queue on the device, docs/DECISIONS.md).
    func delete(_ item: CachedItem) {
        Task {
            do {
                try await repo.delete(item)
            } catch {
                // Typed throws are not inferred inside the Task closure: `error` is `any Error`.
                self.error = (error as? RemoteError) == .network ? String(localized: "list_delete_needs_network") : ErrorText.text(error)
            }
        }
    }

    func clearChecked() {
        guard let id = selectedListId else { return }
        Task {
            do {
                try await repo.clearChecked(listId: id)
            } catch let error {
                self.error = ErrorText.text(error)
            }
        }
    }

    func query(_ text: String) {
        suggestionTask?.cancel()
        suggestionTask = Task {
            try? await Task.sleep(for: .milliseconds(200))
            guard !Task.isCancelled else { return }
            let result = (try? await repo.suggestions(text)) ?? []
            if !Task.isCancelled { suggestions = result }
        }
    }

    func add(name: String, quantity: Int, category: ItemCategory?) {
        guard let id = selectedListId, !name.trimmingCharacters(in: .whitespaces).isEmpty else { return }
        Task {
            do {
                try await repo.add(listId: id, name: name, quantity: quantity, category: category)
                suggestions = []
            } catch let error {
                self.error = ErrorText.text(error)
            }
        }
    }
}
