import Foundation

public struct Tokens: Codable, Sendable, Equatable {
	public var accessToken: String
	public var refreshToken: String?
	public var expiresAt: Date?

	public init(accessToken: String, refreshToken: String?, expiresAt: Date?) {
		self.accessToken = accessToken
		self.refreshToken = refreshToken
		self.expiresAt = expiresAt
	}
}

/// One signed-in account: a server and a user id on it.
public struct Account: Codable, Sendable, Hashable {
	public let server: String
	public let userID: String

	public init(server: String, userID: String) {
		self.server = server
		self.userID = userID
	}

	/// Prefix for account-scoped local data (caches, drafts) added by later tasks.
	public var scope: String { "\(server)|\(userID)" }
}

public enum SessionState: Sendable, Equatable {
	case loading
	case signedOut(server: String)
	case signedIn(Account)
	/// The refresh token was rejected or possibly spent; sign in again. The server is kept.
	case expired(server: String)

	public var server: String? {
		switch self {
		case .loading: nil
		case let .signedOut(server), let .expired(server): server
		case let .signedIn(account): account.server
		}
	}
}

/// How the browser returns to the app: the https callback on the app's associated domain, or the DEBUG custom scheme.
public enum BrowserCallback: Sendable, Equatable {
	case https(host: String, path: String)
	case customScheme(String)
}

/// Opens `url` in the system browser and returns the callback URL. Throws `SignInError.cancelled` when the person closes it.
public typealias BrowserPresenter = @Sendable (_ url: URL, _ callback: BrowserCallback) async throws -> URL

public struct UserInfo: Decodable, Sendable, Equatable {
	public let sub: String
	public let name: String?
	public let email: String?
	public let picture: URL?

	public init(sub: String, name: String?, email: String?, picture: URL?) {
		self.sub = sub
		self.name = name
		self.email = email
		self.picture = picture
	}
}

public enum AuthError: Error, Equatable, Sendable {
	case signedOut
}

