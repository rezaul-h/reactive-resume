import ReactiveResumeKit
import SwiftUI
import UIKit

/// A short message over the library after an action, with Undo where it can be undone (the web's toast).
struct LibraryNotice: Identifiable, Equatable {
	let id = UUID()
	let text: String
	var isError = false
	var undo: [DocumentSummary] = []

	static func == (a: LibraryNotice, b: LibraryNotice) -> Bool { a.id == b.id }
}

/// The documents a sheet works on; a new value each time so the sheet re-presents.
struct DocumentBatch: Identifiable {
	let id = UUID()
	let documents: [DocumentSummary]
}

/// Every card/menu/selection action, shared by the library grid, Trash and Search. Runs the call, then says what
/// happened in a `LibraryNotice` (never an alert for recoverable errors).
@MainActor @Observable
final class LibraryActions {
	let library: DocumentLibrary
	var notice: LibraryNotice?
	var renaming = false
	var renameText = ""
	/// Kept apart from `renaming`: the alert clears its binding before the Rename button's action runs.
	private var renameTarget: DocumentSummary?
	var tagging: DocumentBatch?
	var linking: DocumentSummary?
	var purging: DocumentSummary?
	var copyingForJob: DocumentSummary?

	init(library: DocumentLibrary) {
		self.library = library
	}

	private func say(_ text: String, isError: Bool = false, undo: [DocumentSummary] = []) {
		notice = LibraryNotice(text: text, isError: isError, undo: undo)
	}

	private func run(_ action: () async throws(APIError) -> Void) async {
		do throws(APIError) {
			try await action()
		} catch {
			say(error.message, isError: true)
		}
	}

	func startRename(_ document: DocumentSummary) {
		renameText = document.name
		renameTarget = document
		renaming = true
	}

	func commitRename() async {
		guard let document = renameTarget, DocumentInputValidation.validName(renameText) else { return }
		renameTarget = nil
		await run { () async throws(APIError) in try await library.rename(document, to: renameText.trimmingCharacters(in: .whitespacesAndNewlines)) }
	}

	func duplicate(_ document: DocumentSummary) async {
		await run { () async throws(APIError) in
			_ = try await library.duplicate(document, copyName: String(localized: "\(document.name) (copy)"))
			say(String(localized: "Duplicated"))
		}
	}

	func copyLink(_ document: DocumentSummary) {
		guard let url = library.publicURL(for: document) else { return }
		UIPasteboard.general.url = url
		say(String(localized: "Link copied"))
	}

	/// Undoable, so it doesn't ask first. Locked documents stay.
	func trash(_ documents: [DocumentSummary]) async {
		let (result, moved) = await library.trash(documents)
		if moved.isEmpty { return report(result) }
		let text = result.isComplete
			? String(AttributedString(localized: "^[\(moved.count) document](inflect: true) moved to Trash").characters)
			: String(localized: "Moved \(moved.count) of \(result.total) to Trash. Locked documents were skipped.")
		say(text, undo: moved)
	}

	func undo(_ notice: LibraryNotice) async {
		self.notice = nil
		_ = await library.restore(notice.undo)
	}

	func restore(_ document: DocumentSummary) async {
		let result = await library.restore([document])
		say(result.done == 1 ? String(localized: "Restored “\(document.name)”") : String(localized: "Couldn’t restore “\(document.name)”"), isError: result.done == 0)
	}

	func purge(_ document: DocumentSummary) async {
		await run { () async throws(APIError) in
			try await library.purge(document)
			say(String(localized: "Deleted “\(document.name)”"))
		}
	}

	func setLocked(_ documents: [DocumentSummary], _ isLocked: Bool) async {
		report(await library.setLocked(documents, isLocked))
	}

	func setPublic(_ documents: [DocumentSummary], _ isPublic: Bool) async {
		report(await library.setPublic(documents, isPublic))
	}

