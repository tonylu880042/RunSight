// swift-tools-version: 6.0
// Domain 層：只依賴 Foundation，不可 import UIKit / AVFoundation / CoreML。
import PackageDescription

let package = Package(
    name: "RunSightDomain",
    platforms: [.iOS(.v17), .macOS(.v14)],
    products: [.library(name: "RunSightDomain", targets: ["RunSightDomain"])],
    targets: [
        .target(name: "RunSightDomain"),
        .testTarget(name: "RunSightDomainTests", dependencies: ["RunSightDomain"]),
    ]
)
