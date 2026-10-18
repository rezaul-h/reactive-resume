import Foundation

/// Any JSON value. Drafts keep documents as JSON so every field the server sends survives a save, whatever the
/// generated types know about, and so the native core receives exactly what the web renders.
public enum JSONValue: Hashable, Sendable, Codable {
	case null
	case bool(Bool)
	case number(Double)
	case string(String)
	case array([JSONValue])
	case object([String: JSONValue])

	public init(from decoder: any Decoder) throws {
		let container = try decoder.singleValueContainer()
		if container.decodeNil() { self = .null }
		else if let value = try? container.decode(Bool.self) { self = .bool(value) }
		else if let value = try? container.decode(Double.self) { self = .number(value) }
		else if let value = try? container.decode(String.self) { self = .string(value) }
		else if let value = try? container.decode([JSONValue].self) { self = .array(value) }
		else { self = .object(try container.decode([String: JSONValue].self)) }
	}

	public func encode(to encoder: any Encoder) throws {
		var container = encoder.singleValueContainer()
		switch self {
		case .null: try container.encodeNil()
		case let .bool(value): try container.encode(value)
		case let .number(value):
			// Whole numbers print without ".0" (the server's Zod `int` fields reject 1.0 in some parsers).
			if value.rounded() == value, abs(value) < 9_007_199_254_740_992 { try container.encode(Int64(value)) }
			else { try container.encode(value) }
		case let .string(value): try container.encode(value)
		case let .array(value): try container.encode(value)
		case let .object(value): try container.encode(value)
		}
	}

	public init(data: Data) throws {
		self = try JSONDecoder().decode(JSONValue.self, from: data)
	}

	public func data() throws -> Data {
		try JSONEncoder().encode(self)
	}

	public subscript(key: String) -> JSONValue? {
		get { if case let .object(object) = self { object[key] } else { nil } }
		set {
			guard case var .object(object) = self else { return }
			object[key] = newValue
			self = .object(object)
		}
	}

	/// The value at a key path such as `["data", "basics", "name"]`.
	public subscript(path path: [String]) -> JSONValue? {
		get { path.reduce(Optional(self)) { $0?[$1] } }
		set {
			guard let first = path.first else { if let newValue { self = newValue }; return }
			var child = self[first] ?? .object([:])
			child[path: Array(path.dropFirst())] = newValue
			self[first] = child
		}
	}

	public var string: String? { if case let .string(value) = self { value } else { nil } }
	public var bool: Bool? { if case let .bool(value) = self { value } else { nil } }
	public var number: Double? { if case let .number(value) = self { value } else { nil } }
	public var array: [JSONValue]? { if case let .array(value) = self { value } else { nil } }
}
