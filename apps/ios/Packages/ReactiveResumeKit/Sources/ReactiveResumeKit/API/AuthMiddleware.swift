import Foundation
import HTTPTypes
import OpenAPIRuntime
import OpenAPIURLSession

/// How API requests prove who is calling.
public enum APICredential: Sendable {
	/// Public reading sends no account credential.
	case anonymous
	/// The OAuth session: bearer token, one shared refresh on 401, then `APIError.sessionExpired`.
	case session(AuthSession)
	#if DEBUG
		/// DEBUG builds only: a server API key (`x-api-key`), for testing against a local http server whose OAuth
		/// callback cannot round-trip to the app.
		case apiKey(String)
	#endif
}

/// Adds the credential and `Accept-Language`, and turns every non-2xx answer into a thrown `APIError`, so screens
/// handle one error type whatever the operation declares.
struct AuthMiddleware: ClientMiddleware {
	let credential: APICredential
	var accountScope: String? = nil
	/// Metadata for non-JSON AI uploads; never replaces transmitted bytes.
	var consentBody: Data? = nil

	/// Bodies are collected so a refreshed request can be sent again. App requests are JSON or a single upload.
	static let maxBodyBytes = 50 * 1024 * 1024

	private struct Attempt: Sendable {
		let response: HTTPTypes.HTTPResponse
		let body: HTTPBody?
		let errorBody: Data?
	}

	func intercept(
		_ request: HTTPTypes.HTTPRequest,
		body: HTTPBody?,
		baseURL: URL,
		operationID: String,
		next: @Sendable (HTTPTypes.HTTPRequest, HTTPBody?, URL) async throws -> (HTTPTypes.HTTPResponse, HTTPBody?)
	) async throws -> (HTTPTypes.HTTPResponse, HTTPBody?) {
		var localized = request
		localized.headerFields[HTTPField.Name("X-Client")!] = AppCompatibility.header
		if let language = Locale.preferredLanguages.first {
			localized.headerFields[.acceptLanguage] = language
		}
		let request = localized
		let bodyData: Data? = if let body { try await Data(collecting: body, upTo: Self.maxBodyBytes) } else { nil }

		var approvedScope: AIConsent.Permit?
		if AIConsent.requiresConsent(method: request.method.rawValue, path: request.path ?? "", body: bodyData) {
			let origin = baseURL.absoluteString.replacingOccurrences(of: "/api/openapi", with: "")
			approvedScope = try await AIConsent.shared.authorize(origin: origin, path: request.path ?? "", body: consentBody ?? bodyData, api: DocumentAPI(origin: origin, credential: credential, accountScope: accountScope))
		}

		let consentScope = approvedScope
		@Sendable func send(_ request: HTTPTypes.HTTPRequest) async throws -> Attempt {
			if let consentScope { try await AIConsent.shared.check(permit: consentScope) }
			try Task.checkCancellation()
			let (response, responseBody) = try await next(request, bodyData.map { HTTPBody($0) }, baseURL)
			guard response.status.kind != .successful else {
				return Attempt(response: response, body: responseBody, errorBody: nil)
			}
			var data = Data()
			if let responseBody { data = try await Data(collecting: responseBody, upTo: Self.maxBodyBytes) }
			await AppCompatibility.observe(status: response.status.code, data: data, url: baseURL)
			return Attempt(response: response, body: nil, errorBody: data)
		}

		let attempt: Attempt
		switch credential {
		case .anonymous:
			attempt = try await send(request)
		case let .session(auth):
			attempt = try await auth.authorized(origin: baseURL.absoluteString, scope: accountScope) { token in
				var authorized = request
				authorized.headerFields[.authorization] = "Bearer \(token)"
				let attempt = try await send(authorized)
				return (attempt, AuthSession.rejectsToken(status: attempt.response.status.code, body: attempt.errorBody ?? Data()))
			}
		#if DEBUG
			case let .apiKey(key):
				var authorized = request
				authorized.headerFields[HTTPField.Name("x-api-key")!] = key
				attempt = try await send(authorized)
		#endif
		}

		guard let errorBody = attempt.errorBody else { return (attempt.response, attempt.body) }
		if case .anonymous = credential {
			throw APIError.response(status: attempt.response.status.code, body: errorBody)
		}
		if AuthSession.rejectsToken(status: attempt.response.status.code, body: errorBody) { throw APIError.sessionExpired }
		throw APIError.response(status: attempt.response.status.code, body: errorBody)
	}
}

extension Client {
	/// The generated client for `origin`'s OpenAPI surface (`<origin>/api/openapi`).
	init(origin: String, credential: APICredential, session: URLSession = .shared, accountScope: String? = nil) throws {
		guard let url = URL(string: origin + "/api/openapi") else { throw APIError.invalidResponse }
		self.init(
			serverURL: url,
			configuration: Configuration(dateTranscoder: .iso8601WithFractionalSeconds),
			transport: URLSessionTransport(configuration: .init(session: session)),
			middlewares: [ExplicitNullMiddleware(), AuthMiddleware(credential: credential, accountScope: accountScope)]
		)
	}
}
