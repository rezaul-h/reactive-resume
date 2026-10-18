import ReactiveResumeKit
import SwiftUI

/// History, as the web's: name the current state, open any version read-only, restore it (the current state is kept
/// as "Before restore" first) and rename or delete named versions. Restores go through the draft, so the open
/// document takes the restored copy with the same conflict rules as a save.
struct HistoryPanel: View {
	let draft: DraftSession
	let renderer: DocumentRenderer
	@State private var versions: [DocumentVersion]?
	@State private var name = ""
	@State private var busy = false
	@State private var message: String?
	@State private var failure: String?
	@State private var viewing: DocumentVersion?
	@State private var renaming: DocumentVersion?
	@State private var newName = ""
	@State private var deleting: DocumentVersion?

	private var api: DocumentAPI { renderer.api }

	var body: some View {
		Form {
			Section {
				TextField("Name this version, e.g. Sent to Lumen", text: $name)
					.onSubmit(save)
					.submitLabel(.done)
				Button("Save Version", systemImage: "bookmark", action: save)
					.disabled(name.trimmingCharacters(in: .whitespaces).isEmpty || busy)
			} footer: {
				if let failure {
					Label { Text(verbatim: failure) } icon: { Image(systemName: "exclamationmark.triangle") }
				} else if let message {
					Text(verbatim: message)
				}
			}
			Section {
				row(title: String(localized: "Now"), detail: draft.kind == .resume ? String(localized: "The resume as it is") : String(localized: "The letter as it is"), current: true)
				if let versions {
					ForEach(versions) { version in
						Button { viewing = version } label: {
							row(title: Self.title(version), detail: "\(Self.time(version.createdAt)) · \(Self.detail(version))", named: version.kind == "named")
						}
						.contextMenu { if version.kind == "named" { menu(version) } }
						.swipeActions { if version.kind == "named" { menu(version) } }
					}
				} else if failure == nil {
					ProgressView()
				}
				if failure != nil {
					Button("Try Again") { Task { await load() } }
				}
			} header: {
				Text("Versions")
			} footer: {
				VStack(alignment: .leading, spacing: 6) {
					if let versions, versions.count <= 1 { Text("Only one version so far. Every editing session adds one automatically.") }
					Text("Autosaves are grouped by session and kept for 90 days. Named versions are kept until you delete them. Restoring saves the current state first.")
				}
			}
		}
		.refreshable { await load() }
		.task { await load() }
		.sheet(item: $viewing) { version in
			VersionPreview(draft: draft, renderer: renderer, version: version, title: Self.title(version), when: Self.moment(version.createdAt)) {
				await restore(version)
			}
		}
		.alert("Rename Version", isPresented: Binding { renaming != nil } set: { if !$0 { renaming = nil } }) {
			TextField("Name", text: $newName)
			Button("Rename") { if let version = renaming { rename(version) } }
			Button("Cancel", role: .cancel) {}
		}
		.confirmationDialog(
			Text("Delete “\(deleting.map(Self.title) ?? "")”?"),
			isPresented: Binding { deleting != nil } set: { if !$0 { deleting = nil } },
			titleVisibility: .visible
		) {
			Button("Delete", role: .destructive) { if let version = deleting { delete(version) } }
		} message: {
			Text("Named versions are kept until you delete them. This can't be undone.")
		}
		.sensoryFeedback(.success, trigger: message)
	}

	@ViewBuilder private func menu(_ version: DocumentVersion) -> some View {
		Button("Rename…", systemImage: "pencil") {
			newName = version.name ?? ""
			renaming = version
		}
		Button("Delete", systemImage: "trash", role: .destructive) { deleting = version }
	}

	private func row(title: String, detail: String, current: Bool = false, named: Bool = false) -> some View {
		HStack(spacing: 12) {
			Image(systemName: current ? "circle.fill" : named ? "bookmark.fill" : "circle")
				.font(.caption)
				.foregroundStyle(current ? AnyShapeStyle(.tint) : AnyShapeStyle(.secondary))
				.accessibilityHidden(true)
			VStack(alignment: .leading, spacing: 2) {
				Text(verbatim: title).foregroundStyle(Color.primary).fontWeight(named ? .semibold : .regular)
				Text(verbatim: detail).font(.footnote).foregroundStyle(Color.secondary).monospacedDigit()
			}
		}
	}

	private func load() async {
		do {
			versions = try await api.versions(draft.kind, id: draft.id)
			failure = nil
		} catch {
			failure = error.message
		}
	}

	private func run(_ action: @escaping () async throws -> Void) {
		busy = true
		failure = nil
		Task {
			do { try await action() } catch { failure = APIError(error).message }
			busy = false
			await load()
		}
	}

	private func save() {
		let trimmed = String(name.trimmingCharacters(in: .whitespaces).prefix(draft.kind == .resume ? 80 : 100))
		guard !trimmed.isEmpty else { return }
		run {
			// The version saves what the server has: send pending edits first, as the web does.
			await draft.flush()
			guard !draft.hasUnsavedChanges else { throw APIError.offline }
			try await api.createVersion(draft.kind, id: draft.id, name: trimmed)
			name = ""
			message = String(localized: "Saved “\(trimmed)”")
		}
	}

