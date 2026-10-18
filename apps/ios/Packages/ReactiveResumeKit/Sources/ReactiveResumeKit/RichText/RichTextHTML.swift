import Foundation
import SwiftSoup
import SwiftUI

/// A field is either editable, or retained byte-for-byte with actionable reasons.
public struct RichTextField: Sendable {
	public let originalHTML: String
	public let reasons: [String]
	public var text: AttributedString
	private let baseline: AttributedString
	public var isEditable: Bool { reasons.isEmpty }

	init(originalHTML: String, reasons: [String], text: AttributedString) {
		self.originalHTML = originalHTML
		self.reasons = reasons
		self.text = text
		self.baseline = text
	}

	/// Never normalizes an untouched field, including unsupported markup.
	public func htmlForSave(fontContext: Font.Context) throws -> String {
		guard isEditable, text != baseline else { return originalHTML }
		return try RichTextHTML.toHTML(text, fontContext: fontContext)
	}
}

/// Paragraph kind is semantic metadata; actual inline formatting uses system attributes.
public enum RichTextBlockAttribute: AttributedStringKey {
	public typealias Value = String
	public static let name = "me.rxresu.richtext.block"
}

public enum RichTextHTMLError: Error, Equatable {
	case unsupported(String)
}

/// Pure conversion, no WebKit, NSAttributedString importer, or main-actor requirement.
/// Run load/export on a worker task for large fields. Pass the editor's fontResolutionContext
/// to export so system TextEditor's font changes (including removing bold) are honored.
public enum RichTextHTML {
	private static let blocks: Set<String> = ["p", "h1", "h2", "h3", "h4", "h5", "h6"]
	private static let inline: Set<String> = ["strong", "b", "em", "i", "u", "s", "strike", "code", "a", "br"]
	private static let schemes: Set<String> = ["http", "https", "ftp", "ftps", "mailto", "tel", "callto", "sms", "cid", "xmpp"]

