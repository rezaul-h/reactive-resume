import Foundation
import SwiftUI

/// Keep paragraph metadata through TextEditor edits. Limit the formatting menu to
/// attributes that this converter can save; unsupported HTML is guarded before mounting.
public struct RichTextAttributes: AttributeScope {
	public let block: RichTextBlockAttribute
	public let font: AttributeScopes.SwiftUIAttributes.FontAttribute
	public let underlineStyle: AttributeScopes.SwiftUIAttributes.UnderlineStyleAttribute
	public let strikethroughStyle: AttributeScopes.SwiftUIAttributes.StrikethroughStyleAttribute
	public let link: AttributeScopes.FoundationAttributes.LinkAttribute
	public let inlinePresentationIntent: AttributeScopes.FoundationAttributes.InlinePresentationIntentAttribute
}

/// System editor only. Parent supplies label, field-level read-only notice and save lifecycle.
public struct RichTextEditor: View {
	@Binding private var text: AttributedString

	public init(text: Binding<AttributedString>) { self._text = text }

	public var body: some View {
		TextEditor(text: $text)
			.attributedTextFormattingDefinition(RichTextAttributes.self)
	}
}
