import ReactiveResumeKit
import SwiftUI

/// Each HTML field owns its guarded conversion. Parsing/export runs off-main; revision + source checks
/// prevent an old worker result overwriting undo, refresh, deletion, or newer keystrokes.
struct WriteRichText: View {
	let field: WriteBinding
	var title = "Description"
	var improves = true
	@Environment(\.fontResolutionContext) private var fontContext
	@State private var loaded: RichTextField?
	@State private var lastSaved: String?
	@State private var error: String?
	@State private var revision = 0
	@Environment(SessionModel.self) private var session
	@State private var improve = false

	private var html: String { field.value?.string ?? "" }
	var body: some View {
		Section {
			if let loaded {
				if loaded.isEditable {
					RichTextEditor(text: Binding(get: { self.loaded?.text ?? AttributedString() }, set: edit))
						.frame(minHeight: 240)
						.accessibilityLabel(Text(LocalizedStringKey(title)))
				} else {
					Label("Edit this field on the web", systemImage: "lock.doc")
					Text(loaded.reasons.joined(separator: ". ")).font(.footnote).foregroundStyle(.secondary)
					Text("Original formatting is preserved. Your PDF still includes this content.").font(.footnote)
					DisclosureGroup("Original HTML") { Text(loaded.originalHTML).font(.caption.monospaced()).textSelection(.enabled) }
				}
			} else { ProgressView("Loading text…") }
			if let error { Label(error, systemImage: "exclamationmark.triangle").font(.footnote).foregroundStyle(.red) }
			if improves { Button("Improve", systemImage: "sparkles") { improve = true }.disabled(loaded?.isEditable != true || field.draft.isLocked) }
		} header: { Text(LocalizedStringKey(title)) }
		.sheet(isPresented: $improve) {
			if let renderer = session.drafts?.renderer { ImproveSheet(field: field, renderer: renderer) }
		}
		.task(id: html) {
			guard html != lastSaved else { return }
			revision += 1
			let token = revision
			let source = html
			do {
				let result = try await Task.detached(priority: .userInitiated) { try RichTextHTML.load(source) }.value
				guard !Task.isCancelled, revision == token, html == source else { return }
				loaded = result; lastSaved = source; error = nil
			} catch { self.error = String(localized: "Couldn't load text. Original content is preserved.") }
		}
	}

	private func edit(_ text: AttributedString) {
		guard var snapshot = loaded, snapshot.isEditable else { return }
		snapshot.text = text
		loaded = snapshot
		revision += 1
		let token = revision
		let source = html
		let context = fontContext
		let stable = snapshot
		Task {
			do {
				let output = try await Task.detached(priority: .userInitiated) { try stable.htmlForSave(fontContext: context) }.value
				guard revision == token, field.value?.string == source else { return }
				lastSaved = output
				field.set(.string(output))
				error = nil
			} catch {
				guard revision == token else { return }
				self.error = String(localized: "Couldn't save this formatting. Your text remains here; remove unsupported formatting and try again.")
			}
		}
	}
}
