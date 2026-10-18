import Foundation
import Synchronization
import Testing
@testable import ReactiveResumeKit

let origin = "https://resume.example.org"

private let discovery = Discovery(
	issuer: "\(origin)/api/auth",
	authorizationEndpoint: URL(string: "\(origin)/api/auth/oauth2/authorize")!,
	tokenEndpoint: URL(string: "\(origin)/api/auth/oauth2/token")!,
	registrationEndpoint: URL(string: "\(origin)/api/auth/oauth2/register")!,
	revocationEndpoint: nil,
	userinfoEndpoint: nil,
	issParameterSupported: true
)

@Suite struct PKCETests {
	@Test func challengeMatchesRFC7636Vector() {
		#expect(OAuth.PKCE.challenge(for: "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk") == "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM")
	}

	@Test func generatesFreshURLSafeSecrets() {
		let a = OAuth.PKCE.generate(), b = OAuth.PKCE.generate()
		#expect(a.verifier.count == 43)
		#expect(a.verifier != b.verifier && a.state != b.state)
		let allowed = CharacterSet(charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_")
		#expect((a.verifier + a.state).unicodeScalars.allSatisfy(allowed.contains))
	}
}

@Suite struct CallbackTests {
	let pkce = OAuth.PKCE(verifier: "verifier", state: "abc")
	let iss = "https%3A%2F%2Fresume.example.org%2Fapi%2Fauth"

	func code(_ query: String, discovery: Discovery = discovery) throws(SignInError) -> String {
		try OAuth.code(from: URL(string: "https://rxresu.me/auth/native-callback\(query)")!, pkce: pkce, discovery: discovery)
	}

	@Test func acceptsMatchingStateAndIssuer() throws {
		#expect(try code("?code=xyz&state=abc&iss=\(iss)") == "xyz")
	}

	@Test func rejectsWrongStateOrIssuer() {
		#expect(throws: SignInError.stateMismatch) { try code("?code=xyz&state=other&iss=\(iss)") }
		#expect(throws: SignInError.issuerMismatch) { try code("?code=xyz&state=abc&iss=https%3A%2F%2Fevil.example") }
		// Advertised RFC 9207 support makes `iss` mandatory.
		#expect(throws: SignInError.issuerMismatch) { try code("?code=xyz&state=abc") }
	}

	@Test func surfacesServerErrorsAfterChecks() {
		#expect(throws: SignInError.rejected(code: "access_denied", description: "No thanks")) {
			try code("?error=access_denied&error_description=No+thanks&state=abc&iss=\(iss)")
		}
	}

	@Test func rejectsRepeatedOrFragmentParameters() {
		#expect(throws: SignInError.invalidResponse) { try code("?code=a&code=b&state=abc&iss=\(iss)") }
		#expect(throws: SignInError.invalidResponse) { try code("?code=a&state=abc#iss=\(iss)") }
	}
}

/// A fake authorization server. Counts registrations and refreshes; the token endpoint answers what `tokenReply` says.
final class FakeServer: Sendable {
	struct Counts { var registrations = 0, refreshes = 0, codeExchanges = 0 }
	let counts = Mutex(Counts())
	let rejectNextExchange = Mutex(false)
	let expiresIn: Double

	init(expiresIn: Double) { self.expiresIn = expiresIn }

