import AuthenticationServices
import ReactiveResumeKit
import SwiftUI

extension WebAuthenticationSession {
	/// Adapts the SwiftUI browser session to the Kit's sign-in presenter.
	var presenter: BrowserPresenter {
		{ @MainActor url, callback in
			let system: ASWebAuthenticationSession.Callback = switch callback {
			case let .https(host, path): .https(host: host, path: path)
			case let .customScheme(scheme): .customScheme(scheme)
			}
			return try await authenticate(using: url, callback: system, preferredBrowserSession: .shared, additionalHeaderFields: [:])
		}
	}

	/// Opens a web page of the server (account security, API keys) in the in-app browser. Returns when the person
	/// closes it. Shares cookies with Safari, so a browser sign-in carries over.
	func browse(_ url: URL) async {
		// The callback never fires; closing the sheet ends the session.
		_ = try? await authenticate(
			using: url,
			callback: .customScheme(OAuth.customScheme),
			preferredBrowserSession: .shared,
			additionalHeaderFields: [:]
		)
	}
}