	func saveTags(_ documents: [DocumentSummary], _ tags: [String]) async {
		let shared = DocumentLibrary.sharedTags(documents)
		guard documents.filter({ !$0.isLocked }).allSatisfy({
			DocumentInputValidation.validTags(DocumentInputValidation.replacingSharedTags($0.tags, shared: shared, next: tags))
		}) else {
			say("Use up to 20 tags per document, 40 characters each.", isError: true)
			return
		}
		let result = await library.setTags(documents, to: tags)
		if !result.isComplete || documents.count > 1 { report(result) }
	}

	func link(_ document: DocumentSummary, to applicationID: String?) async {
		await run { () async throws(APIError) in try await library.linkApplication(document, applicationID: applicationID) }
	}

	private func report(_ result: BatchResult) {
		if result.isComplete {
			say(String(AttributedString(localized: "^[\(result.done) document](inflect: true) updated").characters))
		} else {
			say(
				String(localized: "Updated \(result.done) of \(result.total). Locked documents, and letters for public links, were skipped."),
				isError: result.done == 0
			)
		}
	}
}

/// The card's menu: Open, Copy Public Link, Select, Rename, Duplicate, Copy for a Job (or Link to Application), Tags,
/// Lock, then Move to Trash. In Trash: Restore and Delete Now.
struct DocumentMenu: View {
	let document: DocumentSummary
	let actions: LibraryActions
	var onOpen: (() -> Void)?
	var onSelect: (() -> Void)?

	var body: some View {
		if document.trashedAt != nil {
			Button("Restore", systemImage: "arrow.uturn.backward") { Task { await actions.restore(document) } }
			Button("Delete Now…", systemImage: "trash", role: .destructive) { actions.purging = document }
		} else {
			if let onOpen { Button("Open", systemImage: "arrow.up.forward.square", action: onOpen) }
			if actions.library.publicURL(for: document) != nil {
				Button("Copy Public Link", systemImage: "link") { actions.copyLink(document) }
			}
			if let onSelect { Button("Select", systemImage: "checkmark.circle", action: onSelect) }
			Section {
				Button("Rename", systemImage: "pencil") { actions.startRename(document) }
					.disabled(document.isLocked)
				Button("Duplicate", systemImage: "plus.square.on.square") { Task { await actions.duplicate(document) } }
				if document.kind == .resume {
					Button("Copy for a Job…", systemImage: "briefcase") { actions.copyingForJob = document }
				} else {
					Button("Link to Application…", systemImage: "briefcase") { actions.linking = document }
						.disabled(document.isLocked)
				}
				Button("Tags…", systemImage: "tag") { actions.tagging = DocumentBatch(documents: [document]) }
					.disabled(document.isLocked)
				if document.isLocked {
					Button("Unlock", systemImage: "lock.open") { Task { await actions.setLocked([document], false) } }
				} else {
					Button("Lock Editing", systemImage: "lock") { Task { await actions.setLocked([document], true) } }
				}
			}
			Button("Move to Trash", systemImage: "trash", role: .destructive) { Task { await actions.trash([document]) } }
				.disabled(document.isLocked)
		}
	}
}

extension View {
	/// The rename alert, tags/link/copy-for-job sheets, the delete confirmation and the notice banner.
	func libraryActions(_ actions: LibraryActions, onOpen: @escaping (Route) -> Void) -> some View {
		modifier(LibraryActionsModifier(actions: actions, onOpen: onOpen))
	}
}

private struct LibraryActionsModifier: ViewModifier {
	@Bindable var actions: LibraryActions
	let onOpen: (Route) -> Void
	@Environment(\.accessibilityReduceMotion) private var reduceMotion

