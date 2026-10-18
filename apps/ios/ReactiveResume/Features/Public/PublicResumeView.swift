import ReactiveResumeKit
import SwiftUI

/// Placeholder for the public resume viewer, opened from `/{username}/{slug}` links.
struct PublicResumeView: View {
	let username: String
	let slug: String
	@Environment(SessionModel.self) private var session

	var body: some View {
		ContentUnavailableView {
			Label {
				Text(verbatim: "\(username)/\(slug)")
			} icon: {
				Image(systemName: "doc.richtext")
			}
		} description: {
			Text("Public resumes open here in a later update.")
		} actions: {
			if let url = URL(string: "\(session.server)/\(username)/\(slug)") {
				Link("Open in Browser", destination: url)
					.buttonStyle(.glassProminent)
			}
		}
		.navigationTitle("Public Resume")
		.navigationBarTitleDisplayMode(.inline)
	}
}