	static func jwt(sub: String) -> String {
		let payload = Data(#"{"sub":"\#(sub)"}"#.utf8).base64EncodedString().replacingOccurrences(of: "=", with: "")
		return "e30.\(payload).sig"
	}

	var transport: HTTPTransport {
		{ [self] request in
			let url = request.url!.absoluteString
			let body = request.httpBody.map { String(decoding: $0, as: UTF8.self) } ?? ""
			if url.hasSuffix("/.well-known/oauth-authorization-server") {
				return HTTPResponse(status: 200, data: Data("""
				{"issuer":"\(origin)/api/auth","authorization_endpoint":"\(origin)/api/auth/oauth2/authorize",
				"token_endpoint":"\(origin)/api/auth/oauth2/token","registration_endpoint":"\(origin)/api/auth/oauth2/register",
				"scopes_supported":["openid","offline_access"],"authorization_response_iss_parameter_supported":true}
				""".utf8))
			}
			if url.hasSuffix("/register") {
				let n = counts.withLock { $0.registrations += 1; return $0.registrations }
				return HTTPResponse(status: 201, data: Data(#"{"client_id":"client-\#(n)"}"#.utf8))
			}
			if body.contains("grant_type=refresh_token") {
				counts.withLock { $0.refreshes += 1 }
				try await Task.sleep(for: .milliseconds(50))
				return Self.tokens(access: "refreshed", expiresIn: 3600)
			}
			if body.contains("grant_type=authorization_code") {
				counts.withLock { $0.codeExchanges += 1 }
				if rejectNextExchange.withLock({ let v = $0; $0 = false; return v }) {
					return HTTPResponse(status: 401, data: Data(#"{"error":"invalid_client"}"#.utf8))
				}
				return Self.tokens(access: Self.jwt(sub: "user-1"), expiresIn: expiresIn)
			}
			// Any API call: 401 for the stale token.
			let auth = request.value(forHTTPHeaderField: "Authorization") ?? ""
			return HTTPResponse(status: auth.contains("refreshed") ? 200 : 401, data: Data("{}".utf8))
		}
	}

	static func tokens(access: String, expiresIn: Double) -> HTTPResponse {
		HTTPResponse(status: 200, data: Data(#"{"access_token":"\#(access)","refresh_token":"r-\#(UUID())","expires_in":\#(expiresIn)}"#.utf8))
	}

	/// Plays the browser: answers the authorize URL with a code for its state.
	let browser: BrowserPresenter = { url, _ in
		let state = URLComponents(url: url, resolvingAgainstBaseURL: false)!.queryItems!.first { $0.name == "state" }!.value!
		return URL(string: "https://rxresu.me/auth/native-callback?code=c&state=\(state)&iss=\(origin)/api/auth")!
	}
}

@Suite struct SessionTests {
	@Test func invalidClientForgetsRegistration() async throws {
		let server = FakeServer(expiresIn: 3600)
		let store = MemoryStore()
		let session = AuthSession(store: store, transport: server.transport)
		await session.restore()

		server.rejectNextExchange.withLock { $0 = true }
		await #expect(throws: SignInError.rejected(code: "invalid_client", description: nil)) {
			try await session.signIn(origin: origin, present: server.browser)
		}
		#expect(try store.data(for: AuthSession.clientKey(origin)) == nil)

		try await session.signIn(origin: origin, present: server.browser)
		#expect(server.counts.withLock { $0.registrations } == 2)
		#expect(try store.string(for: AuthSession.clientKey(origin)) == "client-2")
		#expect(await session.state == .signedIn(Account(server: origin, userID: "user-1")))
	}

	@Test func concurrentCallersShareOneRefresh() async throws {
		let server = FakeServer(expiresIn: 0)
		let session = AuthSession(store: MemoryStore(), transport: server.transport)
		await session.restore()
		try await session.signIn(origin: origin, present: server.browser)

		let tokens = await withTaskGroup(of: String?.self) { group in
			for _ in 0..<8 { group.addTask { await session.accessToken() } }
			return await group.reduce(into: []) { $0.append($1) }
		}
		#expect(tokens == Array(repeating: "refreshed", count: 8))
		#expect(server.counts.withLock { $0.refreshes } == 1)
	}

	@Test func unauthorizedRefreshesOnceThenRetries() async throws {
		let server = FakeServer(expiresIn: 3600)
		let session = AuthSession(store: MemoryStore(), transport: server.transport)
		await session.restore()
		try await session.signIn(origin: origin, present: server.browser)

		let response = try await session.send(URLRequest(url: URL(string: "\(origin)/api/openapi/anything")!))
		#expect(response.status == 200)
		#expect(server.counts.withLock { $0.refreshes } == 1)
	}
}

@Suite struct TokenScopeTests {
	@Test func neverSendsTheTokenToAnotherServerOrAccount() async throws {
		let server = FakeServer(expiresIn: 3600)
		let session = AuthSession(store: MemoryStore(), transport: server.transport)
		await session.restore()
		try await session.signIn(origin: origin, present: server.browser)
		guard case let .signedIn(account) = await session.state else { Issue.record("not signed in"); return }

		let sent = Mutex(0)
		let perform: @Sendable (String) async throws -> (Void, rejected: Bool) = { _ in
			sent.withLock { $0 += 1 }
			return ((), false)
		}
		// A client still holding the previous server or account.
		await #expect(throws: AuthError.signedOut) { try await session.authorized(origin: "https://old.example", perform) }
		await #expect(throws: AuthError.signedOut) {
			try await session.authorized(origin: origin, scope: "\(origin)|someone-else", perform)
		}
		#expect(sent.withLock { $0 } == 0)
		try await session.authorized(origin: origin + "/api/openapi", scope: account.scope, perform)
		#expect(sent.withLock { $0 } == 1)
	}
}

@Suite struct LinkTests {
	@Test func parsesPublicResumesAndCallback() {
		let parse = { DeepLink.parse(URL(string: $0)!, currentServer: ServerConfig.defaultOrigin) }
		#expect(parse("https://rxresu.me/someuser/someslug") == .publicResume(username: "someuser", slug: "someslug"))
		#expect(parse("me.rxresu://someuser/someslug") == .publicResume(username: "someuser", slug: "someslug"))
		#expect(parse("https://rxresu.me/auth/native-callback?code=x") == .authCallback)
		#expect(parse("https://rxresu.me/dashboard/settings") == nil)
		#expect(parse("https://evil.example/someuser/someslug") == nil)
		#expect(parse("https://rxresu.me/a/%2E%2E") == nil)
	}

	@Test func normalizesServerOrigins() {
		#expect(ServerConfig.origin(from: " Resume.Example.org/dashboard ") == "https://resume.example.org")
		#expect(ServerConfig.origin(from: "https://resume.example.org:443") == "https://resume.example.org")
		#expect(ServerConfig.origin(from: "not a url") == nil)
	}
}
