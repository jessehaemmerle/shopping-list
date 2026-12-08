/// A normalized barcode (SPEC §5.1): EAN-13 or EAN-8.
public struct NormalizedBarcode: Equatable, Hashable, Sendable {
    public let ean: String
    /// In-store / weighed item (EAN-13 prefix 20–29).
    public let isInstore: Bool

    public init(ean: String, isInstore: Bool) {
        self.ean = ean
        self.isInstore = isInstore
    }
}

/// Barcode normalization, identical to the backend and Android
/// implementations; all three run `openapi/testdata/barcodes.json`.
public enum BarcodeNormalizer {
    public static let ean13 = "ean13"
    public static let ean8 = "ean8"
    public static let upca = "upca"
    public static let upce = "upce"
    private static let supported: Set<String> = [ean13, ean8, upca, upce]

    /// GS1 check digit for `body` (the digits without the check digit).
    public static func checkDigit(_ body: String) -> Int {
        var sum = 0
        for (i, char) in body.reversed().enumerated() {
            let digit = Int(String(char)) ?? 0
            sum += digit * (i % 2 == 0 ? 3 : 1)
        }
        return (10 - sum % 10) % 10
    }

    /// Expands an 8-digit UPC-E (number system 0/1, 6 digits, check digit) to UPC-A.
    public static func expandUpcE(_ upce: String) -> String? {
        let c = Array(upce)
        guard c.count == 8, c[0] == "0" || c[0] == "1", c.allSatisfy(\.isASCIIDigit) else { return nil }
        let ns = c[0]
        let d = Array(c[1...6])
        let body: [Character]
        switch d[5] {
        case "0", "1", "2": body = [ns, d[0], d[1], d[5], "0", "0", "0", "0", d[2], d[3], d[4]]
        case "3": body = [ns, d[0], d[1], d[2], "0", "0", "0", "0", "0", d[3], d[4]]
        case "4": body = [ns, d[0], d[1], d[2], d[3], "0", "0", "0", "0", "0", d[4]]
        default: body = [ns, d[0], d[1], d[2], d[3], d[4], "0", "0", "0", "0", d[5]]
        }
        return String(body) + String(c[7])
    }

    /// Returns nil for everything that is discarded silently: unsupported
    /// symbologies, wrong length or characters, wrong check digit. Without a
    /// symbology (manual entry) the type follows from the length.
    public static func normalize(_ raw: String, symbology: String? = nil) -> NormalizedBarcode? {
        if let symbology, !supported.contains(symbology) { return nil }
        let code = String(raw.filter { !$0.isWhitespace })
        guard !code.isEmpty, code.allSatisfy(\.isASCIIDigit) else { return nil }
        let type: String
        if let symbology {
            type = symbology
        } else {
            switch code.count {
            case 13: type = ean13
            case 12: type = upca
            case 8: type = ean8
            default: return nil
            }
        }
        let ean: String?
        switch type {
        case ean13: ean = code.count == 13 ? code : nil
        case ean8: ean = code.count == 8 ? code : nil
        case upca: ean = code.count == 12 ? "0" + code : nil
        case upce: ean = code.count == 8 ? expandUpcE(code).map { "0" + $0 } : nil
        default: ean = nil
        }
        guard let ean, let last = ean.last, let check = Int(String(last)) else { return nil }
        guard checkDigit(String(ean.dropLast())) == check else { return nil }
        return NormalizedBarcode(ean: ean, isInstore: ean.count == 13 && ean.first == "2")
    }
}

extension Character {
    /// Only 0–9 (Character.isNumber would also accept other scripts).
    var isASCIIDigit: Bool { ("0"..."9").contains(self) }
}