	public static func load(_ html: String) throws -> RichTextField {
		let body = try SwiftSoup.parseBodyFragment(html).body()!
		var reasons: Set<String> = []
		func validateNodes(_ node: Node) {
			if !(node is Element) && !(node is TextNode) { reasons.insert("Unsupported HTML comment or node") }
			for child in node.getChildNodes() { validateNodes(child) }
		}
		validateNodes(body)
		let rootNodes = body.getChildNodes()
		if rootNodes.contains(where: { ($0 as? Element).map { blocks.contains($0.tagName()) } ?? false }) {
			for node in rootNodes {
				if let element = node as? Element, !blocks.contains(element.tagName()) { reasons.insert("Inline content between blocks") }
				if let text = node as? TextNode, !text.getWholeText().trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { reasons.insert("Text between blocks") }
			}
		}
		for element in try body.getAllElements().array() where element !== body {
			let tag = element.tagName()
			if !blocks.contains(tag) && !inline.contains(tag) { reasons.insert("Unsupported <\(tag)> formatting") }
			for attribute in element.getAttributes()!.asList() {
				let key = attribute.getKey()
				let value = attribute.getValue()
				let allowed = (blocks.contains(tag) && key == "data-resume-whitespace" && value == "preserve")
					|| tag == "a" && (key == "href"
					|| (key == "target" && value == "_blank")
					|| (key == "rel" && Set(value.split(separator: " ").map(String.init)) == ["noopener", "noreferrer", "nofollow"])
					|| (key == "class" && value.isEmpty))
				if !allowed { reasons.insert("Unsupported \(key) on <\(tag)>") }
			}
			if blocks.contains(tag), literalWhitespace(plainText(element)) { reasons.insert("Literal whitespace on <\(tag)>") }
			if tag == "a", !safeLink(try element.attr("href")) { reasons.insert("Unsupported link address") }
			if blocks.contains(tag), element.parent() !== body { reasons.insert("Nested <\(tag)> block") }
		}
		if !reasons.isEmpty { return RichTextField(originalHTML: html, reasons: reasons.sorted(), text: AttributedString()) }
		var output = AttributedString()
		for node in body.getChildNodes() {
			if let block = node as? Element, blocks.contains(block.tagName()) {
				var part = try attributed(block, attributes: AttributeContainer())
				part.append(AttributedString("\n"))
				part[RichTextBlockAttribute.self] = block.tagName()
				output.append(part)
			} else if let text = node as? TextNode, text.getWholeText().trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
				continue
			} else {
				// Plain text fragments are valid input; inline fragments form a paragraph.
				output.append(try attributed(node, attributes: AttributeContainer()))
			}
		}
		return RichTextField(originalHTML: html, reasons: [], text: output)
	}

	public static func toHTML(_ text: AttributedString, fontContext: Font.Context) throws -> String {
		var result = "", content = "", plain = "", block = "p", started = false
		for run in text.runs {
			let candidate = run[RichTextBlockAttribute.self] ?? "p"
			guard blocks.contains(candidate) else { throw RichTextHTMLError.unsupported("Block \(candidate)") }
			let resolved = run.font?.resolve(in: fontContext)
			var marks: [String] = []
			if resolved?.isBold == true || (resolved == nil && run.inlinePresentationIntent?.contains(.stronglyEmphasized) == true) { marks.append("strong") }
			if resolved?.isItalic == true || (resolved == nil && run.inlinePresentationIntent?.contains(.emphasized) == true) { marks.append("em") }
			if run.underlineStyle != nil { marks.append("u") }
			if run.strikethroughStyle != nil { marks.append("s") }
			if run.inlinePresentationIntent?.contains(.code) == true { marks.append("code") }
			var opening = marks.map { "<\($0)>" }.joined()
			var closing = marks.reversed().map { "</\($0)>" }.joined()
			if let link = run.link {
				guard safeLink(link.absoluteString) else { throw RichTextHTMLError.unsupported("Link address") }
				opening = "<a href=\"\(escape(link.absoluteString))\" rel=\"noopener noreferrer nofollow\" target=\"_blank\">" + opening
				closing += "</a>"
			}
			// Never silently serialize formatting added outside this converter's contract.
			if run.foregroundColor != nil || run.backgroundColor != nil || run.alignment != nil {
				throw RichTextHTMLError.unsupported("Color, highlight or alignment")
			}
			let pieces = String(text[run.range].characters).components(separatedBy: "\n")
			for (index, piece) in pieces.enumerated() {
				if !started { block = candidate; started = true }
				if !piece.isEmpty {
					plain += piece
					content += opening + escape(piece).replacingOccurrences(of: "\u{2028}", with: "<br>") + closing
				}
				if index < pieces.count - 1 {
					let preserve = literalWhitespace(plain) ? " data-resume-whitespace=\"preserve\"" : ""
					result += "<\(block)\(preserve)>\(content)</\(block)>"
					content = ""; plain = ""; started = false
				}
			}
		}
		if !content.isEmpty {
			let preserve = literalWhitespace(plain) ? " data-resume-whitespace=\"preserve\"" : ""
			result += "<\(block)\(preserve)>\(content)</\(block)>"
		}
		return result == "<p></p>" ? "" : result
	}

	private static func attributed(_ node: Node, attributes: AttributeContainer) throws -> AttributedString {
		if let text = node as? TextNode { return AttributedString(text.getWholeText(), attributes: attributes) }
		guard let element = node as? Element else { return AttributedString() }
		let tag = element.tagName()
		if tag == "br" { return AttributedString("\u{2028}", attributes: attributes) }
		var next = attributes
		var intent = next.inlinePresentationIntent ?? []
		if ["strong", "b"].contains(tag) { intent.insert(.stronglyEmphasized) }
		if ["em", "i"].contains(tag) { intent.insert(.emphasized) }
		if tag == "code" { intent.insert(.code) }
		next.inlinePresentationIntent = intent
		if blocks.contains(tag) { next[RichTextBlockAttribute.self] = tag }
		let block = next[RichTextBlockAttribute.self] ?? "p"
		var font: Font = switch block {
		case "h1": .largeTitle.weight(.regular)
		case "h2": .title.weight(.regular)
		case "h3": .title2.weight(.regular)
		case "h4": .title3.weight(.regular)
		case "h5": .headline.weight(.regular)
		case "h6": .subheadline.weight(.regular)
		default: .body
		}
		if intent.contains(.stronglyEmphasized) { font = font.bold() }
		if intent.contains(.emphasized) { font = font.italic() }
		if intent.contains(.code) { font = font.monospaced() }
		next.font = font
		if tag == "u" { next.underlineStyle = .single }
		if ["s", "strike"].contains(tag) { next.strikethroughStyle = .single }
		if tag == "a" { next.link = URL(string: try element.attr("href")) }
		var result = AttributedString()
		for child in element.getChildNodes() { result.append(try attributed(child, attributes: next)) }
		return result
	}

	private static func plainText(_ node: Node) -> String {
		if let text = node as? TextNode { return text.getWholeText() }
		if let element = node as? Element, element.tagName() == "br" { return "\u{2028}" }
		return node.getChildNodes().map(plainText).joined()
	}

	private static func literalWhitespace(_ text: String) -> Bool {
		text.contains("\t") || text.contains("\r") || text.contains("\n") || text.contains("  ")
			|| text.hasPrefix(" ") || text.hasSuffix(" ") || text.contains("\u{2028} ") || text.contains(" \u{2028}")
	}

	private static func safeLink(_ href: String) -> Bool {
		guard !href.isEmpty, !href.unicodeScalars.contains(where: { CharacterSet.whitespacesAndNewlines.contains($0) || $0.value < 32 || $0.value == 127 || [0x200B, 0x200C, 0x200D, 0x2060, 0xFEFF].contains($0.value) }) else { return false }
		guard let url = URL(string: href) else { return false }
		return url.scheme.map { schemes.contains($0.lowercased()) } ?? true
	}

	private static func escape(_ text: String) -> String {
		text.replacingOccurrences(of: "&", with: "&amp;")
			.replacingOccurrences(of: "<", with: "&lt;")
			.replacingOccurrences(of: ">", with: "&gt;")
			.replacingOccurrences(of: "\"", with: "&quot;")
			.replacingOccurrences(of: "\u{00a0}", with: "&nbsp;")
	}
}
