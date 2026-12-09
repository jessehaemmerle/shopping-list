import BackgroundTasks
import EinkaufData
import Foundation
import Network

/// Sends queued scans and changes "sofort, sonst bei Netzrückkehr" (SPEC §7):
/// NWPathMonitor while the app runs, BGAppRefreshTask in the background.
enum BackgroundSync {
    static let taskId = "at.piepliste.app.sync"

    struct Scheduler: SyncScheduler {
        func schedule() { BackgroundSync.schedule() }
    }

    static let scheduler = Scheduler()

    static func schedule() {
        let request = BGAppRefreshTaskRequest(identifier: taskId)
        request.earliestBeginDate = Date(timeIntervalSinceNow: 15 * 60)
        try? BGTaskScheduler.shared.submit(request)
    }

    /// Call once in `application(_:didFinishLaunchingWithOptions:)`.
    static func register(sync: @escaping @Sendable () async -> SyncOutcome) {
        BGTaskScheduler.shared.register(forTaskWithIdentifier: taskId, using: nil) { bgTask in
            let task = UncheckedBGTask(task: bgTask)
            let work = Task {
                let outcome = await sync()
                task.task.setTaskCompleted(success: outcome == .done)
            }
            task.task.expirationHandler = { work.cancel() }
            schedule()
        }
    }
}

/// `BGTask` is not `Sendable`, but completing it and setting the expiration
/// handler are allowed from any thread.
private struct UncheckedBGTask: @unchecked Sendable {
    let task: BGTask
}

/// Kicks the sync when a usable network path appears.
final class NetworkMonitor: @unchecked Sendable {
    private let monitor = NWPathMonitor()
    private var wasSatisfied = true

    func start(onAvailable: @escaping @Sendable () -> Void) {
        monitor.pathUpdateHandler = { [weak self] path in
            guard let self else { return }
            let satisfied = path.status == .satisfied
            if satisfied, !self.wasSatisfied { onAvailable() }
            self.wasSatisfied = satisfied
        }
        monitor.start(queue: DispatchQueue(label: "at.piepliste.app.network"))
    }
}
