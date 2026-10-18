import ReactiveResumeKit
import SwiftUI

/// Where the resume and letter builders will open; the zoom transition already lands here.
struct BuilderPlaceholderView: View {
	let kind: DocumentSummary.Kind
	let id: String
	let name: String
	@Environment(SessionModel.self) private var session

	var body: some View {
		ContentUnavailableView {
			Label {
				Text(verbatim: name)
			} icon: {
				Image(systemName: kind == .resume ? "doc.richtext" : "envelope")
			}
		} description: {
			Text("The editor arrives in a coming update. Until then, edit this document on the web.")
		} actions: {
			if let url = URL(string: "\(session.server)/builder/\(kind == .letter ? "letter/" : "")\(id)") {
				Link("Open in Browser", destination: url).buttonStyle(.bordered)
			}
		}
		.navigationTitle(Text(verbatim: name))
		.navigationBarTitleDisplayMode(.inline)
	}
}
