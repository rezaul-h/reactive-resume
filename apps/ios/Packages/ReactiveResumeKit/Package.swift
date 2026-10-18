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
	targets: [
		// Folders: Auth, Server, DeepLink, HTTP. Later tasks add API (generated OpenAPI client) and NativeCore.
		.target(name: "ReactiveResumeKit"),
		.testTarget(name: "ReactiveResumeKitTests", dependencies: ["ReactiveResumeKit"]),
	],
	swiftLanguageModes: [.v6]
)
