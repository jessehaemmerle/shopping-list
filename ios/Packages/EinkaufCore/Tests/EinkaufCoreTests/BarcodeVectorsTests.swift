import EinkaufCore
import Foundation
import XCTest

/// Runs the shared vectors from openapi/testdata/barcodes.json (SPEC §5.1).
final class BarcodeVectorsTests: XCTestCase {
    struct Vector: Decodable {
        let input: String
        let symbology: String?
        let expected: String?
        let instore: Bool
        let note: String
    }

    struct Vectors: Decodable {
        let vectors: [Vector]
    }

    private func loadVectors() throws -> [Vector] {
        // repo/ios/Packages/EinkaufCore/Tests/EinkaufCoreTests/<file> → repo/openapi/testdata
        var url = URL(fileURLWithPath: #filePath)
        for _ in 0 ..< 6 { url.deleteLastPathComponent() }
        let file = url.appendingPathComponent("openapi/testdata/barcodes.json")
        return try JSONDecoder().decode(Vectors.self, from: Data(contentsOf: file)).vectors
    }

    func testAllSharedVectors() throws {
        let vectors = try loadVectors()
        XCTAssertGreaterThan(vectors.count, 30)
        var failures: [String] = []
        for v in vectors {
            let result = BarcodeNormalizer.normalize(v.input, symbology: v.symbology)
            let expected = v.expected.map { NormalizedBarcode(ean: $0, isInstore: v.instore) }
            if result != expected {
                failures.append("\(v.input) [\(v.symbology ?? "-")] (\(v.note)): expected \(String(describing: expected)), got \(String(describing: result))")
            }
        }
        XCTAssertTrue(failures.isEmpty, failures.joined(separator: "\n"))
    }

    func testCheckDigitAndUpcE() {
        XCTAssertEqual(BarcodeNormalizer.checkDigit("401234567890"), 1)
        XCTAssertEqual(BarcodeNormalizer.expandUpcE("04252614"), "042100005264")
        XCTAssertNil(BarcodeNormalizer.expandUpcE("24252614"))
    }
}