	func body(content: Content) -> some View {
		content
			.sheet(isPresented: $actions.renaming) {
				NavigationStack {
					Form {
						TextField("Name", text: $actions.renameText)
						if !DocumentInputValidation.validName(actions.renameText) {
							Text("Use a name between 1 and 100 characters.").foregroundStyle(.red)
						}
					}
					.navigationTitle("Rename")
					.toolbar {
						ToolbarItem(placement: .cancellationAction) {
							Button("Cancel") { actions.renaming = false }
						}
						ToolbarItem(placement: .confirmationAction) {
							Button("Rename") {
								actions.renaming = false
								Task { await actions.commitRename() }
							}.disabled(!DocumentInputValidation.validName(actions.renameText))
						}
					}
				}
				.presentationDetents([.medium])
			}
			.confirmationDialog(
				Text("Delete “\(actions.purging?.name ?? "")” now?"),
				isPresented: Binding { actions.purging != nil } set: { if !$0 { actions.purging = nil } },
				titleVisibility: .visible,
				presenting: actions.purging
			) { document in
				Button("Delete Now", role: .destructive) { Task { await actions.purge(document) } }
				Button("Keep in Trash", role: .cancel) {}
			} message: { _ in
				Text("It will be deleted for good and can’t be restored.")
			}
			.sheet(item: $actions.tagging) { batch in
				TagsEditor(documents: batch.documents, allTags: DocumentFilter.tags(in: actions.library.documents)) { tags in
					Task { await actions.saveTags(batch.documents, tags) }
				}
			}
			.sheet(item: $actions.linking) { document in
				LinkApplicationSheet(document: document, library: actions.library) { applicationID in
					Task { await actions.link(document, to: applicationID) }
				}
			}
			.sheet(item: $actions.copyingForJob) { document in
				NewDocumentSheet(library: actions.library, copySource: document, onOpen: onOpen)
			}
			.safeAreaInset(edge: .bottom) {
				if let notice = actions.notice {
					NoticeBanner(notice: notice) { Task { await actions.undo(notice) } }
						.accessibilityAction(named: Text("Dismiss")) { actions.notice = nil }
						.transition(.opacity)
						.task(id: notice.id) {
							UIAccessibility.post(
								notification: .announcement, argument: notice.text)
							guard !UIAccessibility.isVoiceOverRunning else { return }
							try? await Task.sleep(for: .seconds(6))
							if actions.notice == notice { actions.notice = nil }
						}
				}
			}
			.animation(reduceMotion ? nil : .smooth, value: actions.notice)
	}
}

/// The notice: one line and Undo. Plain secondary background (custom glass is reserved for the builder).
private struct NoticeBanner: View {
	let notice: LibraryNotice
	let onUndo: () -> Void

	var body: some View {
		HStack(spacing: 12) {
			Label {
				Text(verbatim: notice.text)
			} icon: {
				Image(systemName: notice.isError ? "exclamationmark.triangle.fill" : "checkmark.circle.fill")
					.foregroundStyle(notice.isError ? AnyShapeStyle(.orange) : AnyShapeStyle(.tint))
			}
			.font(.subheadline)
			Spacer(minLength: 0)
			if !notice.undo.isEmpty {
				Button("Undo", action: onUndo).fontWeight(.semibold)
			}
		}
		.padding(.horizontal, 16)
		.padding(.vertical, 12)
		.background(Color(.secondarySystemBackground), in: .rect(cornerRadius: 16, style: .continuous))
		.padding(.horizontal)
		.padding(.bottom, 8)
		.accessibilityElement(children: .combine)
		.accessibilityAddTraits(.updatesFrequently)
	}
}

/// Tags for one document or a selection: shows the tags they all share; added tags go on each, removed ones come off.
struct TagsEditor: View {
	let documents: [DocumentSummary]
	let allTags: [String]
	let onSave: ([String]) -> Void
	@Environment(\.dismiss) private var dismiss
	@State private var tags: [String] = []
	@State private var newTag = ""

