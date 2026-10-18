import Foundation

/// A response with its status and body. Headers are not needed yet.
public struct HTTPResponse: Sendable {
	public let status: Int
	public let data: Data

	public init(status: Int, data: Data) {
		self.status = status
		self.data = data
	}

	public var isSuccess: Bool { (200..<300).contains(status) }

	public func decode<T: Decodable>(_ type: T.Type) throws -> T {
		try JSONDecoder().decode(type, from: data)
	}
}

/// Sends one request. The app uses `HTTP.urlSession`; tests pass a closure.
public typealias HTTPTransport = @Sendable (URLRequest) async throws -> HTTPResponse

public enum HTTP {
	/// Default timeout for auth and discovery requests.
	public static let timeout: TimeInterval = 15

	public static let urlSession: HTTPTransport = { request in
		var request = request
		request.setValue(AppCompatibility.header, forHTTPHeaderField: "X-Client")
		let (data, response) = try await URLSession.shared.data(for: request)
		guard let http = response as? HTTPURLResponse else { throw URLError(.badServerResponse) }
		if let url = request.url { await AppCompatibility.observe(status: http.statusCode, data: data, url: url) }
		return HTTPResponse(status: http.statusCode, data: data)
	}

	public static func get(_ url: URL) -> URLRequest {
		var request = URLRequest(url: url, timeoutInterval: timeout)
		request.setValue("application/json", forHTTPHeaderField: "Accept")
		return request
	}

	public static func postJSON(_ url: URL, body: some Encodable) throws -> URLRequest {
		var request = URLRequest(url: url, timeoutInterval: timeout)
		request.httpMethod = "POST"
		request.setValue("application/json", forHTTPHeaderField: "Content-Type")
		request.setValue("application/json", forHTTPHeaderField: "Accept")
		request.httpBody = try JSONEncoder().encode(body)
		return request
	}

	/// `application/x-www-form-urlencoded`, as the OAuth token and revocation endpoints expect.
	public static func postForm(_ url: URL, fields: [(String, String)]) -> URLRequest {
		var request = URLRequest(url: url, timeoutInterval: timeout)
		request.httpMethod = "POST"
		request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
		request.setValue("application/json", forHTTPHeaderField: "Accept")
		request.httpBody = Data(fields.map { "\(formEncode($0))=\(formEncode($1))" }.joined(separator: "&").utf8)
		return request
	}

	private static let unreserved = CharacterSet(charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~")

	static func formEncode(_ value: String) -> String {
		value.addingPercentEncoding(withAllowedCharacters: unreserved) ?? value
	}
}
