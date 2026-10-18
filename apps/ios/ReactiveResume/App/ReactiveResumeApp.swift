import ReactiveResumeKit
import SwiftUI

@main
struct ReactiveResumeApp: App {
	@State private var session = SessionModel()
	@State private var router = Router()

	var body: some Scene {
		WindowGroup {
			RootView()
				.environment(session)
				.environment(router)
				.tint(.accent)
				.task { SettingsAppearance.apply(await SettingsAppearance.load()) }
		}
		.commands { AppCommands(router: router, signedIn: session.state.isSignedIn) }
	}
}

/// Hardware keyboard shortcuts (iPad): tab switching, search and settings.
struct AppCommands: Commands {
	let router: Router
	let signedIn: Bool

	var body: some Commands {
		CommandGroup(replacing: .appSettings) {
			Button("Settings") { router.tab = .settings }
				.keyboardShortcut(",", modifiers: .command)
				.disabled(!signedIn)
		}
		CommandMenu("Go") {
			Group {
				Button("Documents") { router.tab = .documents }.keyboardShortcut("1")
				Button("Applications") { router.tab = .applications }.keyboardShortcut("2")
				Button("Career") { router.tab = .career }.keyboardShortcut("3")
				Button("Settings") { router.tab = .settings }.keyboardShortcut("4")
				Divider()
				Button("Search") { router.tab = .search }.keyboardShortcut("f")
			}
			.disabled(!signedIn)
		}
	}
}

struct RootView: View {
	@Environment(SessionModel.self) private var session
	@Environment(Router.self) private var router

	var body: some View {
		Group {
			switch session.state {
			case .loading:
				ProgressView()
			case .signedIn:
				MainTabView()
			case .signedOut, .expired:
				SignInView()
			}
		}
		.animation(.smooth, value: session.state.isSignedIn)
		.onOpenURL(perform: open)
		.onContinueUserActivity(NSUserActivityTypeBrowsingWeb) { activity in
			if let url = activity.webpageURL { open(url) }
		}
	}

	private func open(_ url: URL) {
		router.open(url, server: session.server, signedIn: session.state.isSignedIn)
	}
}

extension SessionState {
	var isSignedIn: Bool {
		if case .signedIn = self { true } else { false }
	}
}
