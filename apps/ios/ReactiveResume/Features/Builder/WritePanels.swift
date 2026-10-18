import ReactiveResumeKit
import SwiftUI

/// Write for resumes, first slice: the Basics section, editing the draft (save, undo, preview) end to end.
struct BasicsForm: View {
	let draft: DraftSession
	@Environment(\.dynamicTypeSize) private var typeSize

	var body: some View {
		Form {
			if draft.isLocked { LockedNotice(kind: .resume) }
			Section("Basics") {
				row("Full Name", "name").textContentType(.name)
				row("Headline", "headline")
				row("Email", "email")
					.textContentType(.emailAddress)
					.keyboardType(.emailAddress)
					.textInputAutocapitalization(.never)
				row("Phone", "phone")
					.textContentType(.telephoneNumber)
					.keyboardType(.phonePad)
				row("Location", "location").textContentType(.fullStreetAddress)
				row("Website", "website", "url")
					.textContentType(.URL)
					.keyboardType(.URL)
					.textInputAutocapitalization(.never)
			}
		}
		.disabled(draft.isLocked)
	}

	/// A labelled field; the label stacks above the value at accessibility text sizes.
	private func row(_ label: LocalizedStringKey, _ path: String...) -> some View {
		LabeledContent(label) {
			// Wraps instead of truncating; leading once the label stacks above it at accessibility sizes.
			TextField(label, text: field(path), axis: .vertical)
				.multilineTextAlignment(typeSize.isAccessibilitySize ? .leading : .trailing)
		}
	}

	/// A text field bound to `data.basics.<path>`; each field is its own undo burst.
	private func field(_ path: [String]) -> Binding<String> {
		let path = ["basics"] + path
		return Binding {
			draft.content?[path: path]?.string ?? ""
		} set: { value in
			// One-line values: Return in a wrapping field must not add a line break.
			let line = value.replacingOccurrences(of: "\n", with: " ")
			draft.update(coalesceKey: path.joined(separator: ".")) { $0[path: path] = .string(line) }
		}
	}
}

/// Write for letters, first slice: the body as plain text (paragraphs and line breaks).
struct LetterBodyEditor: View {
	let draft: DraftSession

	var body: some View {
		Form {
			if draft.isLocked { LockedNotice(kind: .letter) }
			Section {
				TextField("Body", text: bodyText, axis: .vertical)
					.lineLimit(12...)
			} header: {
				Text("Body")
			} footer: {
				Text("Bold, italic and lists from the web editor are removed when you edit the body here.")
			}
		}
		.disabled(draft.isLocked)
	}

	private var bodyText: Binding<String> {
		Binding {
			LetterText.text(fromHTML: draft.content?["content"]?.string ?? "")
		} set: { value in
			draft.update(coalesceKey: "content") { $0["content"] = .string(LetterText.html(fromText: value)) }
		}
	}
}

private struct LockedNotice: View {
	let kind: DocumentAPI.Kind

	var body: some View {
		Section {
			Label(
				kind == .resume ? "This resume is locked and cannot be updated." : "This letter is locked and cannot be updated.",
				systemImage: "lock.fill"
			)
		}
	}
}

/// Letter bodies are HTML from the web editor; this panel edits them as paragraphs of text.
enum LetterText {
	static func text(fromHTML html: String) -> String {
		var text = html
		for (pattern, replacement) in [("</p>\\s*<p[^>]*>", "\n\n"), ("<br\\s*/?>", "\n"), ("<[^>]+>", "")] {
			text = text.replacingOccurrences(of: pattern, with: replacement, options: .regularExpression)
		}
		for (entity, character) in [("&lt;", "<"), ("&gt;", ">"), ("&quot;", "\""), ("&#39;", "'"), ("&nbsp;", " "), ("&amp;", "&")] {
			text = text.replacingOccurrences(of: entity, with: character)
		}
		return text
	}

	static func html(fromText text: String) -> String {
		text.replacingOccurrences(of: "\r\n", with: "\n")
			.components(separatedBy: "\n\n")
			.map { paragraph in
				let escaped = paragraph
					.replacingOccurrences(of: "&", with: "&amp;")
					.replacingOccurrences(of: "<", with: "&lt;")
					.replacingOccurrences(of: ">", with: "&gt;")
					.replacingOccurrences(of: "\n", with: "<br />")
				return "<p>\(escaped)</p>"
			}
			.joined()
	}
}
