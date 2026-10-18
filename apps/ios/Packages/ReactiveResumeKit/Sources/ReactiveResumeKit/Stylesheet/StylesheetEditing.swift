import Foundation

/// Explicit completion menus for stock editors; compiler owns validation.
public enum StylesheetEditing {
	public static func completionStart(_ text: String, offset: Int) -> Int {
		let units = Array(text.utf16)
		var start = min(max(0, offset), units.count)
		while start > 0, let scalar = UnicodeScalar(units[start - 1]), "-_@#abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789".unicodeScalars.contains(scalar) { start -= 1 }
		return start
	}

	public static func completions(_ text: String, offset: Int) -> [String] {
		let before = String(decoding: text.utf16.prefix(max(0, offset)), as: UTF16.self)
		let start = completionStart(text, offset: offset)
		let prefix = String(decoding: text.utf16.dropFirst(start).prefix(max(0, offset - start)), as: UTF16.self)
		let open = before.lastIndex(of: "{"), close = before.lastIndex(of: "}")
		let labels: [String]
		if prefix.hasPrefix("--resume-") { labels = StylesheetCatalog.variables }
		else if prefix.hasPrefix("@") { labels = ["@media"] }
		else if let open, close == nil || open > close! {
			let declaration = before[before.index(after: max(open, before.lastIndex(of: ";") ?? open))...]
			if let colon = declaration.firstIndex(of: ":") {
				let property = declaration[..<colon].trimmingCharacters(in: .whitespacesAndNewlines)
				labels = (StylesheetCatalog.properties[property] ?? []) + StylesheetCatalog.variables.map { "var(\($0))" }
			} else { labels = StylesheetCatalog.properties.keys.sorted().map { "\($0): " } }
		} else { labels = StylesheetCatalog.selectors }
		return labels.filter { prefix.isEmpty || $0.hasPrefix(prefix) }
	}

	public static func selector(kind: String, id: String) -> String {
		let value = id.unicodeScalars.map { scalar -> String in
			switch scalar.value {
			case 0: "\u{fffd}"
			case 1...31, 127: "\\" + String(scalar.value, radix: 16) + " "
			case 34: "\\\""
			case 92: "\\\\"
			default: String(scalar)
			}
		}.joined()
		return "\(kind)[id=\"\(value)\"]"
	}

	/// Whitespace-only prettifier: retains token spelling, order, strings and comments.
	/// Caller validates with stylesheet.compile first. Incomplete lexical input returns nil.
	public static func format(_ source: String) -> String? {
		let chars = Array(source)
		var out = "", quote: Character?, comment = false, escaped = false
		var depth = 0, parens = 0, brackets = 0, indent = false, index = 0
		while index < chars.count {
			let c = chars[index], next: Character? = index + 1 < chars.count ? chars[index + 1] : nil
			if comment {
				out.append(c)
				if c == "*", next == "/" { out.append("/"); index += 1; comment = false }
			} else if escaped { out.append(c); escaped = false }
			else if c == "\\" { out.append(c); escaped = true }
			else if let current = quote { out.append(c); if c == current { quote = nil } }
			else {
				if indent && c.isWhitespace { index += 1; continue }
				if indent { out += String(repeating: "\t", count: max(0, depth - (c == "}" ? 1 : 0))); indent = false }
				if c == "\"" || c == "'" { quote = c; out.append(c) }
				else if c == "/", next == "*" { comment = true; out += "/*"; index += 1 }
				else if c == "(" { parens += 1; out.append(c) }
				else if c == ")" { parens -= 1; out.append(c) }
				else if c == "[" { brackets += 1; out.append(c) }
				else if c == "]" { brackets -= 1; out.append(c) }
				else if parens == 0 && brackets == 0 && (c == "{" || c == ";" || c == "}") {
					if c == "}" {
						depth -= 1
						if !out.hasSuffix("\n") && !out.hasSuffix("\t") { out += "\n" + String(repeating: "\t", count: max(0, depth)) }
					}
					out.append(c); out.append("\n"); indent = true
					if c == "{" { depth += 1 }
				} else { out.append(c) }
			}
			guard depth >= 0, parens >= 0, brackets >= 0 else { return nil }
			index += 1
		}
		return quote == nil && !comment && !escaped && depth == 0 && parens == 0 && brackets == 0 ? out : nil
	}
}
