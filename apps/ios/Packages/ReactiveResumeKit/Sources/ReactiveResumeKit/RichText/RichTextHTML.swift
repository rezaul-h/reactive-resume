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

/// One list container per nesting level. Identity distinguishes adjacent lists.
public struct RichTextList: Codable, Hashable, Sendable {
	public var id: String
	public var ordered: Bool
	public var start: Int
	public init(id: String = UUID().uuidString, ordered: Bool, start: Int = 1) {
		self.id = id; self.ordered = ordered; self.start = start
	}
}

/// Imported link metadata follows the run, and only applies while its address is unchanged.
public struct RichTextLinkMetadata: Codable, Hashable, Sendable {
	public var href: String
	public var attributes: [String: String]
}
public enum RichTextLinkMetadataAttribute: AttributedStringKey {
	public typealias Value = RichTextLinkMetadata
	public static let name = "me.rxresu.richtext.linkMetadata"
}

public enum RichTextAlignmentAttribute: AttributedStringKey {
	public typealias Value = String
	public static let name = "me.rxresu.richtext.alignment"
}

public enum RichTextListsAttribute: AttributedStringKey {
	public typealias Value = [RichTextList]
	public static let name = "me.rxresu.richtext.lists"
}

/// Literal HTML newlines display as soft line breaks, distinct from paragraph separators.
public enum RichTextLiteralAttribute: AttributedStringKey {
	public typealias Value = String
	public static let name = "me.rxresu.richtext.literal"
}

public enum RichTextHTMLError: Error, Equatable {
	case unsupported(String)
}

