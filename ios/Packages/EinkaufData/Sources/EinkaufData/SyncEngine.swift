import EinkaufCore
import Foundation

public enum SyncOutcome: Equatable, Sendable {
    case done
    /// Network or server problem: try again later (background refresh, path monitor).
    case retry
}

/// Serializes async work. Actors are re-entrant at every `await`, so the
/// engine needs this to make sure two triggers (network back, app resumed,
/// background refresh) never send the same queue twice in parallel.
actor AsyncLock {
    private var locked = false
    private var waiters: [CheckedContinuation<Void, Never>] = []

    func run<T: Sendable>(_ body: @Sendable () async -> T) async -> T {
        if locked {
            await withCheckedContinuation { waiters.append($0) }
        } else {
            locked = true
        }
        let result = await body()
        if waiters.isEmpty {
            locked = false
        } else {
            waiters.removeFirst().resume()
        }
        return result
    }
}

/// Offline-first synchronisation (SPEC §5.4, §7 Offline), same rules as the
/// Android `SyncEngine`. Scans always go through `pending_scans` first.
/// Re-sending after a lost response is safe: the backend is idempotent by
/// `client_event_id`.
public final class SyncEngine: Sendable {
    private let api: any RemoteAPI
    private let store: LocalStore
    private let lock = AsyncLock()
    private let results: ResultBroadcaster

    public init(api: any RemoteAPI, store: LocalStore) {
        self.api = api
        self.store = store
        results = ResultBroadcaster()
    }

    /// Server results of sent scans, for the scan banner.
    public func scanResults() async -> AsyncStream<ScanOutcome> {
        await results.subscribe()
    }

    public func syncAll(listIds: [String]) async -> SyncOutcome {
        await lock.run {
            let a = await self.flushScansLocked()
            let b = await self.flushChangesLocked()
            var c = SyncOutcome.done
            for id in listIds {
                if await self.pullLocked(id) == .retry { c = .retry }
            }
            return [a, b, c].contains(.retry) ? .retry : .done
        }
    }

    public func flushScans() async -> SyncOutcome { await lock.run { await self.flushScansLocked() } }

    public func flushChanges() async -> SyncOutcome { await lock.run { await self.flushChangesLocked() } }

    public func pull(listId: String) async -> SyncOutcome { await lock.run { await self.pullLocked(listId) } }

    /// Removes a scan that was not sent yet. Waits for a running send, so a
    /// scan that is already on its way is never reported as locally undone.
    public func cancelPending(_ clientEventId: String) async -> Bool {
        await lock.run { await self.store.removeScanIfPending(clientEventId) }
    }

    private func flushScansLocked() async -> SyncOutcome {
        let pending = await store.pendingScans()
        for batch in ScanBatching.batches(pending) {
            do {
                let outcomes = try await api.submitScans(batch.map(ScanEventPayload.init))
                var done = Set<String>()
                for outcome in outcomes where outcome.status.isFinal {
                    done.insert(outcome.clientEventId)
                    if let product = outcome.product { await store.upsert(product: product) }
                    if let item = outcome.item {
                        if outcome.status == .removed {
                            await store.deleteItems([item.id])
                        } else {
                            await store.upsertKeepingLocal([item])
                        }
                    }
                    await results.send(outcome)
                }
                await store.removeScans(done)
            } catch let error {
                // 400 would never succeed, and an undecodable answer (status 0) means the
                // server already applied the batch: drop it instead of blocking the queue forever.
                if case .http(400, _) = error {
                    await store.removeScans(Set(batch.map(\.clientEventId)))
                } else if case .http(0, _) = error {
                    await store.removeScans(Set(batch.map(\.clientEventId)))
                } else {
                    return .retry
                }
            }
        }
        return .done
    }

