// swift-tools-version: 6.0
import PackageDescription

// Generated API client (SPEC §3): swift-openapi-generator runs as a build
// plugin on Sources/APIClient/openapi.yaml, a symlink to openapi/openapi.yaml.
// Nothing in this package is written by hand except the transport setup.
let package = Package(
    name: "APIClient",
    platforms: [.iOS(.v16), .macOS(.v13)],
    products: [.library(name: "APIClient", targets: ["APIClient"])],
    dependencies: [
        .package(url: "https://github.com/apple/swift-openapi-generator", from: "1.10.0"),
        .package(url: "https://github.com/apple/swift-openapi-runtime", from: "1.8.0"),
        .package(url: "https://github.com/apple/swift-openapi-urlsession", from: "1.1.0"),
        .package(url: "https://github.com/apple/swift-http-types", from: "1.3.0"),
    ],
    targets: [
        .target(
            name: "APIClient",
            dependencies: [
                .product(name: "OpenAPIRuntime", package: "swift-openapi-runtime"),
                .product(name: "OpenAPIURLSession", package: "swift-openapi-urlsession"),
                .product(name: "HTTPTypes", package: "swift-http-types"),
            ],
            plugins: [.plugin(name: "OpenAPIGenerator", package: "swift-openapi-generator")]
        ),
    ],
    swiftLanguageModes: [.v6]
)
