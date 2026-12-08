// swift-tools-version: 6.0
import PackageDescription

// Offline store, sync engine, live events and repositories (SPEC §5.4, §7 Offline).
let package = Package(
    name: "EinkaufData",
    platforms: [.iOS(.v16), .macOS(.v13)],
    products: [.library(name: "EinkaufData", targets: ["EinkaufData"])],
    dependencies: [
        .package(path: "../APIClient"),
        .package(path: "../EinkaufCore"),
        .package(url: "https://github.com/apple/swift-openapi-runtime", from: "1.8.0"),
        .package(url: "https://github.com/apple/swift-http-types", from: "1.3.0"),
    ],
    targets: [
        .target(
            name: "EinkaufData",
            dependencies: [
                "APIClient",
                "EinkaufCore",
                .product(name: "OpenAPIRuntime", package: "swift-openapi-runtime"),
                .product(name: "HTTPTypes", package: "swift-http-types"),
            ]
        ),
        .testTarget(name: "EinkaufDataTests", dependencies: ["EinkaufData"]),
    ],
    swiftLanguageModes: [.v6]
)
