import AuthenticationServices
import ReactiveResumeKit
import SwiftUI

struct SignInView: View {
	@Environment(SessionModel.self) private var session
	@Environment(\.webAuthenticationSession) private var browser
	@State private var signingIn = false
	@State private var failure: String?
	@State private var flags: ServerFlags?
	@State private var pickingServer = false
	@Environment(\.dynamicTypeSize) private var dynamicTypeSize

	private var host: String { ServerConfig.displayHost(session.targetServer) }

	var body: some View {
		NavigationStack {
			ScrollView {
				VStack(spacing: 24) {
					Image("AppLogo")
						.resizable()
						.scaledToFit()
						.frame(width: 96, height: 96)
						.clipShape(.rect(cornerRadius: 22, style: .continuous))
						.accessibilityHidden(true)

					VStack(spacing: 8) {
						Text("Reactive Resume")
							.font(.largeTitle.bold())
						Text("Your resumes, letters and applications, on \(host).")
							.foregroundStyle(.secondary)
					}
					.multilineTextAlignment(.center)

					if case .expired = session.state {
						Notice(Text("Your session ended. Sign in again to continue."), systemImage: "clock.badge.exclamationmark")
					}
					if let failure {
						Notice(Text(verbatim: failure), systemImage: "exclamationmark.triangle.fill")
					}
					if flags?.disableSignups == true {
						Notice(Text("New sign-ups are turned off on this server. You can still sign in with an existing account."), systemImage: "info.circle.fill")
					}
				}
				.padding(.horizontal, 24)
				.padding(.vertical, 32)
				.frame(maxWidth: 520)
				.frame(maxWidth: .infinity)

				// Large text: actions scroll with the content instead of covering it.
				if dynamicTypeSize.isAccessibilitySize { actions }
			}
			.defaultScrollAnchor(dynamicTypeSize.isAccessibilitySize ? .top : .center)
			.scrollBounceBehavior(.basedOnSize)
			.safeAreaInset(edge: .bottom) {
				if !dynamicTypeSize.isAccessibilitySize { actions }
			}
			.sheet(isPresented: $pickingServer) {
				ServerPickerView()
					.presentationDetents([.medium, .large])
			}
			.task(id: session.targetServer) {
				flags = nil
				flags = try? await session.auth.flags(origin: session.targetServer)
			}
		}
	}

	private var actions: some View {
		VStack(spacing: 12) {
			Button(action: signIn) {
				Group {
					if signingIn { ProgressView() } else { Text("Continue in Browser") }
				}
				.frame(maxWidth: .infinity)
			}
			.buttonStyle(.glassProminent)
			.controlSize(.large)
			.disabled(signingIn)

			if flags?.allowGuestLogin == true {
				// The server's sign-in page creates the guest account; the app cannot create one itself.
				Button(action: signIn) {
					Text("Continue as Guest").frame(maxWidth: .infinity)
				}
				.buttonStyle(.glass)
				.controlSize(.large)
				.disabled(signingIn)
			}

			Text("Sign in or create an account in the browser. You come back here when you’re done.")
				.font(.footnote)
				.foregroundStyle(.secondary)
				.multilineTextAlignment(.center)

			Button { pickingServer = true } label: {
				Label {
					Text("Server: \(host)")
				} icon: {
					Image(systemName: "server.rack")
				}
				.font(.subheadline)
			}
			.buttonStyle(.borderless)
			.accessibilityHint("Choose another Reactive Resume server")
			.disabled(signingIn)
		}
		.padding(.horizontal, 24)
		.padding(.bottom, 8)
		.frame(maxWidth: 520)
	}

	private func signIn() {
		failure = nil
		signingIn = true
		Task {
			defer { signingIn = false }
			do throws(SignInError) {
				try await session.signIn(present: browser.presenter)
			} catch {
				failure = error.message
			}
		}
	}
}

/// An inline status line: symbol and text, no alert.
struct Notice: View {
	let text: Text
	let systemImage: String

	init(_ text: Text, systemImage: String) {
		self.text = text
		self.systemImage = systemImage
	}

	var body: some View {
		Label {
			text
		} icon: {
			Image(systemName: systemImage).symbolRenderingMode(.multicolor)
		}
		.font(.callout)
		.frame(maxWidth: .infinity, alignment: .leading)
		.padding()
		.background(.background.secondary, in: .rect(cornerRadius: 16, style: .continuous))
	}
}

extension SignInError {
	/// What to tell the person; nil when they cancelled.
	var message: String? {
		switch self {
		case .cancelled: nil
		case .serverNotAllowed: String(localized: "This server uses http. The app needs https.")
		case let .unavailable(reason): reason.message
		case .network: String(localized: "Couldn’t reach the server. Check your connection and try again.")
		case let .rejected(code, _) where code == "access_denied":
			String(localized: "Sign-in was declined in the browser.")
		case .rejected, .registrationFailed:
			String(localized: "The server didn’t accept the sign-in. Try again.")
		case .invalidResponse, .stateMismatch, .issuerMismatch:
			String(localized: "The sign-in response couldn’t be verified. Try again.")
		}
	}
}

extension ServerError {
	var message: String {
		switch self {
		case .unreachable: String(localized: "No Reactive Resume server answered at this address.")
		case .outdated: String(localized: "This server doesn’t support app sign-in yet. Ask its owner to update it.")
		case .mismatch: String(localized: "This server’s sign-in settings point to a different address.")
		}
	}
}
