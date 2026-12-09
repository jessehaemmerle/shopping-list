import EinkaufCore
import EinkaufData
import Foundation
import Observation

struct Banner: Equatable {
    var clientEventId: String?
    var content: BannerContent
    var undoable: Bool
}

/// Scan screen (SPEC §2, §7 "Scannen"): normalize, filter duplicates, queue,
/// show the banner at once and refine it with the server answer.
@MainActor
@Observable
final class ScanViewModel {
    var addMode = true
    var quantity = 1
    var torch = false
    private(set) var cameraUnavailable = false
    private(set) var banner: Banner?
    private(set) var lists: [ListInfo] = []
    private(set) var selectedListId: String?
    private(set) var pendingCount = 0
    var manualError = false

    static let bannerSeconds: Double = 4
    /// Without a cached product the banner waits this long for the server.
    static let serverWaitSeconds: Double = 1.5

    private let scans: ScanRepository
    private let listRepo: ListRepository
    private let session: SessionStore
    private let feedback: any ScanFeedback
    private let store: LocalStore
    @ObservationIgnored private var filter = DuplicateScanFilter()
    @ObservationIgnored private var awaiting: [String: CheckedContinuation<ScanOutcome?, Never>] = [:]
    @ObservationIgnored private var arrived: [String: ScanOutcome] = [:]
    @ObservationIgnored private var expected: Set<String> = []
    @ObservationIgnored private var bannerTask: Task<Void, Never>?
    @ObservationIgnored private var tasks: [Task<Void, Never>] = []

    init(env: AppEnvironment) {
        scans = env.scans
        listRepo = env.lists
        session = env.session
        feedback = env.feedback
        store = env.store
    }

    func start() {
        guard tasks.isEmpty else { return }
        tasks.append(Task { [weak self, scans] in
            for await outcome in await scans.results() {
                self?.deliver(outcome)
            }
        })
        tasks.append(Task { [weak self, store] in
            for await _ in await store.changes() {
                await self?.refreshCounts()
            }
        })
        Task { await loadLists() }
    }

    func stop() {
        tasks.forEach { $0.cancel() }
        tasks = []
    }

    func loadLists() async {
        // `??` takes a non-async autoclosure: no `await` on its right-hand side.
        if let fresh = try? await listRepo.refreshLists() { lists = fresh } else { lists = await listRepo.cachedLists() }
        resolveSelection()
        await refreshCounts()
    }

    private func refreshCounts() async {
        pendingCount = await scans.pendingCount()
        if lists.isEmpty {
            lists = await listRepo.cachedLists()
            resolveSelection()
        }
    }

    private func resolveSelection() {
        let stored = session.state.selectedListId
        selectedListId = lists.first(where: { $0.id == stored })?.id ?? lists.first(where: \.isDefault)?.id ?? lists.first?.id
    }

    func selectList(_ id: String) {
        session.selectList(id)
        selectedListId = id
    }

    func setQuantity(_ q: Int) {
        quantity = min(max(q, 1), 99)
    }

    func markCameraUnavailable() {
        cameraUnavailable = true
    }

    /// Camera detections: invalid codes are ignored silently, the same code within 2 s once.
    func onDetected(_ code: DetectedBarcode, now: Double = Date().timeIntervalSinceReferenceDate) {
        guard let normalized = BarcodeNormalizer.normalize(code.raw, symbology: code.symbology) else { return }
        guard filter.accept(normalized.ean, now: now) else { return }
        submit(normalized.ean)
    }

    /// "EAN eintippen": false (and an error) for invalid input.
    @discardableResult
    func onManualEntry(_ input: String) -> Bool {
        guard let normalized = BarcodeNormalizer.normalize(input) else {
            manualError = true
            return false
        }
        manualError = false
        submit(normalized.ean)
        return true
    }

