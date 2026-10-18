import Observation
import ReactiveResumeKit
import SwiftUI

enum AppTab: Hashable {
	case documents, applications, career, settings, search
}

/// Screens pushed onto a tab's `NavigationStack`.
enum Route: Hashable {
	case publicResume(username: String, slug: String)
	/// The builder for a resume or letter; `name` shows while it loads.
	case document(kind: DocumentSummary.Kind, id: String, name: String)
	case trash
	case profile
	case preferences
	case licences
}

/// The selected tab and each tab's typed navigation path. Deep links push onto the right stack.
@MainActor @Observable
final class Router {
	var tab: AppTab = .documents
	var documents: [Route] = []
	var applications: [Route] = []
	var career: [Route] = []
	var settings: [Route] = []
	var search: [Route] = []
	/// A link that arrived while signed out; opened once the shell appears.
	var pending: DeepLink?

	func open(_ url: URL, server: String, signedIn: Bool) {
		guard let link = DeepLink.parse(url, currentServer: server) else { return }
		guard signedIn else {
			if link != .authCallback { pending = link }
			return
		}
		route(link)
	}

	/// Opens a document from `tab`'s stack (Documents, or Search).
	func open(_ document: DocumentSummary, from tab: AppTab = .documents) {
		let route = Route.document(kind: document.kind, id: document.documentID, name: document.name)
		if tab == .search { search.append(route) } else { documents.append(route) }
	}

	func openPending() {
		guard let link = pending else { return }
		pending = nil
		route(link)
	}

	private func route(_ link: DeepLink) {
		switch link {
		case .authCallback:
			// `ASWebAuthenticationSession` already consumed it.
			break
		case let .publicResume(username, slug):
			tab = .documents
			documents.append(.publicResume(username: username, slug: slug))
		}
	}
}
