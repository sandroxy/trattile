// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "Trattile",
    platforms: [.iOS(.v15)],
    products: [
        .library(name: "Trattile", targets: ["Trattile"]),
        .library(name: "TrattileMath", targets: ["TrattileMath"]),
        .library(name: "TrattileReading", targets: ["TrattileReading"])
    ],
    targets: [
        .target(name: "Trattile", path: "native/ios/Sources/Trattile"),
        .target(name: "TrattileMath", path: "native/ios/Sources/TrattileMath"),
        .target(name: "TrattileReading", dependencies: ["Trattile"], path: "native/ios/Sources/TrattileReading"),
        .testTarget(name: "TrattileTests", dependencies: ["Trattile", "TrattileMath", "TrattileReading"], path: "native/ios/Tests/TrattileTests",
                    resources: [.process("Cases")])
    ]
)
