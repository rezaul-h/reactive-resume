import SwiftUI

struct DocumentsView: View {
	var body: some View {
		ContentUnavailableView {
			Label("No Documents Yet", systemImage: "doc.text")
		} description: {
			Text("Your resumes and cover letters will appear here.")
		}
		.navigationTitle("Documents")
	}
}
