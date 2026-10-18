import Foundation

public enum ServerConfig {
	/// The official server, and the app's associated domain (Universal Links, OAuth callback).
	public static let defaultOrigin = "https://rxresu.me"
	public static let appHost = "rxresu.me"

	/// Hosts a DEBUG build may reach over http: the simulator's own machine.
	static let developmentHosts: Set<String> = ["localhost", "127.0.0.1"]

	/// Accepts `resume.example.org`, `https://resume.example.org/dashboard` and the like. Returns the origin
	/// (`scheme://host[:port]`, lowercased host) or nil.
	public static func origin(from input: String) -> String? {
		let trimmed = input.trimmingCharacters(in: .whitespacesAndNewlines)
		guard !trimmed.isEmpty, trimmed.rangeOfCharacter(from: .whitespacesAndNewlines) == nil else { return nil }
		let withScheme = trimmed.range(of: #"^[A-Za-z][A-Za-z0-9+.-]*://"#, options: .regularExpression) == nil
			? "https://\(trimmed)" : trimmed
		guard
			let components = URLComponents(string: withScheme),
			let scheme = components.scheme?.lowercased(), scheme == "https" || scheme == "http",
			let host = components.host?.lowercased(), !host.isEmpty,
			components.user == nil, components.password == nil,
			host.contains(".") || host == "localhost"
		else { return nil }
		let defaultPort = scheme == "https" ? 443 : 80
		let port = components.port.flatMap { $0 == defaultPort ? nil : ":\($0)" } ?? ""
		return "\(scheme)://\(host)\(port)"
	}

	/// https only. DEBUG builds may also use http on this machine, for a local dev server.
	public static func isAllowed(_ origin: String) -> Bool {
		if origin.hasPrefix("https://") { return true }
		#if DEBUG
			guard origin.hasPrefix("http://"), let host = URLComponents(string: origin)?.host else { return false }
			return developmentHosts.contains(host)
		#else
			return false
		#endif
	}

	/// The host shown to people: `rxresu.me`, `resume.example.org:8443`.
	public static func displayHost(_ origin: String) -> String {
		origin.replacingOccurrences(of: "https://", with: "")
	}
}

/// Why a server cannot be used.
public enum ServerError: Error, Equatable, Sendable {
	/// Nothing answered like a Reactive Resume server.
	case unreachable
	/// A Reactive Resume server without app sign-in (no registration endpoint or no `offline_access`).
	case outdated
	/// Its metadata names another origin as issuer or endpoint host.
	case mismatch
}

/// The OAuth authorization server metadata the app needs (RFC 8414).
public struct Discovery: Sendable, Equatable {
	public let issuer: String
	public let authorizationEndpoint: URL
	public let tokenEndpoint: URL
	public let registrationEndpoint: URL
	public let revocationEndpoint: URL?
	public let userinfoEndpoint: URL?
	/// RFC 9207: the authorization response carries `iss`, which must then equal `issuer`.
	public let issParameterSupported: Bool
}

/// Public feature flags (`GET /api/openapi/flags`).
public struct ServerFlags: Decodable, Sendable, Equatable {
	public let disableSignups: Bool
	public let disableEmailAuth: Bool
	public let allowGuestLogin: Bool

	public init(disableSignups: Bool, disableEmailAuth: Bool, allowGuestLogin: Bool) {
		self.disableSignups = disableSignups
		self.disableEmailAuth = disableEmailAuth
		self.allowGuestLogin = allowGuestLogin
	}
}

/// Discovery and flags for one server. Discovery is cached for the app's lifetime.
public actor ServerDirectory {
	private let transport: HTTPTransport
	private var discoveries: [String: Discovery] = [:]

	public init(transport: @escaping HTTPTransport = HTTP.urlSession) {
		self.transport = transport
	}

	public func flags(origin: String) async throws -> ServerFlags {
		let response = try await transport(HTTP.get(URL(string: "\(origin)/api/openapi/flags")!))
		guard response.isSuccess else { throw ServerError.unreachable }
		return try response.decode(ServerFlags.self)
	}

	/// Reads `/.well-known/oauth-authorization-server` and checks the server can sign the app in.
	public func discover(origin: String) async throws -> Discovery {
		if let cached = discoveries[origin] { return cached }

		let metadata: Metadata
		do {
			let response = try await transport(HTTP.get(URL(string: "\(origin)/.well-known/oauth-authorization-server")!))
			guard response.isSuccess else { throw ServerError.unreachable }
			metadata = try response.decode(Metadata.self)
		} catch {
			// A Reactive Resume server that predates app sign-in still answers its flags.
			let isReactiveResume = (try? await flags(origin: origin)) != nil
			throw isReactiveResume ? ServerError.outdated : ServerError.unreachable
		}

		guard
			let authorization = metadata.authorization_endpoint.flatMap(URL.init(string:)),
			let token = metadata.token_endpoint.flatMap(URL.init(string:))
		else { throw ServerError.unreachable }
		guard
			let registration = metadata.registration_endpoint.flatMap(URL.init(string:)),
			metadata.scopes_supported?.contains("offline_access") == true
		else { throw ServerError.outdated }

		let revocation = metadata.revocation_endpoint.flatMap(URL.init(string:))
		let userinfo = metadata.userinfo_endpoint.flatMap(URL.init(string:))
		// Mix-up defence (RFC 9207 §1): the issuer and every endpoint must be on the chosen origin.
		let onOrigin = { (url: URL?) in url.map { ServerConfig.origin(from: $0.absoluteString) == origin } ?? true }
		guard
			let issuer = metadata.issuer, let issuerURL = URL(string: issuer), onOrigin(issuerURL),
			[authorization, token, registration, revocation, userinfo].allSatisfy(onOrigin)
		else { throw ServerError.mismatch }

		let discovery = Discovery(
			issuer: issuer,
			authorizationEndpoint: authorization,
			tokenEndpoint: token,
			registrationEndpoint: registration,
			revocationEndpoint: revocation,
			userinfoEndpoint: userinfo,
			issParameterSupported: metadata.authorization_response_iss_parameter_supported == true
		)
		discoveries[origin] = discovery
		return discovery
	}

	private struct Metadata: Decodable {
		var issuer: String?
		var authorization_endpoint: String?
		var token_endpoint: String?
		var registration_endpoint: String?
		var revocation_endpoint: String?
		var userinfo_endpoint: String?
		var scopes_supported: [String]?
		var authorization_response_iss_parameter_supported: Bool?
	}
}
