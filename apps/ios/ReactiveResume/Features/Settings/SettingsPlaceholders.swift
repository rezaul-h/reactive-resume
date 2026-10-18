import SwiftUI

struct LicencesView: View {
	var body: some View {
		ContentUnavailableView {
			Label("Licences", systemImage: "doc.plaintext")
		} description: {
			Text("Open-source licences for the components in this app will be listed here.")
		}
		.navigationTitle("Licences")
		.navigationBarTitleDisplayMode(.inline)
	}
}
