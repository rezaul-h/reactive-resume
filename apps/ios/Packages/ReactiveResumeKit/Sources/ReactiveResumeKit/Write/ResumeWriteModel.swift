import Foundation

/// Write paths address array members by identity (`@<id>`), never by a captured index.
/// Numeric indices are also accepted for Check's JSON-pointer paths.
public enum ResumeWriteModel {
	public static let types = ["profiles", "experience", "education", "projects", "skills", "languages", "interests", "awards", "certifications", "publications", "volunteer", "references"]
	public static let customTypes = types + ["summary"]
	public static let emptyDates: JSONValue = .object(["start": .null, "end": .null, "present": .bool(false)])

	public static func value(_ data: JSONValue, at path: [String]) -> JSONValue? {
		guard let key = path.first else { return data }
		if let array = data.array {
			guard let index = index(key, in: array) else { return nil }
			return value(array[index], at: Array(path.dropFirst()))
		}
		return data[key].flatMap { value($0, at: Array(path.dropFirst())) }
	}

	/// Missing identity means deleted content. Never recreate a removed item after an async edit finishes.
	public static func set(_ data: inout JSONValue, at path: [String], to value: JSONValue) {
		guard let key = path.first else { data = value; return }
		if var array = data.array {
			guard let index = index(key, in: array) else { return }
			set(&array[index], at: Array(path.dropFirst()), to: value)
			data = .array(array)
		} else {
			guard case .object = data else { return }
			var child = data[key] ?? .object([:])
			set(&child, at: Array(path.dropFirst()), to: value)
			data[key] = child
		}
	}

	private static func index(_ key: String, in array: [JSONValue]) -> Int? {
		if key.hasPrefix("@") { return array.firstIndex { $0["id"]?.string == String(key.dropFirst()) } }
		guard let index = Int(key), array.indices.contains(index) else { return nil }
		return index
	}

	public static func sectionPath(_ id: String) -> [String] {
		if id == "summary" { return ["summary"] }
		if types.contains(id) { return ["sections", id] }
		return ["customSections", "@" + id]
	}

	public static func section(_ data: JSONValue, id: String) -> JSONValue? { value(data, at: sectionPath(id)) }
	public static func type(_ data: JSONValue, id: String) -> String { section(data, id: id)?["type"]?.string ?? id }
	public static func title(_ data: JSONValue, id: String) -> String {
		let title = section(data, id: id)?["title"]?.string ?? ""
		return title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? type(data, id: id).capitalized : title
	}

	public struct Row: Identifiable, Hashable, Sendable {
		public let id: String
		public let page: Int
		public let column: String
	}

	public static func outline(_ data: JSONValue, recentlyAdded: Set<String> = []) -> [Row] {
		let custom = data["customSections"]?.array ?? []
		let candidates = ["summary"] + types + custom.compactMap { $0["id"]?.string }
		func inUse(_ id: String) -> Bool {
			guard let section = section(data, id: id) else { return false }
			if recentlyAdded.contains(id) || section["type"] != nil { return true }
			if id == "summary" {
				let text = (section["content"]?.string ?? "")
					.replacingOccurrences(of: "<[^>]+>", with: "", options: .regularExpression)
					.replacingOccurrences(of: "&nbsp;", with: " ")
				return !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
			}
			return !(section["items"]?.array ?? []).isEmpty
		}
		var rows: [Row] = []
		var placed = Set<String>()
		let pages = data[path: ["metadata", "layout", "pages"]]?.array ?? []
		for (page, settings) in pages.enumerated() {
			for column in ["main", "sidebar"] {
				for id in settings[column]?.array?.compactMap(\.string) ?? [] where placed.insert(id).inserted && inUse(id) {
					rows.append(Row(id: id, page: page, column: column))
				}
			}
		}
		for id in candidates where !placed.contains(id) && inUse(id) {
			rows.append(Row(id: id, page: max(0, pages.count - 1), column: "main"))
		}
		return rows
	}