	private func restore(_ version: DocumentVersion) async {
		busy = true
		failure = nil
		do {
			try await draft.serverWrite(resetsHistory: true) { () throws(APIError) in
				try await api.restoreVersion(draft.kind, id: draft.id, versionID: version.id)
			}
			message = String(localized: "Restored the version from \(Self.moment(version.createdAt)). Your previous state is saved as “Before restore”.")
		} catch {
			failure = error.message
		}
		busy = false
		await load()
	}

	private func rename(_ version: DocumentVersion) {
		let trimmed = newName.trimmingCharacters(in: .whitespaces)
		guard !trimmed.isEmpty, trimmed != version.name else { return }
		run { try await api.renameVersion(draft.kind, id: draft.id, versionID: version.id, name: trimmed) }
	}

	private func delete(_ version: DocumentVersion) {
		let title = Self.title(version)
		run {
			try await api.deleteVersion(draft.kind, id: draft.id, versionID: version.id)
			message = String(localized: "Deleted “\(title)”")
		}
	}

	// MARK: Wording (the web's `format.ts`)

	static func title(_ version: DocumentVersion) -> String {
		switch version.kind {
		case "named": version.name.flatMap { $0.isEmpty ? nil : $0 } ?? String(localized: "Named version")
		case "created": String(localized: "Created")
		case "import": String(localized: "Imported")
		case "auto": String(localized: "Editing session")
		case "before-restore": String(localized: "Before restore")
		case "restored": String(localized: "Restored a version")
		case "ai": String(localized: "AI edit")
		case "sent": version.name.map { String(localized: "Sent to \($0)") } ?? String(localized: "Sent")
		default: version.kind
		}
	}

	static func detail(_ version: DocumentVersion) -> String {
		switch version.kind {
		case "named": String(localized: "named")
		case "auto", "before-restore": String(localized: "autosaved")
		case "ai": String(localized: "from the assistant or API")
		default: String(localized: "saved")
		}
	}

	/// "Today 14:02", "Yesterday 09:15", "Sep 16", or "Sep 16, 2025" for another year.
	static func time(_ date: Date) -> String {
		let calendar = Calendar.current
		let clock = date.formatted(date: .omitted, time: .shortened)
		if calendar.isDateInToday(date) { return String(localized: "Today \(clock)") }
		if calendar.isDateInYesterday(date) { return String(localized: "Yesterday \(clock)") }
		let sameYear = calendar.isDate(date, equalTo: .now, toGranularity: .year)
		return date.formatted(sameYear ? .dateTime.month(.abbreviated).day() : .dateTime.month(.abbreviated).day().year())
	}

	static func moment(_ date: Date) -> String { date.formatted(date: .abbreviated, time: .shortened) }
}

/// A version on its own page, read-only, with Restore.
private struct VersionPreview: View {
	let draft: DraftSession
	let renderer: DocumentRenderer
	let version: DocumentVersion
	let title: String
	let when: String
	let restore: () async -> Void
	@State private var preview: PreviewModel
	@State private var failed = false
	@State private var confirm = false
	@State private var restoring = false
	@Environment(\.dismiss) private var dismiss

	init(draft: DraftSession, renderer: DocumentRenderer, version: DocumentVersion, title: String, when: String, restore: @escaping () async -> Void) {
		self.draft = draft
		self.renderer = renderer
		self.version = version
		self.title = title
		self.when = when
		self.restore = restore
		_preview = State(initialValue: PreviewModel(renderer: renderer))
	}

	var body: some View {
		NavigationStack {
			Group {
				if failed {
					ContentUnavailableView {
						Label("Couldn't Open This Version", systemImage: "exclamationmark.triangle")
					} description: {
						Text("Check your connection and try again.")
					} actions: {
						Button("Try Again") { Task { await load() } }.buttonStyle(.borderedProminent)
					}
				} else {
					PreviewPane(preview: preview)
				}
			}
			.navigationTitle(Text(verbatim: title))
			.navigationSubtitle(Text("\(when) · read-only"))
			.navigationBarTitleDisplayMode(.inline)
			.toolbar {
				ToolbarItem(placement: .cancellationAction) { Button("Back to Now") { dismiss() } }
				ToolbarItem(placement: .confirmationAction) {
					Button("Restore") { confirm = true }
						.disabled(draft.isLocked || failed || restoring)
				}
			}
			.confirmationDialog("Restore this version?", isPresented: $confirm, titleVisibility: .visible) {
				Button("Restore This Version") {
					restoring = true
					Task {
						await restore()
						dismiss()
					}
				}
			} message: {
				Text("Your current state is saved as “Before restore” first, so you can go back to it.")
			}
		}
		.task { await load() }
	}

	private func load() async {
		failed = false
		do {
			let content = try await renderer.api.versionContent(draft.kind, id: draft.id, versionID: version.id)
			if draft.kind == .resume {
				preview.request(.resume(data: content))
			} else {
				var letter = draft.document ?? .object([:])
				if case let .object(fields) = content { for (key, value) in fields { letter[key] = value } }
				preview.request(.letter(letter))
			}
		} catch {
			failed = true
		}
	}
}
