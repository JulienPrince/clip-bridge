// swift-tools-version:5.10
import PackageDescription

let package = Package(
    name: "ClipBridge",
    platforms: [.macOS(.v14)],
    targets: [
        .target(name: "ClipBridgeCore"),
        .executableTarget(name: "ClipBridge", dependencies: ["ClipBridgeCore"]),
        .executableTarget(name: "clipbridge-devserver", dependencies: ["ClipBridgeCore"]),
        .testTarget(name: "ClipBridgeCoreTests", dependencies: ["ClipBridgeCore"], resources: [.copy("Resources")]),
    ]
)
