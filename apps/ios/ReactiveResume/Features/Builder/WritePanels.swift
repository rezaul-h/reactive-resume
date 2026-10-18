import ReactiveResumeKit
import SwiftUI

/// Resume Write panel owns outline and stock native detail presentation.
struct BasicsForm: View {
	let draft: DraftSession
	var focusRequest: WriteFocus.Request?
	var body: some View { ResumeWritePanel(draft: draft, focusRequest: focusRequest) }
}

/// Write for letters, first slice: the body as plain text (paragraphs and line breaks). A body with any other
/// formatting stays read-only until the rich-text editor lands, so editing here never strips it.
struct LetterBodyEditor: View {
	let draft: DraftSession

	var body: some View {
		let html = draft.content?["content"]?.string ?? ""
		Form {
			if draft.isLocked { LockedNotice(kind: .letter) }
			Section("Body") {
				if LetterText.isPlain(html) {
					TextField("Body", text: bodyText, axis: .vertical)
						.lineLimit(12...)
				} else {
					FormattedTextNotice(text: LetterText.text(fromHTML: html))
				}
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
	/// Only bare paragraphs and line breaks: what the plain-text editor writes back unchanged. Anything else (bold,
	/// lists, links, attributes) would be lost by an edit here.
	static func isPlain(_ html: String) -> Bool {
		let stripped = html.replacingOccurrences(of: #"</?p>|<br\s*/?>"#, with: "", options: .regularExpression)
		// Entities the text conversion can't write back the same way (&nbsp;, &#8217;…) count as formatting too.
		let entities = stripped.replacingOccurrences(of: "&(lt|gt|quot|#39|amp);", with: "", options: .regularExpression)
		return !stripped.contains("<") && !entities.contains("&")
	}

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
