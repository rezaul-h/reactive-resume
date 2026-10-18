import Observation
import ReactiveResumeKit
import SwiftUI

/// The UI's view of `AuthSession`: state, the signed-in user's profile, their document library and the server chosen
/// for the next sign-in.
@MainActor @Observable
final class SessionModel {
	private(set) var state: SessionState = .loading
	private(set) var user: UserInfo?
	/// The signed-in account's documents; nil while signed out.
	private(set) var library: DocumentLibrary?
	private(set) var applications: ApplicationsStore?
	private(set) var careerCache: CareerCache?
	/// The signed-in account's drafts, on-device rendering and thumbnails; nil while signed out.
	private(set) var drafts: DraftStore?
	/// The server the sign-in screen targets. Becomes current only when a sign-in succeeds.
	var targetServer = ServerConfig.defaultOrigin

	@ObservationIgnored let auth: AuthSession
	@ObservationIgnored private var libraryScope: String?

	init(auth: AuthSession = AuthSession()) {
		self.auth = auth
		#if DEBUG
			if ProcessInfo.processInfo.arguments.contains("-demo-account") {
				state = .signedIn(Account(server: ServerConfig.defaultOrigin, userID: "demo"))
				user = UserInfo(
					sub: "demo", name: "Alex Morgan", email: "alex.morgan@example.com", picture: nil
				)
				return
			}
			// Local testing: a server URL and API key, because the OAuth callback cannot reach a local http server.
			let environment = ProcessInfo.processInfo.environment
			if let server = environment["RR_DEBUG_SERVER"].flatMap(ServerConfig.origin(from:)),
				let key = environment["RR_DEBUG_API_KEY"]
			{
				// Scoped by a key prefix, so two test keys never share a cache.
				let account = Account(server: server, userID: "api-key-\(key.prefix(8))")
				state = .signedIn(account)
				user = UserInfo(sub: "api-key", name: "API key", email: nil, picture: nil)
				openLibrary(account, credential: .apiKey(key))
				return
			}
		#endif
		Task { await start() }
	}

	private func start() async {
		await auth.restore()
		for await next in auth.states {
			state = next
			if let server = next.server { targetServer = server }
			if case .signedIn(let account) = next {
				openLibrary(account, credential: .session(auth))
				await loadUser()
			} else {
				await applications?.deactivate()
				try? await careerCache?.deactivate()
				careerCache = nil
				AIConsent.shared.connect(scope: nil)
				user = nil
				library = nil
				applications = nil
				drafts = nil
				libraryScope = nil
			}
		}
	}

	private func openLibrary(_ account: Account, credential: APICredential) {
		guard libraryScope != account.scope else { return }
		libraryScope = account.scope
		AIConsent.shared.connect(scope: account.scope)
		careerCache = CareerCache(scope: account.scope)
		library = try? DocumentLibrary(
			origin: account.server, scope: account.scope, credential: credential)
		applications = try? ApplicationsStore(
			origin: account.server, scope: account.scope, credential: credential)
		drafts = DraftStore(origin: account.server, scope: account.scope, credential: credential)
		Task { await library?.start() }
	}

	private func loadUser() async {
		user = try? await auth.userInfo()
	}

	/// Signed in: the account's server. Otherwise the server picked for the next sign-in, which also serves
	/// public links and the compatibility check.
	var server: String {
		if case .signedIn(let account) = state { return account.server }
		return targetServer
	}

	func signIn(present: @escaping BrowserPresenter) async throws(SignInError) {
		try await auth.signIn(origin: targetServer, present: present)
	}

	func cancelSignIn() async {
		await auth.cancelSignIn()
	}

	/// Signs out and deletes the account's cached documents.
	func signOut(keepDrafts: Bool = false) async {
		AIConsent.shared.connect(scope: nil)
		let scope = libraryScope
		try? await careerCache?.deactivate(remove: !keepDrafts)
		careerCache = nil
		await applications?.deactivate()
		#if DEBUG
			if case .signedIn(let account) = state, account.userID.hasPrefix("api-key-") {
				state = .signedOut(server: account.server)
				targetServer = account.server
				library = nil
				applications = nil
				drafts = nil
				libraryScope = nil
			}
		#endif
		await auth.signOut(localOnly: keepDrafts)
		if let scope {
			DocumentLibrary.removeCache(scope: scope)
			await SearchThreadIndex.shared.remove(scope: scope)
			if !keepDrafts { DraftStore.removeCache(scope: scope) }
			await ApplicationsStore.cancelReminders(scope: scope)
			// Holds application note drafts too, so the gate's keep-drafts sign-out leaves it.
			if !keepDrafts { await Task.detached { ApplicationsCache.remove(scope: scope) }.value }
		}
	}
}
