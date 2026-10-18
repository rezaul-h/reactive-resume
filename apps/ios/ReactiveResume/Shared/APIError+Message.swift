import ReactiveResumeKit
import SwiftUI

extension APIError {
	/// A sentence for the person: the server's own (localised) message when it sent one.
	var message: String {
		switch self {
		case let .server(failure) where !failure.message.isEmpty: failure.message
		case .server: String(localized: "The server couldn’t complete the request. Try again.")
		case .offline: String(localized: "You’re offline. Check your connection and try again.")
		case .network: String(localized: "The connection was interrupted. Try again.")
		case .sessionExpired: String(localized: "Your session ended. Sign in again.")
		case .invalidResponse: String(localized: "The server sent something this app can’t read. Update the app and try again.")
		}
	}
}

extension DocumentLibrary.ImportFailure {
	var message: String {
		switch self {
		case .problem(.unsupported):
			String(localized: "This file type can’t be imported. Use a PDF, Word, Reactive Resume or JSON Resume file, or a LinkedIn export (.zip).")
		case .problem(.legacyWord):
			String(localized: "Legacy Word files aren’t supported. Open the file in Word and save it as .docx first.")
		case .problem(.wordNeedsAI):
			String(localized: "Reading Word files needs an AI provider. Set one up on the web in Settings, or import a PDF or JSON file instead.")
		case let .api(.server(failure)) where failure.code == "BAD_REQUEST":
			String(localized: "The file couldn’t be read as a resume.")
		case let .api(.server(failure)) where failure.code == "BAD_GATEWAY":
			String(localized: "Couldn’t reach the AI provider. Try again in a moment.")
		case let .api(error): error.message
		}
	}
}
