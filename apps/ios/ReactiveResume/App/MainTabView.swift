import SwiftUI

struct MainTabView: View {
	@Environment(Router.self) private var router
	@Environment(SessionModel.self) private var session
	/// Shared by document cards (zoom sources) and the builder destination in every tab's stack.
	@Namespace private var zoom

	var body: some View {
		@Bindable var router = router
		TabView(selection: $router.tab) {
			Tab("Documents", systemImage: "doc.text", value: AppTab.documents) {
				TabStack(path: $router.documents) { DocumentsView() }
			}
			Tab("Applications", systemImage: "briefcase", value: AppTab.applications) {
				TabStack(path: $router.applications) { ApplicationsView() }
			}
			Tab("Career", systemImage: "sparkles", value: AppTab.career) {
				TabStack(path: $router.career) { CareerView() }
			}
			Tab("Settings", systemImage: "gear", value: AppTab.settings) {
				TabStack(path: $router.settings) { SettingsView() }
			}
			Tab(value: AppTab.search, role: .search) {
				TabStack(path: $router.search) { SearchView() }
			}
		}
		.id(session.accountScope)
		.environment(\.zoomNamespace, zoom)
		.tabViewStyle(.sidebarAdaptable)
		// iPad: start in the sidebar, which lists every tab; the top tab bar has room for only two or three of them.
		.defaultAdaptableTabBarPlacement(.sidebar)
		.tabBarMinimizeBehavior(.onScrollDown)
		.onAppear { router.openPending() }
		.modifier(AIConsentPresenter())
	}
}

extension EnvironmentValues {
	@Entry var zoomNamespace: Namespace.ID?
}

/// A tab's `NavigationStack` with its typed path and every `Route` destination.
private struct TabStack<Root: View>: View {
	@Environment(\.zoomNamespace) private var zoom
	@Environment(SessionModel.self) private var session
	@Namespace private var fallbackZoom
	@Binding var path: [Route]
	@ViewBuilder var root: Root

	var body: some View {
		NavigationStack(path: $path) {
			root.navigationDestination(for: Route.self) { route in
				switch route {
				case .publicResume(let origin, let username, let slug):
					PublicResumeView(username: username, slug: slug, origin: origin)
				case .atsChecker: ATSCheckerView()
				case .templates: StandaloneTemplateGallery()
				case .application(let id):
					if let store = session.applications {
						ApplicationDetailView(store: store, id: id)
					}
				case .aiProviders: AIProvidersView(context: SettingsContext())
				case .apiKeys: APIKeysView(context: SettingsContext())
				case .accountData: AccountDataView(context: SettingsContext())
				case .webAccess: WebAccessView(context: SettingsContext())
				case .connectedApps: DeveloperSettingsView()
				case .document(let kind, let id, let name, let panel):
					BuilderView(kind: kind, id: id, name: name, initialPanel: panel)
						.onAppear { session.library?.markOpened(kind: kind, id: id) }
						.navigationTransition(
							.zoom(
								sourceID: "\(kind.rawValue):\(id)",
								in: zoom ?? fallbackZoom))
				case .trash: TrashView()
				case .agentThread(let id): AgentThreadDestination(id: id)
				case .profile: ProfileView()
				case .preferences: PreferencesView()
				case .licences: LicencesView()
				}
			}
		}
	}
}
