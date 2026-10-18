import SwiftUI

// Native profile and preferences editors arrive with the API client (later task).

struct ProfileView: View {
	var body: some View {
		ContentUnavailableView {
			Label("Profile", systemImage: "person.text.rectangle")
		} description: {
			Text("Edit your name, username, picture and locale here in a later update.")
		}
		.navigationTitle("Profile")
		.navigationBarTitleDisplayMode(.inline)
	}
}

struct PreferencesView: View {
	var body: some View {
		ContentUnavailableView {
			Label("Preferences", systemImage: "slider.horizontal.3")
		} description: {
			Text("Choose your theme, language and defaults here in a later update.")
		}
		.navigationTitle("Preferences")
		.navigationBarTitleDisplayMode(.inline)
	}
}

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