/// The session: current server, its OAuth tokens and every transition between them.
///
/// - Tokens live only in the Keychain (`SecureStore`), never logged.
/// - Sign-in: discovery, dynamic client registration cached per origin (forgotten on `invalid_client`), PKCE S256,
///   `resource=<origin>`, state and RFC 9207 `iss` checks.
/// - Refresh is single-flight. A refresh whose answer never arrived may have rotated the token on the server, so it is
///   never sent again: a Keychain marker turns a lost answer (or a killed process) into `expired`.
/// - `generation` changes whenever the account changes, so a slow request or refresh never applies to the next account.
public actor AuthSession {
	public static let defaultExpirySkew: TimeInterval = 60

	private let store: SecureStore
	private let transport: HTTPTransport
	private let directory: ServerDirectory
	private let now: @Sendable () -> Date

	public private(set) var state: SessionState = .loading
	private var tokens: Tokens?
	private var generation = 0
	private var attempt = 0
	private var refreshTask: Task<String?, Never>?
	private let continuation: AsyncStream<SessionState>.Continuation
	/// Every state change, newest first. One consumer: the app's session model.
	public nonisolated let states: AsyncStream<SessionState>

	public init(
		store: SecureStore = Keychain(),
		transport: @escaping HTTPTransport = HTTP.urlSession,
		now: @escaping @Sendable () -> Date = Date.init
	) {
		self.store = store
		self.transport = transport
		self.directory = ServerDirectory(transport: transport)
		self.now = now
		(states, continuation) = AsyncStream.makeStream(bufferingPolicy: .bufferingNewest(1))
	}

	// MARK: Storage keys (Keychain service `me.rxresu.auth`)

	static let serverKey = "server"
	static func clientKey(_ origin: String) -> String { "client.\(origin)" }
	static func accountKey(_ origin: String) -> String { "account.\(origin)" }
	static func refreshMarkerKey(_ origin: String) -> String { "refreshing.\(origin)" }

	private struct StoredAccount: Codable {
		var userID: String
		var tokens: Tokens
	}

	private func setState(_ next: SessionState) {
		state = next
		continuation.yield(next)
	}

	// MARK: Restore

	/// Reads the last server and its tokens. Call once at launch.
	public func restore() {
		guard state == .loading else { return }
		let fallback = ServerConfig.defaultOrigin
		do {
			let stored = try store.string(for: Self.serverKey)
			let server = stored.flatMap { ServerConfig.isAllowed($0) ? $0 : nil } ?? fallback
			if try store.data(for: Self.refreshMarkerKey(server)) != nil {
				retireTokens(server)
				setState(.expired(server: server))
				return
			}
			if let data = try store.data(for: Self.accountKey(server)),
			   let account = try? JSONDecoder().decode(StoredAccount.self, from: data)
			{
				tokens = account.tokens
				setState(.signedIn(Account(server: server, userID: account.userID)))
			} else {
				setState(.signedOut(server: server))
			}
		} catch {
			setState(.signedOut(server: fallback))
		}
	}

	// MARK: Sign-in

	/// Signs in to `origin` in the system browser, then makes it the current server. A cancelled or failed sign-in leaves
	/// the current session as it was.
	public func signIn(origin: String, present: BrowserPresenter) async throws(SignInError) {
		guard ServerConfig.isAllowed(origin) else { throw .serverNotAllowed }
		attempt += 1
		let mine = attempt

		let discovery: Discovery
		do {
			discovery = try await directory.discover(origin: origin)
		} catch let error as ServerError {
			throw .unavailable(error)
		} catch {
			throw .network
		}
		let clientID = try await registeredClient(origin: origin, discovery: discovery)
		let pkce = OAuth.PKCE.generate()
		let url = OAuth.authorizeURL(discovery: discovery, clientID: clientID, origin: origin, pkce: pkce)
		guard mine == attempt else { throw .cancelled }

		let callbackURL: URL
		do {
			callbackURL = try await present(url, Self.callback(for: origin))
		} catch let error as SignInError {
			throw error
		} catch {
			throw .cancelled
		}
		guard mine == attempt else { throw .cancelled }

		let code: String
		do {
			code = try OAuth.code(from: callbackURL, pkce: pkce, discovery: discovery)
		} catch {
			if case .rejected(code: "invalid_client", _) = error { forgetClient(origin) }
			throw error
		}

		let response = try await tokenRequest(origin: origin, discovery: discovery, fields: [
			("grant_type", "authorization_code"),
			("code", code),
			("redirect_uri", OAuth.redirectURI(for: origin)),
			("client_id", clientID),
			("code_verifier", pkce.verifier),
			("resource", origin),
		])
		let next = response.tokens(issuedAt: now())
		guard let userID = JWT.subject(response.id_token) ?? JWT.subject(response.access_token) else {
			throw .invalidResponse
		}
		// Sign-out (or a newer sign-in) started meanwhile: these tokens must not bring the session back.
		guard mine == attempt else {
			await revoke(origin: origin, refreshToken: next.refreshToken)
			throw .cancelled
		}

		do {
			try store.set(JSONEncoder().encode(StoredAccount(userID: userID, tokens: next)), for: Self.accountKey(origin))
			try store.set(origin, for: Self.serverKey)
			try store.remove(Self.refreshMarkerKey(origin))
		} catch {
			throw .invalidResponse
		}
		tokens = next
		generation += 1
		setState(.signedIn(Account(server: origin, userID: userID)))
	}

	/// Invalidates a sign-in still in the browser; its `signIn` then throws `.cancelled`.
	public func cancelSignIn() {
		attempt += 1
	}

	static func callback(for origin: String) -> BrowserCallback {
		origin.hasPrefix("http://") ? .customScheme(OAuth.customScheme) : .https(host: ServerConfig.appHost, path: OAuth.callbackPath)
	}

	/// The cached `client_id` for `origin`, or a new one from dynamic client registration.
	private func registeredClient(origin: String, discovery: Discovery) async throws(SignInError) -> String {
		if let cached = try? store.string(for: Self.clientKey(origin)) { return cached }
		struct Registration: Encodable {
			let client_name = "Reactive Resume for iOS"
			let redirect_uris: [String]
			let token_endpoint_auth_method = "none"
			let grant_types = ["authorization_code", "refresh_token"]
			let response_types = ["code"]
			let application_type = "native"
			let scope = OAuth.scopes.joined(separator: " ")
		}
		struct Registered: Decodable { let client_id: String }

		let response: HTTPResponse
		do {
			let body = Registration(redirect_uris: [OAuth.redirectURI(for: origin)])
			response = try await transport(HTTP.postJSON(discovery.registrationEndpoint, body: body))
		} catch {
			throw .network
		}
		guard response.isSuccess, let registered = try? response.decode(Registered.self) else {
			throw .registrationFailed(status: response.status)
		}
		try? store.set(registered.client_id, for: Self.clientKey(origin))
		return registered.client_id
	}

	/// Forgets the client after `invalid_client`, so the next sign-in registers again.
	private func forgetClient(_ origin: String) {
		try? store.remove(Self.clientKey(origin))
	}

	private struct TokenResponse: Decodable {
		let access_token: String
		let refresh_token: String?
		let expires_in: Double?
		let id_token: String?

		func tokens(issuedAt: Date) -> Tokens {
			Tokens(
				accessToken: access_token,
				refreshToken: refresh_token,
				expiresAt: expires_in.map { issuedAt.addingTimeInterval($0) }
			)
		}
	}

	private struct OAuthErrorBody: Decodable {
		let error: String
		let error_description: String?
	}

	/// POSTs to the token endpoint. `invalid_client` forgets the cached client.
	private func tokenRequest(
		origin: String,
		discovery: Discovery,
		fields: [(String, String)]
	) async throws(SignInError) -> TokenResponse {
		let response: HTTPResponse
		do {
			response = try await transport(HTTP.postForm(discovery.tokenEndpoint, fields: fields))
		} catch {
			throw .network
		}
		if response.isSuccess, let body = try? response.decode(TokenResponse.self) { return body }
		let error = try? response.decode(OAuthErrorBody.self)
		if error?.error == "invalid_client" { forgetClient(origin) }
		throw .rejected(code: error?.error ?? "http_\(response.status)", description: error?.error_description)
	}

	// MARK: Tokens and requests

	/// A valid access token, refreshed first when it is about to expire. Concurrent callers share one refresh.
	public func accessToken() async -> String? {
		guard case .signedIn = state, let tokens else { return nil }
		if let refreshTask { return await refreshTask.value }
		if let expiresAt = tokens.expiresAt, expiresAt.addingTimeInterval(-Self.defaultExpirySkew) <= now() {
			return await refresh()
		}
		return tokens.accessToken
	}

	/// Sends `request` with the bearer token. A 401 refreshes once and retries; a second 401 ends the session.
	public func send(_ request: URLRequest) async throws -> HTTPResponse {
		try await authorized(origin: request.url?.absoluteString ?? "") { token in
			let response = try await self.transport(Self.authorized(request, token))
			return (response, Self.rejectsToken(status: response.status, body: response.data))
		}
	}

	/// Runs `perform` with a bearer token. When it reports the token rejected, refreshes once (shared with other
	/// callers) and runs it again; a second rejection ends the session. Returns the last result either way.
	///
	/// `origin` is where the request goes and `scope` the account its caller belongs to: a client left over from an
	/// earlier account must never send the current account's token, least of all to another server.
	public func authorized<Result: Sendable>(
		origin: String,
		scope: String? = nil,
		_ perform: @Sendable (_ token: String) async throws -> (Result, rejected: Bool)
	) async throws -> Result {
		guard let token = await accessToken(), case let .signedIn(current) = state,
			ServerConfig.origin(from: origin) == current.server, scope == nil || scope == current.scope
		else { throw AuthError.signedOut }
		let account = generation
		let first = try await perform(token)
		guard first.rejected, account == generation else { return first.0 }

		let retryToken: String?
		if let current = tokens?.accessToken, current != token {
			retryToken = current
		} else {
			retryToken = await refresh()
		}
		guard account == generation, let retryToken, retryToken != token else {
			if account == generation { expire() }
			return first.0
		}
		let second = try await perform(retryToken)
		if second.rejected, account == generation { expire() }
		return second.0
	}

	/// Any 401 is a rejected token except document-password errors (`NEED_PASSWORD` and the like), which are about the
	/// resource and need input from the person instead.
	public static func rejectsToken(status: Int, body: Data) -> Bool {
		status == 401 && !String(decoding: body, as: UTF8.self).contains("NEED_PASSWORD")
	}

	static func authorized(_ request: URLRequest, _ token: String) -> URLRequest {
		var request = request
		request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
		return request
	}

	/// The OIDC userinfo for the signed-in account.
	public func userInfo() async throws -> UserInfo {
		guard let server = state.server, case .signedIn = state else { throw AuthError.signedOut }
		let discovery = try await directory.discover(origin: server)
		guard let endpoint = discovery.userinfoEndpoint else { throw ServerError.outdated }
		let response = try await send(HTTP.get(endpoint))
		guard response.isSuccess else { throw AuthError.signedOut }
		return try response.decode(UserInfo.self)
	}

	public func flags(origin: String) async throws -> ServerFlags {
		try await directory.flags(origin: origin)
	}

	public func discover(origin: String) async throws -> Discovery {
		try await directory.discover(origin: origin)
	}

	/// Single flight: every caller shares the refresh in progress.
	private func refresh() async -> String? {
		if let refreshTask { return await refreshTask.value }
		let task = Task { await self.performRefresh() }
		refreshTask = task
		let result = await task.value
		refreshTask = nil
		return result
	}

	private func performRefresh() async -> String? {
		guard case let .signedIn(account) = state, let stale = tokens else { return nil }
		guard let refreshToken = stale.refreshToken else {
			expire()
			return nil
		}
		let server = account.server
		let current = generation

		// Offline or the server is down: nothing was sent, so keep the old token and let the request fail on its own.
		guard let discovery = try? await directory.discover(origin: server) else { return stale.accessToken }
		guard current == generation else { return nil }
		guard let clientID = try? store.string(for: Self.clientKey(server)) else {
			expire()
			return nil
		}

		do {
			try store.set("1", for: Self.refreshMarkerKey(server))
		} catch {
			return stale.accessToken
		}
		// From here the refresh token counts as spent: whatever happens, it is never sent again.
		tokens?.refreshToken = nil

		let fields = [
			("grant_type", "refresh_token"),
			("refresh_token", refreshToken),
			("client_id", clientID),
			("resource", server),
		]
		let response: HTTPResponse
		do {
			response = try await transport(HTTP.postForm(discovery.tokenEndpoint, fields: fields))
		} catch let error as URLError where Self.neverSent.contains(error.code) {
			// The request never left the device: the token is still good.
			try? store.remove(Self.refreshMarkerKey(server))
			if current == generation { tokens?.refreshToken = refreshToken }
			return stale.accessToken
		} catch {
			if current == generation { expire() }
			return nil
		}

		guard current == generation else { return nil }
		guard response.isSuccess, let body = try? response.decode(TokenResponse.self) else {
			if (try? response.decode(OAuthErrorBody.self))?.error == "invalid_client" { forgetClient(server) }
			expire()
			return nil
		}
		let next = body.tokens(issuedAt: now())
		do {
			// The marker goes only once the new tokens are durably stored.
			try store.set(JSONEncoder().encode(StoredAccount(userID: account.userID, tokens: next)), for: Self.accountKey(server))
			try store.remove(Self.refreshMarkerKey(server))
		} catch {
			expire()
			return nil
		}
		tokens = next
		return next.accessToken
	}

	private static let neverSent: Set<URLError.Code> = [.notConnectedToInternet, .cannotFindHost, .cannotConnectToHost, .dnsLookupFailed]

	/// The tokens are gone, rejected or possibly spent: drop them and ask for a new sign-in.
	private func expire() {
		guard let server = state.server, case .signedIn = state else { return }
		tokens = nil
		generation += 1
		retireTokens(server)
		setState(.expired(server: server))
	}

	/// Deletes the tokens, then the marker. The marker stays if the tokens could not be deleted, so the next launch
	/// expires the session instead of sending a possibly spent token.
	private func retireTokens(_ server: String) {
		do {
			try store.remove(Self.accountKey(server))
			try store.remove(Self.refreshMarkerKey(server))
		} catch {
			try? store.set("signed-out", for: Self.refreshMarkerKey(server))
		}
	}

	// MARK: Sign-out

	/// Forgets the account's tokens, then revokes its refresh token (best effort). The server and its client are kept.
	public func signOut(localOnly: Bool = false) async {
		attempt += 1
		guard let server = state.server else { return }
		let refreshToken = tokens?.refreshToken
		tokens = nil
		generation += 1
		retireTokens(server)
		setState(.signedOut(server: server))
		if !localOnly { await revoke(origin: server, refreshToken: refreshToken) }
	}

	private func revoke(origin: String, refreshToken: String?) async {
		guard
			let refreshToken,
			let clientID = try? store.string(for: Self.clientKey(origin)),
			let endpoint = try? await directory.discover(origin: origin).revocationEndpoint
		else { return }
		var request = HTTP.postForm(endpoint, fields: [
			("token", refreshToken),
			("token_type_hint", "refresh_token"),
			("client_id", clientID),
		])
		request.timeoutInterval = 5
		_ = try? await transport(request)
	}
}

enum JWT {
	/// The `sub` claim of a JWT, read without verifying it (the server verifies).
	static func subject(_ token: String?) -> String? {
		guard let token else { return nil }
		let parts = token.split(separator: ".")
		guard parts.count == 3 else { return nil }
		var base64 = parts[1].replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
		base64 += String(repeating: "=", count: (4 - base64.count % 4) % 4)
		guard
			let data = Data(base64Encoded: base64),
			let payload = try? JSONSerialization.jsonObject(with: data) as? [String: Any]
		else { return nil }
		return payload["sub"] as? String
	}
}
