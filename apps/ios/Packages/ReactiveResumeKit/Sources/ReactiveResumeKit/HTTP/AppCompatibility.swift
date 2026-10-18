import Foundation

/// One identity for generated, raw, upload and streaming transports.
public enum AppCompatibility {
	// Raise only when adopting a newer server contract. Missing versions show a warning, never a gate.
	public static let minimumServerVersion = "6.0.4"
	public static var build: Int { Int(Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "0") ?? 0 }
	public static var header: String {
		header(version: Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "0.0.0", build: build)
	}
	public static func header(version: String, build: Int) -> String { "ios/\(version) (\(build))" }
	public static func blocked(build: Int, minimum: Int?) -> Bool { minimum.map { $0 > build } ?? false }
	public static func requiredMinimum(status: Int, data: Data) -> Int? {
		guard status == 426,
			let value = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
			value["code"] as? String == "APP_UPDATE_REQUIRED" else { return nil }
		return (value["data"] as? [String: Any])?["minimumBuild"] as? Int ?? (build + 1)
	}
	public static func serverTooOld(_ version: String?) -> Bool {
		guard let version else { return true }
		let parts = (version.split(whereSeparator: { $0 == "-" || $0 == "+" }).first ?? "").split(separator: ".").prefix(3).compactMap { Int($0) }
		guard parts.count == 3 else { return true }
		let minimum = minimumServerVersion.split(separator: ".").compactMap { Int($0) }
		return parts.lexicographicallyPrecedes(minimum) || (parts == minimum && version.contains("-"))
	}
	public static func observe(status: Int, data: Data, url: URL) async {
		if let minimum = requiredMinimum(status: status, data: data), let origin = ServerConfig.origin(from: url.absoluteString) {
			await CompatibilityStore.shared.requireUpdate(origin: origin, minimum: minimum)
		}
	}
}

public struct CompatibilityAnswer: Codable, Sendable, Equatable {
	public var minimum: Int?
	public var serverTooOld: Bool
}

/// Actor keeps persistence and network off the UI thread; keys bind answers to server origins.
public actor CompatibilityStore {
	public static let shared = CompatibilityStore()
	private var answers: [String: CompatibilityAnswer] = [:]
	private let defaults: UserDefaults
	public init(suiteName: String? = nil) { defaults = suiteName.flatMap(UserDefaults.init(suiteName:)) ?? .standard }
	private func key(_ origin: String) -> String { "compatibility." + origin }
	public func answer(origin: String) -> CompatibilityAnswer? {
		if let answer = answers[origin] { return answer }
		guard let data = defaults.data(forKey: key(origin)), let answer = try? JSONDecoder().decode(CompatibilityAnswer.self, from: data) else { return nil }
		answers[origin] = answer
		return answer
	}
	private func save(_ answer: CompatibilityAnswer, origin: String) {
		answers[origin] = answer
		defaults.set(try? JSONEncoder().encode(answer), forKey: key(origin))
		NotificationCenter.default.post(name: .compatibilityChanged, object: nil)
	}
	public func requireUpdate(origin: String, minimum: Int) {
		var next = answer(origin: origin) ?? CompatibilityAnswer(minimum: nil, serverTooOld: false)
		next.minimum = max(next.minimum ?? 0, minimum)
		save(next, origin: origin)
	}
	public func refresh(origin: String, transport: HTTPTransport = HTTP.urlSession) async {
		guard let url = URL(string: origin + "/api/openapi/flags") else { return }
		let previous = answer(origin: origin)
		do {
			var request = HTTP.get(url)
			request.cachePolicy = .reloadIgnoringLocalCacheData
			let response = try await transport(request)
			guard response.isSuccess, let flags = try JSONSerialization.jsonObject(with: response.data) as? [String: Any] else { return }
			guard answer(origin: origin) == previous else { return } // A newer 426/flags answer wins.
			let minimum = (flags["minimumAppBuild"] as? [String: Any])?["ios"] as? Int
			save(CompatibilityAnswer(minimum: minimum ?? answer(origin: origin)?.minimum, serverTooOld: AppCompatibility.serverTooOld(flags["serverVersion"] as? String)), origin: origin)
		} catch { /* Unknown/offline retains the last answer. */ }
	}
}

public extension Notification.Name {
	static let compatibilityChanged = Notification.Name("me.rxresu.compatibilityChanged")
}
