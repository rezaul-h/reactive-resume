import SwiftUI

struct ApplicationsView: View {
	var body: some View {
		ContentUnavailableView {
			Label("No Applications Yet", systemImage: "briefcase")
		} description: {
			Text("Track the jobs you apply for, from saved to offer.")
		}
		.navigationTitle("Applications")
	}
}
