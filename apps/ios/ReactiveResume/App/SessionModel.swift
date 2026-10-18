import Observation
import ReactiveResumeKit
import SwiftUI

/// The UI's view of `AuthSession`: state, the signed-in user's profile and the server chosen for the next sign-in.
@MainActor @Observable
final class SessionModel {
	private(set) var state: SessionState = .loading
	private(set) var user: UserInfo?
	/// The server the sign-in screen targets. Becomes current only when a sign-in succeeds.
	var targetServer = ServerConfig.defaultOrigin

	@ObservationIgnored let auth: AuthSession

	init(auth: AuthSession = AuthSession()) {
		self.auth = auth
		#if DEBUG
			if ProcessInfo.processInfo.arguments.contains("-demo-account") {
				state = .signedIn(Account(server: ServerConfig.defaultOrigin, userID: "demo"))
				user = UserInfo(sub: "demo", name: "Alex Morgan", email: "alex.morgan@example.com", picture: nil)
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
			if case .signedIn = next { await loadUser() } else { user = nil }
		}
	}

	private func loadUser() async {
		user = try? await auth.userInfo()
	}

	var server: String { state.server ?? targetServer }

	func signIn(present: @escaping BrowserPresenter) async throws(SignInError) {
		try await auth.signIn(origin: targetServer, present: present)
	}

	func cancelSignIn() async {
		await auth.cancelSignIn()
	}

	func signOut() async {
		await auth.signOut()
	}
}
