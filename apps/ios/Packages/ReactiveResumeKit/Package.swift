// swift-tools-version: 6.2
import Foundation
import PackageDescription

// The native core (QuickJS + Forme) is built from packages/native-core, never committed. Stop here with the command
// rather than with SwiftPM's "does not exist" error.
let nativeCore = "../../../../packages/native-core/dist/ios/NativeCore.xcframework"
let packageDirectory = URL(filePath: #filePath).deletingLastPathComponent()
guard FileManager.default.fileExists(atPath: packageDirectory.appending(path: nativeCore).path(percentEncoded: false)) else {
	fatalError("NativeCore.xcframework is missing. Build it first: pnpm --filter @reactive-resume/native-core build:ios")
}

let package = Package(
	name: "ReactiveResumeKit",
	defaultLocalization: "en",
	// macOS only so `swift test` runs on the host; the app ships on iOS.
	platforms: [.iOS(.v26), .macOS(.v26)],
	products: [
		.library(name: "ReactiveResumeKit", targets: ["ReactiveResumeKit"]),
	],
	dependencies: [
		.package(url: "https://github.com/gonzalezreal/swift-markdown-ui", exact: "2.4.1"),
		.package(url: "https://github.com/scinfu/SwiftSoup", exact: "2.14.3"),
		// Pinned exactly: the versions API-N1 verified against the committed spec.
		.package(url: "https://github.com/apple/swift-openapi-generator", exact: "1.14.1"),
		.package(url: "https://github.com/apple/swift-openapi-runtime", exact: "1.13.1"),
		.package(url: "https://github.com/apple/swift-openapi-urlsession", exact: "1.3.2"),
		// Already resolved through the runtime; named because the auth middleware's signature uses its types.
		.package(url: "https://github.com/apple/swift-http-types", from: "1.0.0"),
	],
	targets: [
		// Folders: Auth, Server, DeepLink, HTTP, API (generated client + middleware), Library (documents + cache).
		.target(
			name: "ReactiveResumeKit",
			dependencies: [
				.product(name: "SwiftSoup", package: "SwiftSoup"),
				.product(name: "MarkdownUI", package: "swift-markdown-ui"),
				.product(name: "OpenAPIRuntime", package: "swift-openapi-runtime"),
				.product(name: "OpenAPIURLSession", package: "swift-openapi-urlsession"),
				.product(name: "HTTPTypes", package: "swift-http-types"),
				// iOS slices only (device + simulator); `swift test` on the Mac builds without it.
				.target(name: "NativeCore", condition: .when(platforms: [.iOS])),
			],
			plugins: [.plugin(name: "OpenAPIGenerator", package: "swift-openapi-generator")]
		),
		.binaryTarget(name: "NativeCore", path: nativeCore),
		.testTarget(name: "ReactiveResumeKitTests", dependencies: ["ReactiveResumeKit"], resources: [.copy("Fixtures")]),
	],
	swiftLanguageModes: [.v6]
)
