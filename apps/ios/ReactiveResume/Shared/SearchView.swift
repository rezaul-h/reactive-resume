import SwiftUI

struct SearchView: View {
	@State private var query = ""

	var body: some View {
		Group {
			if query.isEmpty {
				ContentUnavailableView {
					Label("Search", systemImage: "magnifyingglass")
				} description: {
					Text("Find documents, applications and conversations.")
				}
			} else {
				ContentUnavailableView.search(text: query)
			}
		}
		.navigationTitle("Search")
		.searchable(text: $query)
	}
}
