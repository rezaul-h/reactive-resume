#if canImport(UIKit)
import SwiftUI
import UIKit

/// Only the view bridge touches UIKit. HTML conversion remains value-based and off-main.
@MainActor enum RichTextNativeBridge {
	static let linkMetadataKey = NSAttributedString.Key(RichTextLinkMetadataAttribute.name)
	static let blockKey = NSAttributedString.Key(RichTextBlockAttribute.name)
	static let literalKey = NSAttributedString.Key(RichTextLiteralAttribute.name)
	static let codeKey = NSAttributedString.Key("me.rxresu.richtext.code")

	static func native(_ text: AttributedString, fontContext: Font.Context) -> NSAttributedString {
		let result = NSMutableAttributedString()
		var lists: [String: NSTextList] = [:]
		for run in text.runs {
			let block = run[RichTextBlockAttribute.self] ?? "p"
			let resolved = run.font?.resolve(in: fontContext)
			let intent = run.inlinePresentationIntent ?? []
			let style: UIFont.TextStyle = switch block {
			case "h1": .largeTitle
			case "h2": .title1
			case "h3": .title2
			case "h4": .title3
			case "h5": .headline
			case "h6": .subheadline
			default: .body
			}
			var font = UIFont.systemFont(ofSize: UIFont.preferredFont(forTextStyle: style).pointSize, weight: .regular)
			var traits: UIFontDescriptor.SymbolicTraits = []
			if resolved?.isBold ?? intent.contains(.stronglyEmphasized) { traits.insert(.traitBold) }
			if resolved?.isItalic ?? intent.contains(.emphasized) { traits.insert(.traitItalic) }
			if intent.contains(.code) { traits.insert(.traitMonoSpace) }
			if let descriptor = font.fontDescriptor.withSymbolicTraits(traits) { font = UIFont(descriptor: descriptor, size: 0) }
			let paragraph = NSMutableParagraphStyle()
			paragraph.textLists = (run[RichTextListsAttribute.self] ?? []).map { list in
				if let cached = lists[list.id] { return cached }
				let native = NSTextList(markerFormat: list.ordered ? .decimal : .disc, options: [], startingItemNumber: list.start)
				lists[list.id] = native
				return native
			}
			paragraph.alignment = switch run[RichTextAlignmentAttribute.self] {
			case "left": .left
			case "center": .center
			case "right": .right
			case "justify": .justified
			default: .natural
			}
			var attributes: [NSAttributedString.Key: Any] = [.font: font, .foregroundColor: UIColor.label, .paragraphStyle: paragraph, blockKey: block]
			if let literal = run[RichTextLiteralAttribute.self] { attributes[literalKey] = literal }
			if intent.contains(.code) { attributes[codeKey] = true }
			if run.underlineStyle != nil { attributes[.underlineStyle] = NSUnderlineStyle.single.rawValue }
			if run.strikethroughStyle != nil { attributes[.strikethroughStyle] = NSUnderlineStyle.single.rawValue }
			if let color = run.foregroundColor { attributes[.foregroundColor] = UIColor(color) }
			if let color = run.backgroundColor { attributes[.backgroundColor] = UIColor(color) }
			if let link = run.link { attributes[.link] = link }
			if let metadata = run[RichTextLinkMetadataAttribute.self], let encoded = try? JSONEncoder().encode(metadata) { attributes[linkMetadataKey] = encoded }
			result.append(NSAttributedString(string: String(text[run.range].characters), attributes: attributes))
		}
		return result
	}

	static func value(_ text: NSAttributedString) -> AttributedString {
		var result = AttributedString()
		var lists: [ObjectIdentifier: RichTextList] = [:]
		text.enumerateAttributes(in: NSRange(location: 0, length: text.length)) { attributes, range, _ in
			var next = AttributeContainer()
			if let encoded = attributes[linkMetadataKey] as? Data { next[RichTextLinkMetadataAttribute.self] = try? JSONDecoder().decode(RichTextLinkMetadata.self, from: encoded) }
			next[RichTextBlockAttribute.self] = attributes[blockKey] as? String ?? "p"
			next[RichTextLiteralAttribute.self] = attributes[literalKey] as? String
			var intent: InlinePresentationIntent = []
			var font = Font.body
			if let native = attributes[.font] as? UIFont {
				font = Font(native)
				if native.fontDescriptor.symbolicTraits.contains(.traitBold) { intent.insert(.stronglyEmphasized) }
				if native.fontDescriptor.symbolicTraits.contains(.traitItalic) { intent.insert(.emphasized) }
			}
			next.font = font
			if attributes[codeKey] as? Bool == true { intent.insert(.code) }
			next.inlinePresentationIntent = intent
			if (attributes[.underlineStyle] as? Int ?? 0) != 0 { next.underlineStyle = .single }
			if (attributes[.strikethroughStyle] as? Int ?? 0) != 0 { next.strikethroughStyle = .single }
			if let color = attributes[.foregroundColor] as? UIColor, color != .label { next.foregroundColor = Color(uiColor: color) }
			if let color = attributes[.backgroundColor] as? UIColor { next.backgroundColor = Color(uiColor: color) }
			if let link = attributes[.link] as? URL { next.link = link }
			if let link = attributes[.link] as? String { next.link = URL(string: link) }
			if let paragraph = attributes[.paragraphStyle] as? NSParagraphStyle {
				next[RichTextListsAttribute.self] = paragraph.textLists.map { native in
					let key = ObjectIdentifier(native)
					if let cached = lists[key] { return cached }
					let list = RichTextList(ordered: native.markerFormat == .decimal, start: native.startingItemNumber)
					lists[key] = list
					return list
				}
				next[RichTextAlignmentAttribute.self] = switch paragraph.alignment {
				case .left: "left"
				case .center: "center"
				case .right: "right"
				case .justified: "justify"
				default: nil
				}
			}
			result.append(AttributedString(text.attributedSubstring(from: range).string, attributes: next))
		}
		return result
	}
}
#endif
