import AuthenticationServices
import ReactiveResumeKit
import SwiftUI

struct SettingsView: View {
	@Environment(SessionModel.self) private var session
	@Environment(\.webAuthenticationSession) private var browser
	@State private var confirmSignOut = false
	@State private var unsentDrafts = 0
	@State private var context = SettingsContext()

	var body: some View {
		Form {
			Section {
				AccountHeader(user: displayedUser, server: session.server)
			}

			Section {
				NavigationLink { ProfileView(context: context) } label: { Label("Profile", systemImage: "person.text.rectangle") }
				NavigationLink { PreferencesView(context: context) } label: { Label("Preferences", systemImage: "slider.horizontal.3") }
			}

			Section("Your Data & Tools") {
				NavigationLink { AccountDataView(context: context) } label: { Label("Account Data", systemImage: "archivebox") }
				NavigationLink { AIProvidersView(context: context) } label: { Label("AI Providers", systemImage: "sparkles") }
				NavigationLink { APIKeysView(context: context) } label: { Label("API Keys", systemImage: "key.horizontal") }
				NavigationLink { WebAccessView(context: context) } label: { Label("Web Access", systemImage: "globe") }
				NavigationLink { DeveloperSettingsView() } label: { Label("Connected Apps & MCP", systemImage: "link") }
			}

			Section {
				ForEach(SecurityPage.allCases.filter { $0 != .apiKeys }) { page in
					WebRow(title: page.title, systemImage: page.systemImage, role: page.role) {
						await browser.browse(page.url(server: session.server))
					}
				}
			} header: {
				Text("Security & Sign-In")
			} footer: {
				Text("These open your account settings on \(ServerConfig.displayHost(session.server)) in a browser sheet. You may need to sign in there.")
			}

			Section("AI Safety") {
				NavigationLink("Safety & Blocked Authors") { SafetySettingsView() }
			}

			Section("About") {
				LabeledContent("Version", value: AppInfo.version)
				NavigationLink(value: Route.licences) { Text("Licences") }
			}

			Section {
				Button("Sign Out", role: .destructive) {
					Task {
						unsentDrafts = await session.drafts?.unsentCount() ?? 0
						confirmSignOut = true
					}
				}
					.frame(maxWidth: .infinity)
					.confirmationDialog("Sign out of Reactive Resume?", isPresented: $confirmSignOut, titleVisibility: .visible) {
						Button("Sign Out", role: .destructive) { Task { await session.signOut() } }
					} message: {
						if unsentDrafts > 0 {
							Text("^[\(unsentDrafts) document](inflect: true) has changes not yet saved to the server. Signing out deletes them from this device.")
						}
					}
			}
		}
		.navigationTitle("Settings")
		.environment(context)
	}

	private var displayedUser: UserInfo? {
		guard let profile = context.profile else { return session.user }
		return UserInfo(sub: profile.id, name: profile.name, email: profile.email, picture: profile.image.flatMap(URL.init(string:)))
	}
}

private struct AccountHeader: View {
	let user: UserInfo?
	let server: String
	@Environment(\.dynamicTypeSize) private var dynamicTypeSize

	var body: some View {
		let layout = dynamicTypeSize.isAccessibilitySize
			? AnyLayout(VStackLayout(alignment: .leading, spacing: 12))
			: AnyLayout(HStackLayout(spacing: 16))
		layout {
			Avatar(user: user)
			VStack(alignment: .leading, spacing: 4) {
				Text(user?.name ?? String(localized: "Your Account"))
					.font(.title3.weight(.semibold))
				if let email = user?.email {
					Text(email).foregroundStyle(.secondary)
				}
				Label(ServerConfig.displayHost(server), systemImage: "server.rack")
					.font(.footnote)
					.foregroundStyle(.secondary)
			}
		}
		.padding(.vertical, 4)
		.accessibilityElement(children: .combine)
		.redacted(reason: user == nil ? .placeholder : [])
	}
}

private struct Avatar: View {
	let user: UserInfo?
	@ScaledMetric(relativeTo: .title) private var size = 60

	var body: some View {
		AsyncImage(url: user?.picture) { image in
			image.resizable().scaledToFill()
		} placeholder: {
			Image(systemName: "person.crop.circle.fill")
				.resizable()
				.symbolRenderingMode(.hierarchical)
				.foregroundStyle(.tint)
		}
		.frame(width: size, height: size)
		.clipShape(.circle)
		.accessibilityHidden(true)
	}
}

/// A row that opens a server web page in the in-app browser.
private struct WebRow: View {
	let title: LocalizedStringKey
	let systemImage: String
	let role: ButtonRole?
	let open: () async -> Void

	var body: some View {
		Button(role: role) {
			Task { await open() }
		} label: {
			HStack {
				Label(title, systemImage: systemImage)
				Spacer()
				Image(systemName: "arrow.up.forward.square")
					.foregroundStyle(.tertiary)
					.accessibilityHidden(true)
			}
		}
		// Plain rows read like Settings rows; the destructive role keeps the system red.
		.tint(role == .destructive ? nil : Color.primary)
		.accessibilityHint("Opens in a browser sheet")
	}
}

/// Web settings pages for what the app does not do natively (owner decision: account security stays on the web).
enum SecurityPage: CaseIterable, Identifiable {
	case email, password, twoFactor, passkeys, linkedAccounts, apiKeys, deleteAccount

	var id: Self { self }

	var title: LocalizedStringKey {
		switch self {
		case .email: "Email"
		case .password: "Password"
		case .twoFactor: "Two-Step Verification"
		case .passkeys: "Passkeys"
		case .linkedAccounts: "Linked Accounts"
		case .apiKeys: "API Keys"
		case .deleteAccount: "Delete Account"
		}
	}

	var systemImage: String {
		switch self {
		case .email: "envelope"
		case .password: "key"
		case .twoFactor: "lock.shield"
		case .passkeys: "person.badge.key"
		case .linkedAccounts: "link"
		case .apiKeys: "chevron.left.forwardslash.chevron.right"
		case .deleteAccount: "trash"
		}
	}

	var role: ButtonRole? { self == .deleteAccount ? .destructive : nil }

	func url(server: String) -> URL {
		let path = switch self {
		case .apiKeys: "/dashboard/settings/api-keys"
		case .deleteAccount: "/dashboard/settings/account?deleteAccount=true"
		default: "/dashboard/settings/account"
		}
		return URL(string: server + path)!
	}
}

enum AppInfo {
	static var version: String {
		let info = Bundle.main.infoDictionary
		let version = info?["CFBundleShortVersionString"] as? String ?? "?"
		let build = info?["CFBundleVersion"] as? String ?? "?"
		return "\(version) (\(build))"
	}
}
