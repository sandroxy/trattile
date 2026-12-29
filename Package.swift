// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "Trattile",
    platforms: [.iOS(.v15)],
    products: [.library(name: "Trattile", targets: ["Trattile"])],
    targets: [
        .target(name: "Trattile", path: "native/ios/Sources/Trattile"),
        .testTarget(name: "TrattileTests", dependencies: ["Trattile"], path: "native/ios/Tests/TrattileTests")
    ]
)
