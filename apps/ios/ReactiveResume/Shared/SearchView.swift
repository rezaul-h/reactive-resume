import ReactiveResumeKit
import SwiftUI

/// Global search over the cached documents (titles, tags, linked applications). Threads and actions come later.
struct SearchView: View {
	@Environment(SessionModel.self) private var session
	@Environment(Router.self) private var router
	@Environment(\.zoomNamespace) private var zoom
	@Namespace private var fallbackZoom
	@State private var query = ""

	private var results: [DocumentSummary] {
		let query = query.trimmingCharacters(in: .whitespaces)
		guard !query.isEmpty, let library = session.library else { return [] }
		return library.documents.filter { DocumentFilter.matches($0, query) }.sorted { $0.updatedAt > $1.updatedAt }
	}

	var body: some View {
		Group {
			if query.trimmingCharacters(in: .whitespaces).isEmpty {
				ContentUnavailableView {
					Label("Search", systemImage: "magnifyingglass")
				} description: {
					Text("Find resumes and cover letters by title, tag or application.")
				}
			} else if results.isEmpty {
				ContentUnavailableView.search(text: query)
			} else if let library = session.library {
				List(results) { document in
					Button { router.open(document, from: .search) } label: {
						HStack(spacing: 12) {
							PaperThumbnail(document: document, origin: library.origin)
								.frame(width: 44)
								.matchedTransitionSource(id: document.id, in: zoom ?? fallbackZoom)
							VStack(alignment: .leading, spacing: 2) {
								Text(verbatim: document.name).foregroundStyle(Color.primary)
								Text(document.meta).font(.caption).foregroundStyle(Color.secondary)
								if !document.tags.isEmpty {
									Text(verbatim: document.tags.map { "#\($0)" }.joined(separator: " ")).font(.caption).foregroundStyle(.tint)
								}
							}
						}
					}
					.accessibilityElement(children: .ignore)
					.accessibilityLabel(Text(verbatim: document.accessibilitySummary))
					.accessibilityAddTraits(.isButton)
				}
			}
		}
		.navigationTitle("Search")
		.searchable(text: $query, prompt: Text("Documents"))
	}
}