    private func submit(_ ean: String) {
        let add = addMode
        let qty = quantity
        let listId = selectedListId
        Task {
            // Expected before queueing: the server answer can arrive before submit() returns.
            let id = UUID().uuidString.lowercased()
            expected.insert(id)
            defer {
                expected.remove(id)
                arrived[id] = nil
            }
            let local = await scans.submit(ean: ean, add: add, quantity: qty, listId: listId, clientEventId: id)
            if let content = ScanBannerRules.local(local) {
                show(local, content)
                if content.isUnknown { feedback.unknown() } else { feedback.success() }
                // Refine with the server answer (merged quantity) when it comes.
                if let outcome = await wait(for: id, seconds: 5), let refined = ScanBannerRules.server(outcome, scan: local) {
                    refine(local.clientEventId, refined)
                }
            } else {
                let outcome = await wait(for: id, seconds: Self.serverWaitSeconds)
                // No answer yet: saved locally. An answer without content (invalid, duplicate): no banner, no haptic.
                let content: BannerContent? = if let outcome { ScanBannerRules.server(outcome, scan: local) } else { .savedOffline }
                if let content {
                    if content.isUnknown { feedback.unknown() } else { feedback.success() }
                    show(local, content)
                }
            }
        }
    }

    /// The server result of scan `id`, or nil after `seconds`.
    private func wait(for id: String, seconds: Double) async -> ScanOutcome? {
        if let done = arrived.removeValue(forKey: id) { return done }
        let timer = Task {
            try? await Task.sleep(for: .seconds(seconds))
            guard !Task.isCancelled else { return }
            awaiting.removeValue(forKey: id)?.resume(returning: nil)
        }
        defer { timer.cancel() }
        return await withCheckedContinuation { awaiting[id] = $0 }
    }

    private func deliver(_ outcome: ScanOutcome) {
        if let continuation = awaiting.removeValue(forKey: outcome.clientEventId) {
            continuation.resume(returning: outcome)
        } else if expected.contains(outcome.clientEventId) {
            arrived[outcome.clientEventId] = outcome
        }
    }

    private func show(_ local: LocalScan, _ content: BannerContent) {
        banner = Banner(clientEventId: local.clientEventId, content: content, undoable: content.undoable)
        feedback.announce(BannerText.text(content))
        scheduleHide(for: local.clientEventId, after: Self.bannerSeconds)
    }

    private func refine(_ clientEventId: String, _ content: BannerContent) {
        guard banner?.clientEventId == clientEventId, banner?.content != content else { return }
        banner = Banner(clientEventId: clientEventId, content: content, undoable: content.undoable)
    }

    private func scheduleHide(for clientEventId: String?, after seconds: Double) {
        bannerTask?.cancel()
        bannerTask = Task {
            try? await Task.sleep(for: .seconds(seconds))
            guard !Task.isCancelled, banner?.clientEventId == clientEventId else { return }
            banner = nil
        }
    }

    func undo() {
        guard let current = banner, current.undoable, let id = current.clientEventId else { return }
        bannerTask?.cancel()
        banner?.undoable = false
        Task {
            let result = try? await scans.undo(id)
            let content: BannerContent = result == .undone ? .undone : .undoExpired
            banner = Banner(clientEventId: nil, content: content, undoable: false)
            feedback.announce(BannerText.text(content))
            // An undone scan may be scanned again right away.
            filter.reset()
            scheduleHide(for: nil, after: 1.5)
        }
    }

    func dismissBanner() {
        bannerTask?.cancel()
        banner = nil
    }
}

enum BannerText {
    static func text(_ content: BannerContent) -> String {
        switch content {
        case let .added(name, quantity): String(localized: "banner_added \(name) \(quantity)")
        case let .unknown(quantity): String(localized: "banner_unknown \(quantity)")
        case let .removed(name): String(localized: "banner_removed \(name)")
        case let .notOnList(name): String(localized: "banner_not_on_list \(name)")
        case .savedOffline: String(localized: "banner_saved_offline")
        case .undone: String(localized: "banner_undone")
        case .undoExpired: String(localized: "banner_undo_expired")
        }
    }
}
