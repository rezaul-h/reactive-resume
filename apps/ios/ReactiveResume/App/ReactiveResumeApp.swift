import ReactiveResumeKit
import SwiftUI

@main
struct ReactiveResumeApp: App {
	@State private var session = SessionModel()
	@State private var router = Router()
	@Environment(\.scenePhase) private var scenePhase

	init() {
		// Start the native core now, off the main actor, so the first preview doesn't wait for it.
		Task.detached(priority: .utility) { try? await NativeCoreEngine.shared.start() }
		#if DEBUG
			if ProcessInfo.processInfo.arguments.contains("-frame-monitor") { FrameMonitor.shared.start() }
		#endif
	}

	var body: some Scene {
		WindowGroup {
			CompatibilityRoot { RootView() }
				.environment(session)
				.environment(router)
				.tint(.accent)
				.task { SettingsAppearance.apply(await SettingsAppearance.load()) }
		}
		.commands { AppCommands(router: router, signedIn: session.state.isSignedIn) }
		.onChange(of: scenePhase) { _, phase in
			if phase == .active { Task { await session.drafts?.replay() } }
			if phase == .background, session.drafts?.pending.isEmpty == false { DraftReplay.schedule() }
		}
		// Edits made offline are sent when the system wakes the app, even if it isn't opened again.
		.backgroundTask(.appRefresh(DraftReplay.taskIdentifier)) {
			await session.drafts?.replay()
		}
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
				Button("Search") { router.tab = .search; router.searchPresented = true }.keyboardShortcut("f")
				Button("Command Palette") { router.tab = .search; router.searchPresented = true }.keyboardShortcut("k")
			}
			.disabled(!signedIn)
		}
	}
}

struct RootView: View {
	@Environment(\.accessibilityReduceMotion) private var reduceMotion
	@Environment(SessionModel.self) private var session
	@Environment(Router.self) private var router

	var body: some View {
		@Bindable var router = router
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
		.animation(reduceMotion ? nil : .smooth, value: session.state.isSignedIn)
		.sheet(item: $router.publicPresentation) { link in
			NavigationStack {
				PublicResumeView(username: link.username, slug: link.slug, origin: link.origin)
					.toolbar { ToolbarItem(placement: .cancellationAction) { Button("Done") { router.publicPresentation = nil } } }
			}
		}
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