	private var pendingTags: [String] {
		let tag = newTag.trimmingCharacters(in: .whitespacesAndNewlines)
		return tag.isEmpty || tags.contains(tag) ? tags : tags + [tag]
	}
	private var valid: Bool {
		DocumentInputValidation.validTags(pendingTags) && documents.filter { !$0.isLocked }.allSatisfy {
			DocumentInputValidation.validTags(DocumentInputValidation.replacingSharedTags(
				$0.tags, shared: DocumentLibrary.sharedTags(documents), next: pendingTags))
		}
	}
	var body: some View {
		NavigationStack {
			Form {
				Section {
					if !valid { Text("Use up to 20 tags per document, 40 characters each.").foregroundStyle(.red) }
					ForEach(tags, id: \.self) { tag in Text(verbatim: "#\(tag)") }
						.onDelete { tags.remove(atOffsets: $0) }
					TextField("Add Tag", text: $newTag)
						.textInputAutocapitalization(.never)
						.autocorrectionDisabled()
						.submitLabel(.done)
						.onSubmit(add)
				} footer: {
					if documents.count > 1 {
						Text("Shows the tags they all share. Tags you add go on every document; tags you remove come off every one. Locked documents are left as they are.")
					} else {
						Text("Tags group documents in the library; filter by one from the Sort and Filter menu.")
					}
				}
				let suggestions = allTags.filter { !tags.contains($0) }
				if !suggestions.isEmpty {
					Section("Suggestions") {
						ForEach(suggestions, id: \.self) { tag in
							Button { newTag = tag; add() } label: { Label { Text(verbatim: "#\(tag)") } icon: { Image(systemName: "plus.circle") } }
						}
					}
				}
			}
			.navigationTitle(documents.count > 1 ? Text("Tags for \(documents.count) Documents") : Text("Tags"))
			.navigationBarTitleDisplayMode(.inline)
			.toolbar {
				ToolbarItem(placement: .cancellationAction) { Button("Cancel", role: .cancel) { dismiss() } }
				ToolbarItem(placement: .confirmationAction) {
					Button("Save") {
						guard valid else { return }
						add()
						onSave(tags)
						dismiss()
					}.disabled(!valid)
				}
			}
			.onAppear { tags = DocumentLibrary.sharedTags(documents) }
		}
		.presentationDetents([.medium, .large])
	}

	private func add() {
		guard valid else { return }
		let tag = newTag.trimmingCharacters(in: .whitespacesAndNewlines)
		newTag = ""
		guard !tag.isEmpty, !tags.contains(tag) else { return }
		tags.append(tag)
	}
}

/// Link to Application: the open job this letter is for.
struct LinkApplicationSheet: View {
	let document: DocumentSummary
	let library: DocumentLibrary
	let onChoose: (String?) -> Void
	@Environment(\.dismiss) private var dismiss
	@State private var applications: [JobApplication]?
	@State private var error: APIError?

	var body: some View {
		NavigationStack {
			List {
				if let applications {
					if applications.isEmpty {
						Text("No applications yet. Add one in Applications first.").foregroundStyle(.secondary)
					}
					ForEach(applications) { application in
						Button {
							onChoose(application.id)
							dismiss()
						} label: {
							HStack {
								VStack(alignment: .leading) {
									Text(verbatim: application.role).foregroundStyle(Color.primary)
									Text(verbatim: application.company).font(.caption).foregroundStyle(Color.secondary)
								}
								Spacer()
								if document.application?.id == application.id {
									Image(systemName: "checkmark").foregroundStyle(.tint)
								}
							}
						}
					}
				} else if let error {
					Label(error.message, systemImage: "exclamationmark.triangle")
				} else {
					ProgressView()
				}
			}
			.navigationTitle("Link to Application")
			.navigationBarTitleDisplayMode(.inline)
			.toolbar {
				ToolbarItem(placement: .cancellationAction) { Button("Cancel", role: .cancel) { dismiss() } }
				if document.application != nil {
					ToolbarItem(placement: .destructiveAction) {
						Button("Unlink", role: .destructive) {
							onChoose(nil)
							dismiss()
						}
					}
				}
			}
			.task {
				do throws(APIError) { applications = try await library.openApplications() } catch { self.error = error }
			}
		}
		.presentationDetents([.medium, .large])
	}
}
