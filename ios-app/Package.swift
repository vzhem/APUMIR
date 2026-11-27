// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "APUMessageWire",
    platforms: [.iOS(.v15), .macOS(.v12)],
    products: [.library(name: "APUMessageWire", targets: ["APUMessageWire"]), .library(name: "APUMessageStore", targets: ["APUMessageStore"])],
    targets: [
        .systemLibrary(name: "CSQLite", pkgConfig: "sqlite3"),
        .target(name: "APUMessageWire"),
        .target(name: "APUMessageStore", dependencies: ["CSQLite", "APUMessageWire"]),
        .testTarget(name: "APUMessageWireTests", dependencies: ["APUMessageWire"]),
        .testTarget(name: "APUMessageStoreTests", dependencies: ["APUMessageStore", "APUMessageWire"]),
    ]
)
