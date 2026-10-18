#if canImport(UIKit)
import SwiftUI
import Testing
import UIKit
@testable import ReactiveResumeKit

@MainActor @Suite(.enabled(if: Bundle.main.bundleURL.pathExtension == "app", "UIKit requires an application host, not the unhosted SPM runner.")) struct RichTextUIKitTests {
	private func editor(_ html: String) throws -> (UITextView, NativeRichTextEditor.Coordinator) {
		let field = try RichTextHTML.load(html)
		#expect(field.isEditable)
		let view = ResumeTextView(usingTextLayoutManager: true)
		(view.textLayoutManager?.textContentManager as? NSTextContentStorage)?.includesTextListMarkers = false
		view.attributedText = RichTextNativeBridge.native(field.text, fontContext: EnvironmentValues().fontResolutionContext)
		let coordinator = NativeRichTextEditor.Coordinator(text: .constant(field.text))
		view.delegate = coordinator
		return (view, coordinator)
	}
	private func html(_ view: UITextView) throws -> String {
		try RichTextHTML.toHTML(RichTextNativeBridge.value(view.attributedText), fontContext: EnvironmentValues().fontResolutionContext)
	}

	@Test func nativeReturnBackspaceIndentAndOutdent() throws {
		let (view, coordinator) = try editor("<ol start=\"3\"><li>One</li><li>Two</li></ol>")
		// Caret before the terminal separator: a real UIKit insert creates the next item.
		view.selectedRange = NSRange(location: 3, length: 0)
		view.insertText("\n")
		view.insertText("New")
		#expect(try html(view) == "<ol start=\"3\"><li>One</li><li>New</li><li>Two</li></ol>")
		view.selectedRange = NSRange(location: 4, length: 0)
		RichTextListEditing.apply(.indent, to: view)
		#expect(RichTextListEditing.style(in: view, at: 4).textLists.count == 2)
		view.deleteBackward()
		#expect(RichTextListEditing.style(in: view, at: 4).textLists.count == 1)
		#expect(view.text.contains("New"))
		view.deleteBackward()
		#expect(RichTextListEditing.style(in: view, at: 4).textLists.isEmpty)
		#expect(view.text.contains("New"))
		withExtendedLifetime(coordinator) {}
	}

	@Test func emptyReturnEndsListAndToggleUsesNativeMarkers() throws {
		let (view, coordinator) = try editor("<ul><li>One</li><li></li></ul>")
		view.selectedRange = NSRange(location: 4, length: 0)
		view.insertText("\n")
		#expect(RichTextListEditing.style(in: view, at: 4).textLists.isEmpty)
		view.insertText("After")
		#expect(try html(view) == "<ul><li>One</li></ul><p>After</p>")
		RichTextListEditing.apply(.toggle(ordered: false), to: view)
		#expect(!view.text.contains("•"))
		#expect(RichTextListEditing.style(in: view, at: 4).textLists.count == 1)
		RichTextListEditing.apply(.toggle(ordered: false), to: view)
		#expect(RichTextListEditing.style(in: view, at: 4).textLists.isEmpty)
		withExtendedLifetime(coordinator) {}
	}

	@Test func nativeBridgeRetainsStylesAndLiteralWhitespace() throws {
		let source = "<ol start=\"5\"><li><p data-resume-whitespace=\"preserve\" style=\"text-align: justify\"><span style=\"color: #dc2626\"> A\tB\nC </span></p></li></ol>"
		let (view, coordinator) = try editor(source)
		#expect(try html(view) == source)
		withExtendedLifetime(coordinator) {}
	}
}
#endif
