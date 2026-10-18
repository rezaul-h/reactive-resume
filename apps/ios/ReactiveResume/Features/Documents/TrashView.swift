import ReactiveResumeKit
import SwiftUI

/// Trash: documents stay 30 days, then go for good. Restore, or Delete Now after one confirmation.
struct TrashView: View {
	@Environment(SessionModel.self) private var session

	var body: some View {
		if let library = session.library {
			TrashList(library: library)
		}
	}
}

private struct TrashList: View {
	let library: DocumentLibrary
	@Environment(Router.self) private var router
	@State private var actions: LibraryActions

	init(library: DocumentLibrary) {
		self.library = library
		_actions = State(initialValue: LibraryActions(library: library))
	}

	var body: some View {
		Group {
			if library.trashed.isEmpty, !library.hasLoadedTrash {
				if let error = library.error {
					ContentUnavailableView {
						Label("Couldn’t Load Trash", systemImage: error.isOffline ? "wifi.slash" : "exclamationmark.triangle")
					} description: {
						Text(verbatim: error.message)
					} actions: {
						Button("Try Again") { Task { await library.refreshTrash() } }.buttonStyle(.borderedProminent)
					}
				} else {
					ProgressView()
				}
			} else if library.trashed.isEmpty {
				ContentUnavailableView {
					Label("Trash Is Empty", systemImage: "trash")
				} description: {
					Text("Items you move here stay for 30 days.")
				}
			} else {
				List {
					Section {
						ForEach(library.trashed.sorted { ($0.trashedAt ?? .distantPast) > ($1.trashedAt ?? .distantPast) }) { document in
							row(document)
						}
					} footer: {
						Text("Items are deleted permanently after 30 days.")
					}
				}
				.refreshable { await library.refreshTrash() }
			}
		}
		.navigationTitle("Trash")
		.navigationBarTitleDisplayMode(.inline)
		.navigationSubtitle(library.isOffline ? Text("Offline") : Text(verbatim: ""))
		.task { await library.refreshTrash() }
		.libraryActions(actions) { router.documents.append($0) }
	}

	private func row(_ document: DocumentSummary) -> some View {
		HStack(spacing: 12) {
			PaperThumbnail(document: document, origin: library.origin).frame(width: 44)
			VStack(alignment: .leading, spacing: 2) {
				Text(verbatim: document.name).font(.body.weight(.medium))
				Text(document.meta).font(.caption).foregroundStyle(.secondary).monospacedDigit()
				if let application = document.application {
					Text(verbatim: "\(application.company) · \(application.role)").font(.caption).foregroundStyle(.secondary)
				}
			}
		}
		.accessibilityElement(children: .combine)
		.swipeActions(edge: .trailing) {
			Button("Delete Now…", systemImage: "trash", role: .destructive) { actions.purging = document }
			Button("Restore", systemImage: "arrow.uturn.backward") { Task { await actions.restore(document) } }
				.tint(.accentColor)
		}
		.contextMenu { DocumentMenu(document: document, actions: actions) }
		.task(id: document.updatedAt) { await library.loadTemplate(for: document) }
		.accessibilityActions {
			Button("Restore") { Task { await actions.restore(document) } }
			Button("Delete Now") { actions.purging = document }
		}
	}
}
