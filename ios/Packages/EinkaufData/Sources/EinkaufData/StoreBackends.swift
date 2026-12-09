import Foundation

/// Persistence behind `LocalStore`. A backend is created and used only on the
/// store's actor; `save` runs before the mutating call returns, so a queued
/// scan survives the app being killed right after scanning.
protocol StoreBackend: AnyObject {
    func load() -> LocalStore.Tables
    func save(_ tables: LocalStore.Tables)
}

extension LocalStore.Storage {
    func makeBackend() -> any StoreBackend {
        switch self {
        case .memory:
            return MemoryBackend()
        case .jsonFile(let url):
            return JSONFileBackend(file: url)
        #if canImport(SwiftData)
        case .swiftData(let url):
            if let backend = try? SwiftDataBackend(url: url) { return backend }
            // An unreadable store holds only caches and the offline queue:
            // start empty instead of crashing at launch.
            SwiftDataBackend.removeStore(at: url)
            if let backend = try? SwiftDataBackend(url: url) { return backend }
            return MemoryBackend()
        #endif
        }
    }
}

final class MemoryBackend: StoreBackend {
    func load() -> LocalStore.Tables { LocalStore.Tables() }
    func save(_ tables: LocalStore.Tables) {}
}

/// All tables in one JSON file (Linux, tests).
final class JSONFileBackend: StoreBackend {
    private let file: URL

    init(file: URL) {
        self.file = file
    }

    func load() -> LocalStore.Tables {
        guard let data = try? Data(contentsOf: file), let tables = try? JSONDecoder().decode(LocalStore.Tables.self, from: data) else {
            return LocalStore.Tables()
        }
        return tables
    }

    func save(_ tables: LocalStore.Tables) {
        guard let data = try? JSONEncoder().encode(tables) else { return }
        #if os(iOS)
        try? data.write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        #else
        try? data.write(to: file, options: [.atomic])
        #endif
    }
}