/// Pure conversion, no WebKit, NSAttributedString importer, or main-actor requirement.
/// Run load/export on a worker task for large fields. Pass the editor's fontResolutionContext
/// to export so system TextEditor's font changes (including removing bold) are honored.
public enum RichTextHTML {
	private static let blocks: Set<String> = ["p", "h1", "h2", "h3", "h4", "h5", "h6"]
	private static let inline: Set<String> = ["strong", "b", "em", "i", "u", "s", "strike", "code", "a", "br", "span", "mark"]
	private static let containers: Set<String> = ["ul", "ol", "li"]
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
		let hasRootBlocks = rootNodes.contains(where: { ($0 as? Element).map { (blocks.contains($0.tagName()) || containers.contains($0.tagName())) } ?? false })
		if hasRootBlocks {
			for node in rootNodes {
				if let element = node as? Element, !blocks.contains(element.tagName()) && !containers.contains(element.tagName()) { reasons.insert("Inline content between blocks") }
				if let text = node as? TextNode, !text.getWholeText().trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { reasons.insert("Text between blocks") }
			}
		}
		for element in try body.getAllElements().array() where element !== body {
			let tag = element.tagName()
			if !blocks.contains(tag) && !inline.contains(tag) && !containers.contains(tag) { reasons.insert("Unsupported <\(tag)> formatting") }
			for attribute in element.getAttributes()!.asList() {
				let key = attribute.getKey()
				let value = attribute.getValue()
				let allowed = (key == "style" && (try? supportedStyles(element)) != nil)
					|| (tag == "ol" && key == "start" && Int(value).map { $0 > 0 && String($0) == value } == true)
					|| (blocks.contains(tag) && key == "data-resume-whitespace" && value == "preserve")
					|| (tag == "mark" && key == "data-color" && parseColor(value) != nil)
					|| (tag == "a" && ["href", "target", "rel", "class", "title"].contains(key))
				if !allowed { reasons.insert("Unsupported \(key) on <\(tag)>") }
			}
			if tag == "mark" || (try? supportedStyles(element)["background-color"]) != nil {
				var ancestor = element.parent()
				while let parent = ancestor, parent !== body {
					if parent.tagName() == "mark" || (try? supportedStyles(parent)["background-color"]) != nil { reasons.insert("Overlapping highlight backgrounds") }
					ancestor = parent.parent()
				}
			}
			if tag == "mark", let data = parseColor(try element.attr("data-color")),
				let background = try? supportedStyles(element)["background-color"], colorHTML(data) != background {
				reasons.insert("Conflicting highlight colours")
			}
			if tag == "a", !safeLink(try element.attr("href")) { reasons.insert("Unsupported link address") }
			if blocks.contains(tag), element.parent() !== body && element.parent()?.tagName() != "li" { reasons.insert("Nested <\(tag)> block") }
			if tag == "li" {
				if !(try element.attr("style")).isEmpty { reasons.insert("List item alignment metadata") }
				let paragraphs = element.children().array().filter { blocks.contains($0.tagName()) }
				if paragraphs.count > 1 || paragraphs.contains(where: { $0.tagName() != "p" }) { reasons.insert("Multiple or heading blocks in list item") }
				let children = element.getChildNodes()
				var seenList = false
				for child in children {
					if let e = child as? Element, ["ul", "ol"].contains(e.tagName()) { seenList = true }
					else if seenList && (!(child is TextNode) || !(child as! TextNode).getWholeText().trimmingCharacters(in: .whitespacesAndNewlines).isEmpty) { reasons.insert("Content after nested list") }
				}
			}
			if tag == "li", !["ul", "ol"].contains(element.parent()?.tagName() ?? "") { reasons.insert("Orphan list item") }
			if ["ul", "ol"].contains(tag) {
				if element.children().isEmpty() || element.children().array().contains(where: { $0.tagName() != "li" }) { reasons.insert("Invalid list child") }
				if element.getChildNodes().contains(where: { ($0 as? TextNode).map { !$0.getWholeText().trimmingCharacters(in: .whitespacesAndNewlines).isEmpty } ?? false }) { reasons.insert("Text outside list item") }
			}
			if blocks.contains(tag), element.children().array().contains(where: { !inline.contains($0.tagName()) }) { reasons.insert("Block inside text paragraph") }
			if tag == "li", element.children().array().contains(where: { $0.tagName() == "p" }) {
				for node in element.getChildNodes() {
					if let e = node as? Element, e.tagName() == "p" || ["ul", "ol"].contains(e.tagName()) { continue }
					if let t = node as? TextNode, t.getWholeText().trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { continue }
					reasons.insert("Mixed paragraph and inline list content")
				}
			}
		}
		if !reasons.isEmpty { return RichTextField(originalHTML: html, reasons: reasons.sorted(), text: AttributedString()) }
		var output = AttributedString()
		func appendBlock(_ node: Element, lists: [RichTextList], item: Element? = nil) throws {
			var attributes = AttributeContainer()
			attributes[RichTextBlockAttribute.self] = node.tagName() == "li" ? "p" : node.tagName()
			attributes[RichTextListsAttribute.self] = lists
			if let alignment = try supportedStyles(item ?? node)["text-align"] { attributes[RichTextAlignmentAttribute.self] = alignment }
			var part = try attributed(node, attributes: attributes)
			part.append(AttributedString("\n", attributes: part.runs.last?.attributes ?? attributes))
			output.append(part)
		}
		func appendList(_ list: Element, path: [RichTextList]) throws {
			let current = RichTextList(ordered: list.tagName() == "ol", start: Int(try list.attr("start")) ?? 1)
			let path = path + [current]
			for item in list.children().array() {
				try appendBlock(item.children().array().first(where: { $0.tagName() == "p" }) ?? item, lists: path, item: item)
				for child in item.children().array() where ["ul", "ol"].contains(child.tagName()) { try appendList(child, path: path) }
			}
		}
		for node in body.getChildNodes() {
			if let element = node as? Element, ["ul", "ol"].contains(element.tagName()) { try appendList(element, path: []) }
			else if let element = node as? Element, blocks.contains(element.tagName()) { try appendBlock(element, lists: []) }
			else if hasRootBlocks, let text = node as? TextNode, text.getWholeText().trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { continue }
			else { output.append(try attributed(node, attributes: AttributeContainer())) }
		}
		return RichTextField(originalHTML: html, reasons: [], text: output)
	}

	public static func toHTML(_ text: AttributedString, fontContext: Font.Context) throws -> String {
		var result = "", content = "", plain = "", block = "p", started = false
		var path: [RichTextList] = [], stack: [RichTextList] = []
		var alignment: String?
		var lastOpening = "", lastClosing = ""
		func flush() {
			var common = 0
			while common < min(stack.count, path.count), stack[common] == path[common] { common += 1 }
			while stack.count > common { result += "</li></\(stack.removeLast().ordered ? "ol" : "ul")>" }
			if common == path.count && common > 0 { result += "</li>" }
			for list in path.dropFirst(common) {
				let tag = list.ordered ? "ol" : "ul"
				result += "<\(tag)\(list.ordered && list.start != 1 ? " start=\"\(list.start)\"" : "")>"
				stack.append(list)
				// A nested list's enclosing <li> remains open.
				if list != path.last { result += "<li>" }
			}
			if !path.isEmpty { result += "<li>" }
			let preserve = literalWhitespace(plain) ? " data-resume-whitespace=\"preserve\"" : ""
			let style = alignment.map { " style=\"text-align: \($0)\"" } ?? ""
			if path.isEmpty || !preserve.isEmpty || !style.isEmpty || block != "p" { result += "<\(block)\(preserve)\(style)>\(content)</\(block)>" }
			else { result += content }
			content = ""; plain = ""; started = false; alignment = nil; lastOpening = ""; lastClosing = ""
		}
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
			var styles: [String] = []
			if let foreground = run.foregroundColor { styles.append("color: " + colorHTML(foreground)) }
			if !styles.isEmpty { opening = "<span style=\"\(styles.joined(separator: "; "))\">" + opening; closing += "</span>" }
			// TipTap parses highlight marks from <mark>; background spans lose highlights on web reload.
			if let background = run.backgroundColor { opening = "<mark data-color=\"\(colorHTML(background))\">" + opening; closing += "</mark>" }
			if let link = run.link {
				guard safeLink(link.absoluteString) else { throw RichTextHTMLError.unsupported("Link address") }
				let metadata = run[RichTextLinkMetadataAttribute.self]
				var attributes = metadata?.href == link.absoluteString ? metadata!.attributes : ["rel": "noopener noreferrer nofollow", "target": "_blank"]
				attributes["href"] = link.absoluteString
				let suffix = attributes.keys.sorted().map { " \($0)=\"\(escape(attributes[$0]!))\"" }.joined()
				opening = "<a\(suffix)>" + opening
				closing += "</a>"
			}
			let source = String(text[run.range].characters)
			let pieces = source.components(separatedBy: "\n")
			for (index, piece) in pieces.enumerated() {
				if piece.isEmpty && index == pieces.count - 1 { continue }
				if !started { block = candidate; path = run[RichTextListsAttribute.self] ?? []; alignment = run[RichTextAlignmentAttribute.self] ?? alignmentHTML(run.alignment); started = true }
				if !piece.isEmpty {
					let literal = run[RichTextLiteralAttribute.self]
					let value = literal == nil ? piece : piece.replacingOccurrences(of: "\u{2028}", with: literal!)
					plain += value
					let escaped = literal == nil ? escape(value).replacingOccurrences(of: "\u{2028}", with: "<br>") : escape(value)
					if opening == lastOpening && closing == lastClosing && !closing.isEmpty && content.hasSuffix(closing) {
						content.removeLast(closing.count); content += escaped + closing
					} else { content += opening + escaped + closing }
					lastOpening = opening; lastClosing = closing
				}
				if index < pieces.count - 1 { flush() }
			}
		}
		if started && !content.isEmpty { flush() }
		while !stack.isEmpty { result += "</li></\(stack.removeLast().ordered ? "ol" : "ul")>" }
		return result == "<p></p>" ? "" : result
	}

	private static func attributed(_ node: Node, attributes: AttributeContainer) throws -> AttributedString {
		if let text = node as? TextNode {
			var result = AttributedString()
			for scalar in text.getWholeText().unicodeScalars {
				var next = attributes
				let value = String(scalar)
				if value == "\n" || value == "\r" || value == "\u{2028}" { next[RichTextLiteralAttribute.self] = value }
				result.append(AttributedString(value == "\n" || value == "\r" ? "\u{2028}" : value, attributes: next))
			}
			return result
		}
		guard let element = node as? Element else { return AttributedString() }
		let tag = element.tagName()
		if ["ul", "ol"].contains(tag) { return AttributedString() }
		if tag == "br" { return AttributedString("\u{2028}", attributes: attributes) }
		var next = attributes
		let css = try supportedStyles(element)
		if let value = css["color"] { next.foregroundColor = parseColor(value) }
		if let value = css["background-color"] { next.backgroundColor = parseColor(value) }
		if tag == "mark" { next.backgroundColor = parseColor(try element.attr("data-color")) ?? css["background-color"].flatMap(parseColor) ?? parseColor("#ffff00") }
		if let value = css["text-align"] { next[RichTextAlignmentAttribute.self] = value }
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
		if tag == "a" {
			let href = try element.attr("href")
			next.link = URL(string: href)
			var metadata: [String: String] = [:]
			for attribute in element.getAttributes()!.asList() where attribute.getKey() != "href" { metadata[attribute.getKey()] = attribute.getValue() }
			// Missing default metadata is canonically added, as in the web editor.
			if metadata["rel"] == nil { metadata["rel"] = "noopener noreferrer nofollow" }
			if metadata["target"] == nil { metadata["target"] = "_blank" }
			next[RichTextLinkMetadataAttribute.self] = RichTextLinkMetadata(href: href, attributes: metadata)
		}
		var result = AttributedString()
		for child in element.getChildNodes() { result.append(try attributed(child, attributes: next)) }
		return result
	}

	private static func supportedStyles(_ element: Element) throws -> [String: String] {
		var result: [String: String] = [:]
		for declaration in try element.attr("style").split(separator: ";") {
			let parts = declaration.split(separator: ":", maxSplits: 1).map { $0.trimmingCharacters(in: .whitespaces).lowercased() }
			guard parts.count == 2, result[parts[0]] == nil else { throw RichTextHTMLError.unsupported("CSS declaration") }
			let property = parts[0], value = parts[1]
			if property == "text-align", blocks.contains(element.tagName()) || element.tagName() == "li", ["left", "center", "right", "justify"].contains(value) { result[property] = value }
			else if element.tagName() == "mark", property == "color", value == "inherit" { continue }
			else if ["span", "mark"].contains(element.tagName()), ["color", "background-color"].contains(property), let color = parseColor(value) { result[property] = colorHTML(color) }
			else { throw RichTextHTMLError.unsupported("CSS \(property)") }
		}
		return result
	}

	/// Fixed CSS colours only. Context-dependent CSS (var/currentColor/color-mix) stays guarded.
	private static func parseColor(_ value: String) -> Color? {
		let raw = value.lowercased().trimmingCharacters(in: .whitespaces)
		let value = raw == "transparent" ? "#00000000" : CSSNamedColors.hex[raw] ?? raw
		var channels: [Double] = []
		if value.hasPrefix("#") {
			var hex = String(value.dropFirst())
			if hex.count == 3 || hex.count == 4 { hex = hex.map { "\($0)\($0)" }.joined() }
			guard hex.count == 6 || hex.count == 8, hex.allSatisfy({ $0.isHexDigit }) else { return nil }
			let chars = Array(hex)
			channels = stride(from: 0, to: chars.count, by: 2).map { Double(UInt8(String(chars[$0...($0 + 1)]), radix: 16)!) / 255 }
		} else if (value.hasPrefix("rgb(") || value.hasPrefix("rgba(")), value.hasSuffix(")") {
			let args = value.dropFirst(value.hasPrefix("rgba") ? 5 : 4).dropLast().split(separator: ",", omittingEmptySubsequences: false)
			guard args.count == 3 || args.count == 4 else { return nil }
			for (index, arg) in args.enumerated() {
				let part = arg.trimmingCharacters(in: .whitespaces)
				let percent = part.hasSuffix("%")
				guard let number = Double(percent ? String(part.dropLast()) : part), number.isFinite else { return nil }
				let channel = number / (percent ? 100 : index == 3 ? 1 : 255)
				guard (0...1).contains(channel) else { return nil }
				channels.append(channel)
			}
		} else { return nil }
		return Color(.sRGB, red: channels[0], green: channels[1], blue: channels[2], opacity: channels.count == 4 ? channels[3] : 1)
	}

	private static func colorHTML(_ color: Color) -> String {
		let value = color.resolve(in: EnvironmentValues())
		let hex = String(format: "#%02x%02x%02x", Int((value.red * 255).rounded()), Int((value.green * 255).rounded()), Int((value.blue * 255).rounded()))
		if value.opacity < 1 {
			return String(format: "rgba(%d, %d, %d, %.8g)", Int((value.red * 255).rounded()), Int((value.green * 255).rounded()), Int((value.blue * 255).rounded()), Double(value.opacity))
		}
		return hex
	}

	private static func alignmentHTML(_ value: AttributedString.TextAlignment?) -> String? {
		switch value { case .center: "center"; case .right: "right"; case .left: "left"; default: nil }
	}

	private static func literalWhitespace(_ text: String) -> Bool {
		text.unicodeScalars.contains(where: { [9, 10, 13].contains($0.value) }) || text.contains("  ")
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
