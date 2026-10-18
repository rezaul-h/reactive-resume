import Foundation

/// The live checks' report (`ats.lint`, the web's `lintResumeForAts`).
public struct AtsReport: Sendable, Equatable {
	public let findings: [AtsFinding]
	public let ignored: [AtsFinding]
	public let totalRules: Int
	public let passedRules: Int
	public let score: Int
	/// Category → (total, passed), for the rows under the issues.
	public let categories: [String: (total: Int, passed: Int)]

	/// The web's category order.
	public static let categoryOrder = ["contact", "dates", "layout", "headings", "writing"]

	public init(_ value: JSONValue) {
		findings = value["findings"]?.array?.compactMap(AtsFinding.init) ?? []
		ignored = value["ignored"]?.array?.compactMap(AtsFinding.init) ?? []
		totalRules = Int(value["totalRules"]?.number ?? 0)
		passedRules = Int(value["passedRules"]?.number ?? 0)
		score = Int(value["score"]?.number ?? 0)
		var categories: [String: (Int, Int)] = [:]
		if case let .object(object)? = value["categories"] {
			for (key, score) in object { categories[key] = (Int(score["total"]?.number ?? 0), Int(score["passed"]?.number ?? 0)) }
		}
		self.categories = categories
	}

	public static func == (lhs: AtsReport, rhs: AtsReport) -> Bool {
		lhs.findings == rhs.findings && lhs.ignored == rhs.ignored && lhs.score == rhs.score
	}
}

public struct AtsFinding: Sendable, Hashable, Identifiable {
	public let code: String
	public let severity: String
	/// JSON pointer with array indexes (`/sections/experience/items/0/period`).
	public let pointer: String
	/// Stable across edits; ignored findings are stored by it.
	public let key: String
	public let params: [String: JSONValue]

	public var id: String { key }

	init?(_ value: JSONValue) {
		guard let code = value["code"]?.string, let pointer = value["pointer"]?.string, let key = value["key"]?.string else { return nil }
		self.code = code
		severity = value["severity"]?.string ?? "info"
		self.pointer = pointer
		self.key = key
		if case let .object(params)? = value["params"] { self.params = params } else { params = [:] }
	}

	/// A parameter as text ("value", "section", "title"); numbers print without ".0".
	public func text(_ name: String) -> String {
		switch params[name] {
		case let .string(value)?: value
		case let .number(value)?: value.rounded() == value ? String(Int(value)) : String(value)
		default: ""
		}
	}

	public func number(_ name: String) -> Double { params[name]?.number ?? Double(text(name)) ?? 0 }

	/// The web's `atsRuleCategory`.
	public var category: String {
		switch code {
		case "MISSING_NAME", "MISSING_EMAIL", "MALFORMED_EMAIL", "MISSING_PHONE", "MISSING_LOCATION", "MALFORMED_URL", "PICTURE_PRESENT":
			"contact"
		case "EMPTY_PERIOD", "UNPARSEABLE_PERIOD", "UNPARSEABLE_DATE", "REVERSED_PERIOD", "FUTURE_DATED_PERIOD": "dates"
		case "NO_VISIBLE_EXPERIENCE", "NON_STANDARD_SECTION_TITLE": "headings"
		case "MISSING_EXPERIENCE_DESCRIPTION": "writing"
		default: "layout"
		}
	}
}

/// Where an issue lives in the resume, for "edit it in Write" (the web's page-map target).
public enum IssueTarget: Sendable, Hashable {
	/// The header: name, contact details, links, picture.
	case basics
	case section(id: String)
	case item(sectionID: String, itemID: String)
}

/// One Check card's mechanics; the app words it. Mirrors `apps/web/src/features/resume/editor/check/issues.ts`.
public struct CheckIssue: Sendable, Identifiable {
	public let finding: AtsFinding
	/// 1-based, in report order.
	public let number: Int
	/// nil for page-wide settings (font size, margins, columns).
	public let target: IssueTarget?
	/// Fixes in one step on the resume data (with undo); nil means "edit it in Write".
	public let fix: (@Sendable (inout JSONValue) -> Void)?
	/// "Keep" instead of "Ignore": the issue follows from a design choice.
	public let keepLabel: Bool

	public var id: String { finding.key }

	public static func build(_ report: AtsReport, data: JSONValue) -> [CheckIssue] {
		report.findings.enumerated().map { index, finding in
			CheckIssue(
				finding: finding,
				number: index + 1,
				target: target(of: finding, in: data),
				fix: fix(for: finding),
				keepLabel: finding.code == "TWO_COLUMN_LAYOUT"
			)
		}
	}

	static func target(of finding: AtsFinding, in data: JSONValue) -> IssueTarget? {
		let tokens = JSONPointer.tokens(finding.pointer)
		guard let head = tokens.first else { return nil }
		if head == "basics" || head == "picture" { return .basics }
		let section: String? = switch head {
		case "summary": "summary"
		case "sections": tokens.count > 1 ? tokens[1] : nil
		case "customSections": tokens.count > 1 ? Int(tokens[1]).flatMap { data["customSections"]?.array?[safe: $0]?["id"]?.string } : nil
		default: nil
		}
		guard let section else { return nil }
		if let items = tokens.firstIndex(of: "items"), items + 1 < tokens.count,
		   let item = data[pointer: Array(tokens[...(items + 1)])]?["id"]?.string {
			return .item(sectionID: section, itemID: item)
		}
		return .section(id: section)
	}

