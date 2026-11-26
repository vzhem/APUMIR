// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "APUMessageWire",
    platforms: [.iOS(.v15), .macOS(.v12)],
    products: [.library(name: "APUMessageWire", targets: ["APUMessageWire"])],
    targets: [
        .target(name: "APUMessageWire"),
        .testTarget(name: "APUMessageWireTests", dependencies: ["APUMessageWire"]),
    ]
)
