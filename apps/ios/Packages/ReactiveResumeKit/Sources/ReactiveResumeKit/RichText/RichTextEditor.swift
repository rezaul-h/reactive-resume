import Foundation
import SwiftUI

/// Semantic attributes retained by the native editor and the host-only SwiftUI fallback.
public struct RichTextAttributes: AttributeScope {
	public let block: RichTextBlockAttribute
	public let lists: RichTextListsAttribute
	public let literal: RichTextLiteralAttribute
	public let paragraphAlignment: RichTextAlignmentAttribute
	public let foregroundColor: AttributeScopes.SwiftUIAttributes.ForegroundColorAttribute
	public let backgroundColor: AttributeScopes.SwiftUIAttributes.BackgroundColorAttribute
	public let font: AttributeScopes.SwiftUIAttributes.FontAttribute
	public let underlineStyle: AttributeScopes.SwiftUIAttributes.UnderlineStyleAttribute
	public let strikethroughStyle: AttributeScopes.SwiftUIAttributes.StrikethroughStyleAttribute
	public let link: AttributeScopes.FoundationAttributes.LinkAttribute
	public let inlinePresentationIntent: AttributeScopes.FoundationAttributes.InlinePresentationIntentAttribute
}

/// Parent supplies label, field-level read-only notice and stable worker save lifecycle.
public struct RichTextEditor: View {
	@Binding private var text: AttributedString
	@Environment(\.fontResolutionContext) private var fontContext

	public init(text: Binding<AttributedString>) { self._text = text }

	public var body: some View {
		#if canImport(UIKit)
		NativeRichTextEditor(text: $text, fontContext: fontContext)
		#else
		TextEditor(text: $text).attributedTextFormattingDefinition(RichTextAttributes.self)
		#endif
	}
}

#if canImport(UIKit)
import UIKit

/// Clipboard insertion is plain text; HTML imports must pass the per-field guard.
final class ResumeTextView: UITextView {
	override func paste(_ sender: Any?) {
		if let text = UIPasteboard.general.string { insertText(text) }
	}
}

struct NativeRichTextEditor: UIViewRepresentable {
	@Binding var text: AttributedString
	let fontContext: Font.Context
	func makeCoordinator() -> Coordinator { Coordinator(text: $text) }
	func makeUIView(context: Context) -> UITextView {
		let view = ResumeTextView(usingTextLayoutManager: true)
		(view.textLayoutManager?.textContentManager as? NSTextContentStorage)?.includesTextListMarkers = false
		view.allowsEditingTextAttributes = true
		view.adjustsFontForContentSizeCategory = true
		view.backgroundColor = .clear
		view.textColor = .label
		view.textFormattingConfiguration = .init(groups: [.init(components: [
			.init(componentKey: .fontAttributes, preferredSize: .automatic),
			.init(componentKey: .textAlignmentAndJustification, preferredSize: .automatic),
		])])
		view.delegate = context.coordinator
		context.coordinator.installToolbar(on: view)
		view.attributedText = RichTextNativeBridge.native(text, fontContext: fontContext)
		context.coordinator.lastPublished = text
		return view
	}
	func updateUIView(_ view: UITextView, context: Context) {
		context.coordinator.text = $text
		guard context.coordinator.lastPublished != text, view.markedTextRange == nil else { return }
		let selection = view.selectedRange
		view.attributedText = RichTextNativeBridge.native(text, fontContext: fontContext)
		view.selectedRange = NSRange(location: min(selection.location, view.textStorage.length), length: 0)
		context.coordinator.lastPublished = text
	}

