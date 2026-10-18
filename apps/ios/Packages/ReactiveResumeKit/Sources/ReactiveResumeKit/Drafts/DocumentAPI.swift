import Foundation
import HTTPTypes
import OpenAPIRuntime
import OpenAPIURLSession

/// Reads and writes whole documents as JSON (not through the generated types), so a save sends back every field the
/// server sent, and downloads the account's uploaded pictures. Same credential, refresh and error mapping as the
/// generated client: requests go through `AuthMiddleware`.
public struct DocumentAPI: Sendable {
	public let origin: String
	let accountScope: String?
	let credential: APICredential
	let session: URLSession
	let transport: URLSessionTransport

	public init(origin: String, credential: APICredential, session: URLSession = .shared, accountScope: String? = nil) {
		self.origin = origin
		self.accountScope = accountScope
		self.credential = credential
		self.session = session
		transport = URLSessionTransport(configuration: .init(session: session))
	}

	public enum Kind: String, Sendable, Codable {
		case resume, letter
	}

	private func path(_ kind: Kind, _ id: String) -> String {
		let id = id.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? id
		return kind == .resume ? "/resumes/\(id)" : "/cover-letters/\(id)"
	}

	public func read(_ kind: Kind, id: String) async throws(APIError) -> JSONValue {
		try JSONValue.decoding(await send(.get, path(kind, id)))
	}

	/// `PUT /resumes/{id}` or `PUT /cover-letters/{id}` with exactly `body`; returns the saved document.
	public func update(_ kind: Kind, id: String, body: JSONValue) async throws(APIError) -> JSONValue {
		try JSONValue.decoding(await send(.put, path(kind, id), body: body))
	}

	/// `POST /resumes/import` → the new resume's ID.
	public func importResume(data: JSONValue) async throws(APIError) -> String {
		let id = try JSONValue.decoding(await send(.post, "/resumes/import", body: .object(["data": data])))
		guard let id = id.string else { throw .invalidResponse }
		return id
	}

	/// `POST /cover-letters/import` → the new letter's ID.
	public func importLetter(document: JSONValue) async throws(APIError) -> String {
		let letter = try JSONValue.decoding(await send(.post, "/cover-letters/import", body: .object(["document": document])))
		guard let id = letter["id"]?.string else { throw .invalidResponse }
		return id
	}

	/// Any other JSON route under `/api/openapi` (share settings, statistics, versions), answered as JSON. An empty
	/// answer reads as `null`.
	public func json(_ method: String, _ path: String, body: JSONValue? = nil) async throws(APIError) -> JSONValue {
		let data = try await send(HTTPRequest.Method(method) ?? .get, path, body: body)
		return data.isEmpty ? .null : try JSONValue.decoding(data)
	}

	/// The bytes at `url`. The credential goes only to this server's own addresses; other hosts get a plain request.
	public func download(_ url: URL) async throws(APIError) -> Data {
		guard let base = URL(string: origin), url.host() == base.host(), url.port == base.port, url.scheme == base.scheme else {
			do {
				let response = try await HTTP.urlSession(HTTP.get(url))
				guard response.isSuccess else { throw APIError.network }
				return response.data
			} catch {
				throw APIError(error)
			}
		}
		var path = url.path(percentEncoded: true)
		if let query = url.query(percentEncoded: true) { path += "?\(query)" }
		return try await send(.get, path, base: base)
	}

	private func send(_ method: HTTPRequest.Method, _ path: String, body: JSONValue? = nil, base: URL? = nil) async throws(APIError) -> Data {
		do {
			guard let baseURL = base ?? URL(string: origin + "/api/openapi") else { throw APIError.invalidResponse }
			var request = HTTPRequest(method: method, scheme: nil, authority: nil, path: path)
			request.headerFields[.accept] = "application/json"
			var requestBody: HTTPBody?
			if let body {
				request.headerFields[.contentType] = "application/json"
				requestBody = HTTPBody(try body.data())
			}
			let transport = transport
			let (_, responseBody) = try await AuthMiddleware(credential: credential, accountScope: accountScope).intercept(
				request,
				body: requestBody,
				baseURL: baseURL,
				operationID: "document"
			) { request, body, baseURL in
				try await transport.send(request, body: body, baseURL: baseURL, operationID: "document")
			}
			guard let responseBody else { return Data() }
			return try await Data(collecting: responseBody, upTo: AuthMiddleware.maxBodyBytes)
		} catch {
			throw APIError(error)
		}
	}
}

extension JSONValue {
	static func decoding(_ data: Data) throws(APIError) -> JSONValue {
		do { return try JSONValue(data: data) } catch { throw .invalidResponse }
	}
}
