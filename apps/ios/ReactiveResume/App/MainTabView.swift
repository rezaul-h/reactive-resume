import SwiftUI

struct MainTabView: View {
	@Environment(Router.self) private var router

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
		.tabViewStyle(.sidebarAdaptable)
		.tabBarMinimizeBehavior(.onScrollDown)
		.onAppear { router.openPending() }
	}
}

/// A tab's `NavigationStack` with its typed path and every `Route` destination.
private struct TabStack<Root: View>: View {
	@Binding var path: [Route]
	@ViewBuilder var root: Root

	var body: some View {
		NavigationStack(path: $path) {
			root.navigationDestination(for: Route.self) { route in
				switch route {
				case let .publicResume(username, slug): PublicResumeView(username: username, slug: slug)
				case .profile: ProfileView()
				case .preferences: PreferencesView()
				case .licences: LicencesView()
				}
			}
		}
	}
}
