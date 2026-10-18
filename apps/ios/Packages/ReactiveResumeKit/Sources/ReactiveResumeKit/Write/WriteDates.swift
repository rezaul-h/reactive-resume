import Foundation

/// All locale-aware date interpretation and print formatting belongs to native-core.
public enum WriteDates {
	public static func read(_ text: String, locale: String) async throws -> JSONValue? {
		if text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return .null }
		let input: JSONValue = .object(["value": .string(text), "locale": .string(locale)])
		let result = try await NativeCoreEngine.shared.call("dates.read", json: input.data())
		let reading = try JSONValue(data: result.json)
		guard let year = reading[path: ["endpoint", "year"]]?.number else { return nil }
		let month = reading[path: ["endpoint", "month"]]?.number
		return .string(month.map { String(format: "%04d-%02d", Int(year), Int($0)) } ?? String(format: "%04d", Int(year)))
	}

	public static func format(_ dates: JSONValue, page: JSONValue) async throws -> String {
		var options: JSONValue = .object(["locale": page["locale"] ?? .string("en-US")])
		options["format"] = page["dateFormat"]
		let input: JSONValue = .object(["dates": dates, "options": options])
		return try JSONValue(data: await NativeCoreEngine.shared.call("dates.format", json: input.data()).json).string ?? ""
	}
}
