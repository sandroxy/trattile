// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "Trattile",
    platforms: [.iOS(.v15)],
    products: [
        .library(name: "Trattile", targets: ["Trattile"]),
        .library(name: "TrattileMath", targets: ["TrattileMath"])
    ],
    targets: [
        .target(name: "Trattile", path: "native/ios/Sources/Trattile"),
        .target(name: "TrattileMath", path: "native/ios/Sources/TrattileMath"),
        .testTarget(name: "TrattileTests", dependencies: ["Trattile", "TrattileMath"], path: "native/ios/Tests/TrattileTests",
                    resources: [.process("Cases")])
    ]
)
