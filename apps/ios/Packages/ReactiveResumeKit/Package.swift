// swift-tools-version: 6.2
import PackageDescription

let package = Package(
	name: "ReactiveResumeKit",
	defaultLocalization: "en",
	// macOS only so `swift test` runs on the host; the app ships on iOS.
	platforms: [.iOS(.v26), .macOS(.v26)],
	products: [
		.library(name: "ReactiveResumeKit", targets: ["ReactiveResumeKit"]),
	],
	dependencies: [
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
				.product(name: "OpenAPIRuntime", package: "swift-openapi-runtime"),
				.product(name: "OpenAPIURLSession", package: "swift-openapi-urlsession"),
				.product(name: "HTTPTypes", package: "swift-http-types"),
			],
			plugins: [.plugin(name: "OpenAPIGenerator", package: "swift-openapi-generator")]
		),
		.testTarget(name: "ReactiveResumeKitTests", dependencies: ["ReactiveResumeKit"]),
	],
	swiftLanguageModes: [.v6]
)
