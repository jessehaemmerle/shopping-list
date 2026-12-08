import Foundation

public enum LiveEvent: Equatable, Sendable {
    /// (Re)connected: run a delta sync with the last cursor.
    case connected
    case event(ServerEvent)
}

/// Keeps one SSE connection open while the app is in the foreground and
/// reconnects with backoff (1 s doubling up to 30 s, reset after a
/// successful connect). Stops on 401 (the session is gone).
public struct LiveEvents: Sendable {
    private let api: any RemoteAPI
    private let sleep: @Sendable (Duration) async throws -> Void

    public init(api: any RemoteAPI, sleep: @escaping @Sendable (Duration) async throws -> Void = { try await Task.sleep(for: $0) }) {
        self.api = api
        self.sleep = sleep
    }

    public func stream() -> AsyncStream<LiveEvent> {
        let api = api
        let sleep = sleep
        return AsyncStream { continuation in
            let task = Task {
                var delay = 1.0
                while !Task.isCancelled {
                    do {
                        for try await event in api.events() {
                            if event == .ready {
                                delay = 1
                                continuation.yield(.connected)
                            } else {
                                continuation.yield(.event(event))
                            }
                        }
                    } catch {
                        if let remote = error as? RemoteError, remote.status == 401 { break }
                    }
                    if Task.isCancelled { break }
                    try? await sleep(.seconds(delay))
                    delay = min(delay * 2, 30)
                }
                continuation.finish()
            }
            continuation.onTermination = { _ in task.cancel() }
        }
    }
}
