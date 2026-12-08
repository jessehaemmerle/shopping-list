import Foundation

/// What the scan banner says (SPEC §2 step 3, §7 "Scannen").
public enum BannerContent: Equatable, Sendable {
    case added(name: String, quantity: Int)
    case unknown(quantity: Int)
    case removed(name: String)
    case notOnList(name: String)
    case savedOffline
    case undone
    case undoExpired

    public var isUnknown: Bool {
        if case .unknown = self { return true }
        return false
    }

    public var undoable: Bool {
        switch self {
        case .added, .unknown, .removed, .savedOffline: true
        case .notOnList, .undone, .undoExpired: false
        }
    }
}

public enum ScanBannerRules {
    /// Banner the moment the scan was queued, from the cached product.
    public static func local(_ scan: LocalScan) -> BannerContent? {
        guard let product = scan.cached else { return nil }
        if !scan.add { return .removed(name: product.name) }
        if product.needsName { return .unknown(quantity: scan.quantity) }
        return .added(name: product.name, quantity: scan.quantity)
    }

    /// Banner from the server result (merged quantity, real name).
    public static func server(_ outcome: ScanOutcome, scan: LocalScan) -> BannerContent? {
        let name = outcome.item?.name ?? outcome.product?.name ?? scan.ean
        switch outcome.status {
        case .added, .incremented:
            if outcome.item?.needsName == true { return .unknown(quantity: outcome.item?.quantity ?? scan.quantity) }
            return .added(name: name, quantity: outcome.item?.quantity ?? scan.quantity)
        case .removed, .decremented:
            return .removed(name: name)
        case .notOnList:
            return .notOnList(name: name)
        case .invalid, .duplicate:
            return nil
        }
    }
}
