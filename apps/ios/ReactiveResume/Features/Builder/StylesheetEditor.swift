import ReactiveResumeKit
import SwiftUI

/// Keeps stock selection, dictation, keyboard and accessibility behavior.
struct StylesheetEditor: View {
	@Binding var text: String
	let data: JSONValue
	let validate: (String) async throws -> Bool
	@State private var selection: TextSelection?
	@State private var color = Color.blue
	@State private var failure: String?
	@State private var formatting = false

	private var range: Range<String.Index> {
		if let selection, case let .selection(range) = selection.indices { return range }
		return text.endIndex..<text.endIndex
	}
	private var offset: Int { range.upperBound.utf16Offset(in: text) }
	private var targets: [(label: String, selector: String)] {
		var result = [("Header", "header")]
		func section(_ id: String, _ value: JSONValue) {
			let label = value["title"]?.string.flatMap { $0.isEmpty ? nil : $0 } ?? id.capitalized
			let selector = StylesheetEditing.selector(kind: "section", id: id)
			result.append((label, selector))
			for item in value["items"]?.array ?? [] {
				guard let itemID = item["id"]?.string else { continue }
				let name = ["name", "company", "school", "title", "network", "language"].compactMap { item[$0]?.string }.first(where: { !$0.isEmpty }) ?? itemID
				result.append((label + " › " + name, selector + " " + StylesheetEditing.selector(kind: "item", id: itemID)))
			}
		}
		if let summary = data["summary"] { section("summary", summary) }
		if case let .object(sections) = data["sections"] { for id in sections.keys.sorted() { section(id, sections[id]!) } }
		for custom in data["customSections"]?.array ?? [] { if let id = custom["id"]?.string { section(id, custom) } }
		return result
	}

	var body: some View {
		VStack(alignment: .leading, spacing: 12) {
			TextEditor(text: $text, selection: $selection)
				.font(.body.monospaced()).autocorrectionDisabled().textInputAutocapitalization(.never)
				.frame(minHeight: 240).accessibilityLabel(Text("Semantic CSS stylesheet"))
			ViewThatFits(in: .horizontal) {
				HStack { targetMenu; completionMenu; formatButton }
				VStack(alignment: .leading) { targetMenu; completionMenu; formatButton }
			}
			ColorPicker("Stylesheet colour", selection: $color, supportsOpacity: true)
			Button("Insert colour") {
				let value = color.resolve(in: EnvironmentValues())
				let css = String(format: "rgba(%d, %d, %d, %.3f)", Int((value.red * 255).rounded()), Int((value.green * 255).rounded()), Int((value.blue * 255).rounded()), value.opacity)
				replace(range, with: css)
			}
			if let failure { Text(verbatim: failure).foregroundStyle(.red) }
			Text("Choose a document target to add its rule. Completion inserts at the cursor; select a colour value before replacing it.").font(.footnote).foregroundStyle(.secondary)
		}
	}

	private var targetMenu: some View {
		Menu("Style target") {
			ForEach(targets.indices, id: \.self) { index in
				Button(targets[index].label) {
					let selector = targets[index].selector
					if let existing = text.range(of: selector + " {") {
						selection = TextSelection(insertionPoint: existing.upperBound)
					} else {
						selection = nil
						text += (text.isEmpty ? "" : "\n\n") + selector + " {\n\t\n}\n"
						selection = TextSelection(insertionPoint: text.index(text.endIndex, offsetBy: -3))
					}
				}.help(targets[index].selector)
			}
		}
	}

	private var completionMenu: some View {
		Menu("Complete") {
			ForEach(StylesheetEditing.completions(text, offset: offset), id: \.self) { label in
				Button(label) {
					let start = String.Index(utf16Offset: StylesheetEditing.completionStart(text, offset: offset), in: text)
					replace(start..<range.upperBound, with: label)
				}
			}
		}
	}

	private var formatButton: some View {
		Button("Format stylesheet") {
			let snapshot = text
			formatting = true
			Task {
				defer { formatting = false }
				do {
					guard try await validate(snapshot), let formatted = StylesheetEditing.format(snapshot) else {
						failure = String(localized: "Fix stylesheet errors before formatting."); return
					}
					guard text == snapshot else { return }
					selection = nil; text = formatted; failure = nil
				} catch { failure = String(localized: "Could not validate stylesheet. Try again.") }
			}
		}.disabled(formatting)
	}

	private func replace(_ range: Range<String.Index>, with value: String) {
		let start = range.lowerBound.utf16Offset(in: text)
		selection = nil
		text.replaceSubrange(range, with: value)
		selection = TextSelection(insertionPoint: String.Index(utf16Offset: start + value.utf16.count, in: text))
	}
}
