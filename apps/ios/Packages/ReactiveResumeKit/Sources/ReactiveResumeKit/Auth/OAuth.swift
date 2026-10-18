import CryptoKit
import Foundation

/// OAuth 2.1 pieces with no state: scopes, redirect, PKCE, the authorize URL and callback parsing.
public enum OAuth {
	public static let scopes = ["openid", "profile", "email", "offline_access", "api:read", "api:write", "api:delete"]
	public static let callbackPath = "/auth/native-callback"
	/// Private-use scheme (RFC 8252 §7.1), only for DEBUG builds against a local http server.
	public static let customScheme = "me.rxresu"

	/// The redirect URI, the same for every https server: `https://rxresu.me/auth/native-callback`. Only the app's
	/// associated domain can complete an `ASWebAuthenticationSession` https callback; a self-hosted host never can.
	/// Any server's dynamic registration accepts a public https redirect. A local http server (DEBUG) needs
	/// `FLAG_ALLOW_UNSAFE_OAUTH_REDIRECT_URI=true` for the custom scheme.
	public static func redirectURI(for origin: String) -> String {
		if origin.hasPrefix("http://") { return "\(customScheme):\(callbackPath)" }
		return "https://\(ServerConfig.appHost)\(callbackPath)"
	}

	/// One sign-in attempt's secrets. Only a redirect carrying the same `state` may use the verifier.
	public struct PKCE: Sendable, Equatable {
		public let verifier: String
		public let challenge: String
		public let state: String

		public init(verifier: String, state: String) {
			self.verifier = verifier
			self.challenge = Self.challenge(for: verifier)
			self.state = state
		}

		public static func generate() -> PKCE {
			PKCE(verifier: randomString(bytes: 32), state: randomString(bytes: 16))
		}

		/// S256: base64url(SHA-256(verifier)) without padding (RFC 7636 §4.2).
		public static func challenge(for verifier: String) -> String {
			base64URL(Data(SHA256.hash(data: Data(verifier.utf8))))
		}
	}

	public static func authorizeURL(discovery: Discovery, clientID: String, origin: String, pkce: PKCE) -> URL {
		var components = URLComponents(url: discovery.authorizationEndpoint, resolvingAgainstBaseURL: false)!
		components.percentEncodedQueryItems = [
			("response_type", "code"),
			("client_id", clientID),
			("redirect_uri", redirectURI(for: origin)),
			("scope", scopes.joined(separator: " ")),
			("state", pkce.state),
			("code_challenge", pkce.challenge),
			("code_challenge_method", "S256"),
			// RFC 8707. Without it the server issues an opaque token the API rejects.
			("resource", origin),
		].map { URLQueryItem(name: $0, value: HTTP.formEncode($1)) }
		return components.url!
	}

	/// The protocol parameters of an authorization response (RFC 6749 §4.1.2, RFC 9207).
	static let protocolParameters: Set<String> = ["code", "state", "iss", "error", "error_description", "error_uri"]

	/// Parses the redirect by hand, from the query only. Throws when a protocol parameter repeats or appears in the
	/// fragment, where an inherited `#iss=` could stand in for the real one.
	public static func parseCallback(_ url: URL) throws(SignInError) -> [String: String] {
		let string = url.absoluteString
		let hashSplit = string.split(separator: "#", maxSplits: 1, omittingEmptySubsequences: false)
		let beforeHash = hashSplit.first.map(String.init) ?? ""
		let fragment = hashSplit.count > 1 ? String(hashSplit[1]) : ""
		let querySplit = beforeHash.split(separator: "?", maxSplits: 1, omittingEmptySubsequences: false)
		let query = querySplit.count > 1 ? String(querySplit[1]) : ""

		if try pairs(fragment).contains(where: { protocolParameters.contains($0.0) }) { throw .invalidResponse }
		var params: [String: String] = [:]
		for (key, value) in try pairs(query) {
			if protocolParameters.contains(key), params[key] != nil { throw .invalidResponse }
			params[key] = value
		}
		return params
	}

	private static func pairs(_ part: String) throws(SignInError) -> [(String, String)] {
		var result: [(String, String)] = []
		for pair in part.split(separator: "&") where !pair.isEmpty {
			let pieces = pair.split(separator: "=", maxSplits: 1, omittingEmptySubsequences: false)
			let decode = { (raw: Substring) -> String? in raw.replacingOccurrences(of: "+", with: " ").removingPercentEncoding }
			guard let key = decode(pieces[0]), let value = pieces.count > 1 ? decode(pieces[1]) : "" else {
				throw .invalidResponse
			}
			result.append((key, value))
		}
		return result
	}

	/// Checks a redirect against its attempt and returns the authorization code.
	public static func code(from callback: URL, pkce: PKCE, discovery: Discovery) throws(SignInError) -> String {
		let params = try parseCallback(callback)
		guard params["state"] == pkce.state else { throw .stateMismatch }
		// RFC 9207: required when advertised; otherwise it must at least not name another issuer.
		let iss = params["iss"]
		if discovery.issParameterSupported ? iss != discovery.issuer : (iss != nil && iss != discovery.issuer) {
			throw .issuerMismatch
		}
		if let error = params["error"] { throw .rejected(code: error, description: params["error_description"]) }
		guard let code = params["code"], !code.isEmpty else { throw .invalidResponse }
		return code
	}

	static func randomString(bytes count: Int) -> String {
		var generator = SystemRandomNumberGenerator()
		return base64URL(Data((0..<count).map { _ in UInt8.random(in: .min ... .max, using: &generator) }))
	}

	static func base64URL(_ data: Data) -> String {
		data.base64EncodedString()
			.replacingOccurrences(of: "+", with: "-")
			.replacingOccurrences(of: "/", with: "_")
			.replacingOccurrences(of: "=", with: "")
	}
}

public enum SignInError: Error, Equatable, Sendable {
	/// The person closed the browser.
	case cancelled
	case serverNotAllowed
	case unavailable(ServerError)
	case invalidResponse
	case stateMismatch
	case issuerMismatch
	/// The authorization or token endpoint answered with an OAuth error code.
	case rejected(code: String, description: String?)
	case registrationFailed(status: Int)
	case network
}
