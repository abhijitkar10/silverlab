// swift-tools-version:5.9
import PackageDescription

// The app compiles Core itself. This is for building and testing it on a Mac without Xcode: swift run -c release Check
let package = Package(name: "SilverCore", platforms: [.macOS(.v13), .iOS(.v16)], products: [.library(name: "SilverCore", targets: ["SilverCore"])], targets: [
    .target(name: "SilverCore", path: "Core", exclude: ["Tests", "API.md"], swiftSettings: [.unsafeFlags(["-enable-testing"])]),
    .executableTarget(name: "Check", dependencies: ["SilverCore"], path: "Core/Tests", exclude: ["golden"]),
])
