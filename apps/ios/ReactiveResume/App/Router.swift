import Observation
import ReactiveResumeKit
import SwiftUI

enum AppTab: Hashable {
	case documents, applications, career, settings, search
}

/// Screens pushed onto a tab's `NavigationStack`.
enum Route: Hashable {
	case publicResume(origin: String, username: String, slug: String)
	case atsChecker, templates
	case application(id: String)
	case agentThread(id: String)
	case aiProviders, apiKeys, accountData, webAccess, connectedApps
	/// The builder for a resume or letter; `name` shows while it loads.
	case document(kind: DocumentSummary.Kind, id: String, name: String, panel: BuilderPanel = .write)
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
	var publicPresentation: PublicLink?
	var pendingPublicLink: PublicLink?
	var searchPresented = false

	struct PublicLink: Identifiable {
		let id = UUID()
		let origin: String
		let username: String
		let slug: String
	}

	func open(_ url: URL, server: String, signedIn: Bool) {
		guard let link = DeepLink.parse(url, currentServer: server) else { return }
		if case .publicResume(let username, let slug) = link {
			let origin =
				url.scheme == "https"
				? (ServerConfig.origin(from: url.absoluteString) ?? server) : server
			if signedIn {
				tab = .documents
				documents.append(.publicResume(origin: origin, username: username, slug: slug))
			} else {
				publicPresentation = PublicLink(origin: origin, username: username, slug: slug)
			}
			return
		}
	}

	/// Opens a document from `tab`'s stack (Documents, or Search).
	func open(_ document: DocumentSummary, from tab: AppTab = .documents) {
		let route = Route.document(kind: document.kind, id: document.documentID, name: document.name)
		if tab == .search { search.append(route) } else { documents.append(route) }
	}

	func openPending() {
		if let link = pendingPublicLink {
			pendingPublicLink = nil
			tab = .documents
			documents.append(.publicResume(origin: link.origin, username: link.username, slug: link.slug))
		}
	}
}