	@MainActor final class Coordinator: NSObject, UITextViewDelegate {
		var text: Binding<AttributedString>
		var lastPublished: AttributedString?
		init(text: Binding<AttributedString>) { self.text = text }
		func textViewDidChange(_ view: UITextView) {
			guard view.markedTextRange == nil else { return }
			let value = RichTextNativeBridge.value(view.attributedText)
			lastPublished = value
			text.wrappedValue = value
		}
		func textViewDidChangeSelection(_ view: UITextView) {
			view.typingAttributes.removeValue(forKey: RichTextNativeBridge.literalKey)
		}
		func textView(_ view: UITextView, shouldChangeTextIn range: NSRange, replacementText: String) -> Bool {
			RichTextListEditing.shouldChange(view, range: range, replacement: replacementText) {
				self.edit(view) { RichTextListEditing.apply(.outdent, to: view) }
			}
		}
		private func restore(_ view: UITextView, value: NSAttributedString, selection: NSRange, typing: [NSAttributedString.Key: Any]) {
			edit(view) {
				view.textStorage.setAttributedString(value)
				view.selectedRange = selection
				view.typingAttributes = typing
			}
		}
		private func edit(_ view: UITextView, change: () -> Void) {
			let old = NSAttributedString(attributedString: view.textStorage)
			let selection = view.selectedRange, typing = view.typingAttributes
			change()
			view.undoManager?.registerUndo(withTarget: self) { target in
				target.restore(view, value: old, selection: selection, typing: typing)
			}
			if !old.isEqual(to: view.textStorage) { textViewDidChange(view) }
		}
		private func inline(_ view: UITextView, key: NSAttributedString.Key, value: Any?) {
			edit(view) {
				if let value { view.typingAttributes[key] = value } else { view.typingAttributes.removeValue(forKey: key) }
				if view.selectedRange.length > 0 {
					if let value { view.textStorage.addAttribute(key, value: value, range: view.selectedRange) }
					else { view.textStorage.removeAttribute(key, range: view.selectedRange) }
				}
			}
		}
		func installToolbar(on view: UITextView) {
			let bar = UIToolbar()
			func action(_ title: String, _ icon: String, _ perform: @escaping @MainActor (UITextView) -> Void) -> UIAction {
				UIAction(title: String(localized: String.LocalizationValue(title)), image: UIImage(systemName: icon)) { [weak view] _ in
					if let view { perform(view) }
				}
			}
			func item(_ title: String, _ icon: String, actions: [UIAction]) -> UIBarButtonItem {
				let title = String(localized: String.LocalizationValue(title))
				let item = UIBarButtonItem(title: title, image: UIImage(systemName: icon), menu: UIMenu(children: actions))
				item.accessibilityLabel = title
				return item
			}
			let list = item("Lists", "list.bullet", actions: [
				action("Bulleted list", "list.bullet") { view in self.edit(view) { RichTextListEditing.apply(.toggle(ordered: false), to: view) } },
				action("Numbered list", "list.number") { view in self.edit(view) { RichTextListEditing.apply(.toggle(ordered: true), to: view) } },
				action("Indent list item", "increase.indent") { view in self.edit(view) { RichTextListEditing.apply(.indent, to: view) } },
				action("Outdent list item", "decrease.indent") { view in self.edit(view) { RichTextListEditing.apply(.outdent, to: view) } },
			])
			let palette: [(String, UInt32?)] = [("Default", nil), ("Red", 0xdc2626), ("Orange", 0xea580c), ("Green", 0x16a34a), ("Blue", 0x2563eb), ("Purple", 0x7c3aed), ("Grey", 0x6b7280)]
			let colors = item("Text colour", "paintpalette", actions: palette.map { name, rgb in
				action(name, "circle.fill") { view in
					let color = rgb.map { UIColor(red: CGFloat(($0 >> 16) & 255) / 255, green: CGFloat(($0 >> 8) & 255) / 255, blue: CGFloat($0 & 255) / 255, alpha: 1) }
					self.inline(view, key: .foregroundColor, value: color)
				}
			})
			let alignments: [(String, String, NSTextAlignment)] = [("Align left", "text.alignleft", .left), ("Align centre", "text.aligncenter", .center), ("Align right", "text.alignright", .right), ("Justify", "text.justify", .justified)]
			let align = item("Text alignment", "text.alignleft", actions: alignments.map { title, icon, alignment in
				action(title, icon) { view in
					self.edit(view) {
						let range = (view.text as NSString).paragraphRange(for: view.selectedRange)
						var location = range.location
						while location < NSMaxRange(range) {
							let paragraph = (view.text as NSString).paragraphRange(for: NSRange(location: location, length: 0))
							let style = RichTextListEditing.style(in: view, at: location)
							style.alignment = alignment
							view.textStorage.addAttribute(.paragraphStyle, value: style, range: paragraph)
							location = NSMaxRange(paragraph)
						}
						let style = RichTextListEditing.style(in: view, at: view.selectedRange.location)
						style.alignment = alignment
						view.typingAttributes[.paragraphStyle] = style
					}
				}
			})
			let highlight = UIBarButtonItem(title: String(localized: "Highlight"), image: UIImage(systemName: "highlighter"), primaryAction: action("Highlight", "highlighter") { view in
				self.inline(view, key: .backgroundColor, value: view.typingAttributes[.backgroundColor] == nil ? UIColor.yellow : nil)
			})
			let format = item("Formatting", "textformat", actions: [
				action("Bold", "bold") { view in view.toggleBoldface(nil) },
				action("Italic", "italic") { view in view.toggleItalics(nil) },
				action("Underline", "underline") { view in view.toggleUnderline(nil) },
			])
			bar.items = [format, list, colors, highlight, align, .flexibleSpace(), UIBarButtonItem(systemItem: .done, primaryAction: UIAction { [weak view] _ in view?.resignFirstResponder() })]
			bar.sizeToFit()
			view.inputAccessoryView = bar
		}
	}
}
#endif
