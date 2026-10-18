#if canImport(UIKit)
import UIKit

/// Commands operate on native paragraph styles, never on visible marker text.
@MainActor enum RichTextListEditing {
	enum Command { case toggle(ordered: Bool), indent, outdent }

	static func style(in view: UITextView, at location: Int) -> NSMutableParagraphStyle {
		let attributes = location < view.textStorage.length ? view.textStorage.attributes(at: location, effectiveRange: nil) : view.typingAttributes
		return (attributes[.paragraphStyle] as? NSParagraphStyle)?.mutableCopy() as? NSMutableParagraphStyle ?? NSMutableParagraphStyle()
	}

	static func apply(_ command: Command, to view: UITextView) {
		let text = view.textStorage.string as NSString
		let selection = view.selectedRange
		let selected = text.paragraphRange(for: selection)
		var location = selected.location
		let initial = style(in: view, at: location).textLists
		let newList: NSTextList?
		switch command {
		case .toggle(let ordered):
			newList = NSTextList(markerFormat: ordered ? .decimal : .disc, options: [], startingItemNumber: 1)
		case .indent:
			guard location > 0, !initial.isEmpty else { return }
			let preceding = style(in: view, at: location - 1).textLists
			guard preceding.count >= initial.count, Array(preceding.prefix(initial.count)).elementsEqual(initial, by: { $0 === $1 }) else { return }
			newList = preceding.count > initial.count ? preceding[initial.count] : NSTextList(markerFormat: initial.last!.markerFormat, options: [], startingItemNumber: 1)
		case .outdent:
			guard !initial.isEmpty else { return }
			newList = nil
		}
		let removeToggle: Bool
		if case .toggle(let ordered) = command { removeToggle = initial.last?.markerFormat == (ordered ? .decimal : .disc) }
		else { removeToggle = false }
		while location < text.length {
			let range = text.paragraphRange(for: NSRange(location: location, length: 0))
			let paragraph = style(in: view, at: location)
			let path = paragraph.textLists
			let isDescendant = location >= NSMaxRange(selected) && !initial.isEmpty && path.count > initial.count && Array(path.prefix(initial.count)).elementsEqual(initial, by: { $0 === $1 })
			if location >= NSMaxRange(selected) && !isDescendant { break }
			switch command {
			case .toggle:
				if initial.isEmpty { paragraph.textLists = [newList!] }
				else if path.count >= initial.count {
					if removeToggle { paragraph.textLists.remove(at: initial.count - 1) }
					else { paragraph.textLists[initial.count - 1] = newList! }
				}
			case .indent:
				if path.count >= initial.count { paragraph.textLists.insert(newList!, at: initial.count) }
			case .outdent:
				if path.count >= initial.count { paragraph.textLists.remove(at: initial.count - 1) }
			}
			view.textStorage.addAttribute(.paragraphStyle, value: paragraph, range: range)
			location = NSMaxRange(range)
		}
		if selected.location == text.length {
			let paragraph = style(in: view, at: text.length)
			switch command {
			case .toggle: paragraph.textLists = removeToggle ? Array(initial.dropLast()) : Array(initial.dropLast()) + [newList!]
			case .indent: paragraph.textLists.append(newList!)
			case .outdent: paragraph.textLists = Array(initial.dropLast())
			}
			view.typingAttributes[.paragraphStyle] = paragraph
		} else { view.typingAttributes[.paragraphStyle] = style(in: view, at: selection.location) }
	}

	/// Empty Return and Backspace at item start lift one level. TextKit inserts other text.
	static func shouldChange(_ view: UITextView, range: NSRange, replacement: String, outdent: () -> Void) -> Bool {
		guard view.markedTextRange == nil else { return true }
		let text = view.textStorage.string as NSString
		let caret = replacement.isEmpty ? NSMaxRange(range) : range.location
		let paragraph = text.paragraphRange(for: NSRange(location: caret, length: 0))
		guard !style(in: view, at: caret).textLists.isEmpty else { return true }
		if replacement == "\n", range.length == 0,
			text.substring(with: paragraph).trimmingCharacters(in: .newlines).isEmpty {
			outdent(); return false
		}
		if replacement.isEmpty, range.length == 1, caret == paragraph.location {
			outdent(); return false
		}
		return true
	}
}
#endif
