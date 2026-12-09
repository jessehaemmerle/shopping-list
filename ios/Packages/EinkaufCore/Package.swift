// swift-tools-version: 6.0
import PackageDescription

// Pure Swift rules shared by app, widget and tests (no UIKit, no network).
// Builds on Linux too, so CI can run the barcode vectors without macOS.
let package = Package(
    name: "EinkaufCore",
    platforms: [.iOS(.v17), .macOS(.v14)],
    products: [.library(name: "EinkaufCore", targets: ["EinkaufCore"])],
    targets: [
        .target(name: "EinkaufCore"),
        .testTarget(name: "EinkaufCoreTests", dependencies: ["EinkaufCore"]),
    ],
    swiftLanguageModes: [.v6]
)
