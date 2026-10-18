import SwiftUI

struct CareerView: View {
	var body: some View {
		ContentUnavailableView {
			Label("Your Career Workspace", systemImage: "sparkles")
		} description: {
			Text("Your coach, knowledge and offers will appear here.")
		}
		.navigationTitle("Career")
	}
}