	public static func createEntry(_ type: String) -> JSONValue {
		var fields: [String: JSONValue] = ["id": .string(UUID().uuidString), "hidden": .bool(false)]
		let textFields: [String: [String]] = [
			"profiles": ["icon", "iconColor", "network", "username"],
			"experience": ["company", "position", "location", "period", "description"],
			"education": ["school", "degree", "area", "grade", "location", "period", "description"],
			"projects": ["name", "period", "description"],
			"skills": ["icon", "iconColor", "name", "proficiency"],
			"languages": ["language", "fluency"], "interests": ["icon", "iconColor", "name"],
			"awards": ["title", "awarder", "date", "description"],
			"certifications": ["title", "issuer", "date", "description"],
			"publications": ["title", "publisher", "date", "description"],
			"volunteer": ["organization", "location", "period", "description"],
			"references": ["name", "position", "phone", "description"],
			"summary": ["content"], "cover-letter": ["recipient", "content"],
		]
		for key in textFields[type] ?? [] { fields[key] = .string("") }
		if ["experience", "education", "projects", "awards", "certifications", "publications", "volunteer"].contains(type) { fields["dates"] = emptyDates }
		if !["skills", "languages", "interests", "summary", "cover-letter"].contains(type) {
			fields["website"] = .object(["url": .string(""), "label": .string(""), "inlineLink": .bool(false)])
		}
		if ["skills", "languages"].contains(type) { fields["level"] = .number(0) }
		if ["skills", "interests"].contains(type) { fields["keywords"] = .array([]) }
		if type == "experience" { fields["roles"] = .array([]) }
		return .object(fields)
	}

	@discardableResult public static func addSection(_ data: inout JSONValue, type: String, custom: Bool, title: String = "") -> String {
		let id = custom ? UUID().uuidString : type
		if custom {
			var sections = data["customSections"]?.array ?? []
			sections.append(.object(["id": .string(id), "type": .string(type), "title": .string(title), "icon": .string(""), "columns": .number(1), "hidden": .bool(false), "showHeading": .bool(true), "keepTogether": .bool(false), "startOnNewPage": .bool(false), "items": .array([createEntry(type)])]))
			data["customSections"] = .array(sections)
		} else {
			set(&data, at: sectionPath(id) + ["hidden"], to: .bool(false))
			if type != "summary" { appendEntry(&data, sectionID: id) }
		}
		ensurePlaced(&data, id: id)
		return id
	}

	@discardableResult public static func appendEntry(_ data: inout JSONValue, sectionID: String) -> String {
		let entry = createEntry(type(data, id: sectionID))
		let path = sectionPath(sectionID) + ["items"]
		var items = value(data, at: path)?.array ?? []
		items.append(entry)
		set(&data, at: path, to: .array(items))
		return entry["id"]!.string!
	}

	public static func duplicate(_ value: JSONValue) -> JSONValue {
		var copy = value
		copy["id"] = .string(UUID().uuidString)
		if let roles = value["roles"]?.array { copy["roles"] = .array(roles.map(duplicate)) }
		return copy
	}

	public static func ensurePlaced(_ data: inout JSONValue, id: String) {
		var pages = data[path: ["metadata", "layout", "pages"]]?.array ?? []
		if pages.contains(where: { page in ["main", "sidebar"].contains { column in (page[column]?.array ?? []).contains(.string(id)) } }) { return }
		if pages.isEmpty { pages = [.object(["fullWidth": .bool(false), "main": .array([]), "sidebar": .array([])])] }
		var main = pages[pages.count - 1]["main"]?.array ?? []
		main.append(.string(id)); pages[pages.count - 1]["main"] = .array(main)
		data[path: ["metadata", "layout", "pages"]] = .array(pages)
	}

	public static func removeFromLayout(_ data: inout JSONValue, id: String) {
		var pages = data[path: ["metadata", "layout", "pages"]]?.array ?? []
		for index in pages.indices {
			for column in ["main", "sidebar"] { pages[index][column] = .array((pages[index][column]?.array ?? []).filter { $0.string != id }) }
		}
		data[path: ["metadata", "layout", "pages"]] = .array(pages)
	}

	/// Move across page/column boundaries without flattening the document's existing layout.
	public static func moveSection(_ data: inout JSONValue, id: String, to target: Row, after: Bool) {
		guard id != target.id else { return }
		removeFromLayout(&data, id: id)
		ensurePlaced(&data, id: target.id)
		var pages = data[path: ["metadata", "layout", "pages"]]?.array ?? []
		guard pages.indices.contains(target.page) else { return }
		var column = pages[target.page][target.column]?.array ?? []
		let index = column.firstIndex(of: .string(target.id)) ?? column.count
		column.insert(.string(id), at: min(column.count, index + (after ? 1 : 0)))
		pages[target.page][target.column] = .array(column)
		data[path: ["metadata", "layout", "pages"]] = .array(pages)
	}
}