    /// Sends one coalesced change per item. Only the queued rows that went
    /// into it are removed afterwards: taps made while the request was in
    /// flight stay queued, are rebased onto the new version and stay visible.
    private func flushChangesLocked() async -> SyncOutcome {
        let pending = await store.pendingChanges()
        var order: [String] = []
        var rows: [String: [ItemChange]] = [:]
        for change in pending {
            if rows[change.itemId] == nil { order.append(change.itemId) }
            rows[change.itemId, default: []].append(change)
        }
        for itemId in order {
            guard let itemRows = rows[itemId], let change = ItemSync.coalesce(itemRows).first else { continue }
            let sent = itemRows.count
            let outcome = await send(change, allowRetry: true) { [store] in
                await store.removeChanges(for: itemId, first: sent)
            }
            if outcome == .retry { return .retry }
        }
        return .done
    }

    private func send(_ change: ItemChange, allowRetry: Bool, settled: @Sendable () async -> Void) async -> SyncOutcome {
        let patch = ItemPatch(version: change.baseVersion, status: change.status, quantity: change.quantity, name: change.name)
        do {
            let item = try await api.updateItem(id: change.itemId, patch: patch)
            await settled()
            // Re-opening can merge into another open item: the original row is gone on the server.
            if item.id != change.itemId {
                await store.deleteItems([change.itemId])
                await store.removeChanges(for: change.itemId)
            }
            await acceptServer(item)
            return .done
        } catch let error {
            switch error {
            case let .conflict(server):
                switch ItemSync.resolveConflict(local: change, server: server.state) {
                case let .retry(again):
                    if allowRetry { return await send(again, allowRetry: false, settled: settled) }
                    await store.rebaseChanges(for: change.itemId, version: server.version)
                    return .retry
                case .takeServer:
                    await settled()
                    await acceptServer(server)
                    return .done
                }
            case .http(404, _):
                await store.deleteItems([change.itemId])
                await store.removeChanges(for: change.itemId)
                return .done
            case let .http(status, _) where (400 ..< 500).contains(status) && status != 401 && status != 429:
                await settled()
                await store.reapplyPendingChanges([change.itemId])
                return .done
            default:
                return .retry
            }
        }
    }

    private func acceptServer(_ item: CachedItem) async {
        await store.rebaseChanges(for: item.id, version: item.version)
        await store.upsertKeepingLocal([item])
    }

    private func pullLocked(_ listId: String) async -> SyncOutcome {
        let since = await store.cursor(listId)
        let page: ItemsDelta
        do {
            page = try await api.items(listId: listId, since: since)
        } catch let error {
            switch error {
            case .http(400, _) where since != nil:
                // Unknown or broken cursor: full reload.
                await store.setCursor(listId, nil)
                return await pullLocked(listId)
            case .http(404, _):
                await store.replaceItems(in: listId, with: [])
                await store.setCursor(listId, nil)
                return .done
            default:
                return .retry
            }
        }
        if since == nil || page.reset {
            await store.replaceItems(in: listId, with: page.items)
        } else {
            await store.upsert(page.items)
            await store.deleteItems(page.deleted)
        }
        await store.setCursor(listId, page.cursor)
        // Keep not yet sent local changes visible (optimistic UI).
        await store.reapplyPendingChanges()
        return .done
    }
}

/// Fan-out of scan results to every subscriber (banner, history).
actor ResultBroadcaster {
    private var subscribers: [UUID: AsyncStream<ScanOutcome>.Continuation] = [:]

    func subscribe() -> AsyncStream<ScanOutcome> {
        let id = UUID()
        let (stream, continuation) = AsyncStream<ScanOutcome>.makeStream(bufferingPolicy: .bufferingNewest(64))
        subscribers[id] = continuation
        continuation.onTermination = { [weak self] _ in
            Task { await self?.remove(id) }
        }
        return stream
    }

    func send(_ outcome: ScanOutcome) {
        for continuation in subscribers.values { continuation.yield(outcome) }
    }

    private func remove(_ id: UUID) {
        subscribers[id] = nil
    }
}