	static func fix(for finding: AtsFinding) -> (@Sendable (inout JSONValue) -> Void)? {
		let pointer = JSONPointer.tokens(finding.pointer)
		let section = finding.text("section")
		let minimum = finding.number("minimum")
		switch finding.code {
		case "MALFORMED_URL":
			let value = finding.text("value")
			guard value.range(of: "^[a-z][a-z\\d+.-]*:", options: [.regularExpression, .caseInsensitive]) == nil else { return nil }
			return { $0[pointer: pointer] = .string("https://\(value)") }
		case "PICTURE_PRESENT":
			return { $0[path: ["picture", "hidden"]] = .bool(true) }
		case "SECTION_MISSING_FROM_LAYOUT":
			return { data in
				var pages = data[path: ["metadata", "layout", "pages"]]?.array ?? []
				if var first = pages.first {
					first["main"] = .array((first["main"]?.array ?? []) + [.string(section)])
					pages[0] = first
				} else {
					pages = [.object(["fullWidth": .bool(false), "main": .array([.string(section)]), "sidebar": .array([])])]
				}
				data[path: ["metadata", "layout", "pages"]] = .array(pages)
			}
		case "NON_STANDARD_SECTION_TITLE":
			// An empty title prints the section type's name in the resume's language.
			return { $0[pointer: pointer] = .string("") }
		case "MULTI_COLUMN_PROSE_SECTION":
			return { $0[pointer: pointer] = .number(1) }
		case "PROSE_SECTION_IN_SIDEBAR":
			return { data in
				updatePages(&data) { page in
					let sidebar = page["sidebar"]?.array ?? []
					guard sidebar.contains(.string(section)) else { return }
					page["sidebar"] = .array(sidebar.filter { $0 != .string(section) })
					page["main"] = .array((page["main"]?.array ?? []) + [.string(section)])
				}
			}
		case "TWO_COLUMN_LAYOUT":
			// Full-width pages print no sidebar, so its sections move into the main column first.
			return { data in
				updatePages(&data) { page in
					let sidebar = page["sidebar"]?.array ?? []
					guard page["fullWidth"]?.bool != true, !sidebar.isEmpty else { return }
					page["main"] = .array((page["main"]?.array ?? []) + sidebar)
					page["sidebar"] = .array([])
					page["fullWidth"] = .bool(true)
				}
			}
		case "SMALL_BODY_FONT", "TIGHT_LINE_HEIGHT", "TIGHT_PAGE_MARGINS":
			return { $0[pointer: pointer] = .number(minimum) }
		default:
			return nil
		}
	}

	private static func updatePages(_ data: inout JSONValue, _ change: (inout JSONValue) -> Void) {
		let pages = (data[path: ["metadata", "layout", "pages"]]?.array ?? []).map { page in
			var page = page
			change(&page)
			return page
		}
		data[path: ["metadata", "layout", "pages"]] = .array(pages)
	}

	// MARK: The author's Check choices (`metadata.check`)

	/// Sets an issue aside (Ignore / Keep).
	public static func ignore(_ key: String) -> @Sendable (inout JSONValue) -> Void {
		{ data in appendUnique(key, to: "ignored", in: &data) }
	}

	/// "Not true for me": the job match leaves the term out.
	public static func hideTerm(_ term: String) -> @Sendable (inout JSONValue) -> Void {
		{ data in appendUnique(term, to: "hiddenTerms", in: &data) }
	}

	/// "Show them again" for ignored issues or hidden terms.
	public static func clear(_ list: String) -> @Sendable (inout JSONValue) -> Void {
		{ data in
			ensureCheckState(&data)
			data[path: ["metadata", "check", list]] = .array([])
		}
	}

	private static func ensureCheckState(_ data: inout JSONValue) {
		if data[path: ["metadata", "check"]] == nil || data[path: ["metadata", "check"]] == .null {
			data[path: ["metadata", "check"]] = .object(["ignored": .array([]), "hiddenTerms": .array([])])
		}
	}

	private static func appendUnique(_ value: String, to list: String, in data: inout JSONValue) {
		ensureCheckState(&data)
		let current = data[path: ["metadata", "check", list]]?.array ?? []
		if !current.contains(.string(value)) { data[path: ["metadata", "check", list]] = .array(current + [.string(value)]) }
	}
}

/// RFC 6901 pointers over `JSONValue`, with array indexes.
enum JSONPointer {
	static func tokens(_ pointer: String) -> [String] {
		pointer.split(separator: "/", omittingEmptySubsequences: false).dropFirst()
			.map { $0.replacingOccurrences(of: "~1", with: "/").replacingOccurrences(of: "~0", with: "~") }
	}
}

extension JSONValue {
	/// The value at pointer tokens; numeric tokens index arrays.
	subscript(pointer tokens: [String]) -> JSONValue? {
		get {
			tokens.reduce(Optional(self)) { node, token in
				if case let .array(items)? = node { return Int(token).flatMap { items[safe: $0] } }
				return node?[token]
			}
		}
		set {
			guard let first = tokens.first else { if let newValue { self = newValue }; return }
			let rest = Array(tokens.dropFirst())
			if case var .array(items) = self, let index = Int(first), items.indices.contains(index) {
				items[index][pointer: rest] = newValue
				self = .array(items)
			} else if case .object = self {
				var child = self[first] ?? .object([:])
				child[pointer: rest] = newValue
				self[first] = child
			}
		}
	}
}

extension Array {
	subscript(safe index: Int) -> Element? { indices.contains(index) ? self[index] : nil }
}
