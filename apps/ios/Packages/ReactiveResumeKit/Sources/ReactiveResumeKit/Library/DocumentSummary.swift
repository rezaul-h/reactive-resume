import Foundation

/// One resume or cover letter in the library, as `GET /documents` lists it.
public struct DocumentSummary: Identifiable, Hashable, Sendable {
	public enum Kind: String, Hashable, Sendable, CaseIterable {
		case resume, letter
	}

	public struct Application: Hashable, Sendable {
		public let id: String
		public let company: String
		public let role: String

		public init(id: String, company: String, role: String) {
			self.id = id
			self.company = company
			self.role = role
		}
	}

	public let kind: Kind
	public let documentID: String
	public var name: String
	public var tags: [String]
	public var isLocked: Bool
	/// Whether a resume's public link is on; always false for letters.
	public var isPublic: Bool
	public var slug: String?
	public var trashedAt: Date?
	public let createdAt: Date
	public var updatedAt: Date
	public var application: Application?
	/// A resume's template, read separately (the list doesn't carry it) and cached with the `updatedAt` it was read at.
	public var template: String?

	public init(
		kind: Kind,
		documentID: String,
		name: String,
		tags: [String] = [],
		isLocked: Bool = false,
		isPublic: Bool = false,
		slug: String? = nil,
		trashedAt: Date? = nil,
		createdAt: Date,
		updatedAt: Date,
		application: Application? = nil,
		template: String? = nil
	) {
		self.kind = kind
		self.documentID = documentID
		self.name = name
		self.tags = tags
		self.isLocked = isLocked
		self.isPublic = isPublic
		self.slug = slug
		self.trashedAt = trashedAt
		self.createdAt = createdAt
		self.updatedAt = updatedAt
		self.application = application
		self.template = template
	}

	/// Resume and letter IDs are separate spaces, so the key carries the kind.
	public var id: String { "\(kind.rawValue):\(documentID)" }

	/// Days until a document in Trash is deleted for good (at least 0). Trash keeps documents 30 days.
	public func daysLeftInTrash(now: Date = .now) -> Int? {
		guard let trashedAt else { return nil }
		let left = trashedAt.addingTimeInterval(30 * 24 * 60 * 60).timeIntervalSince(now)
		return max(0, Int((left / (24 * 60 * 60)).rounded(.up)))
	}
}

/// The library's search, type, tag and sort choices, with the web's semantics (`apps/web/src/features/documents/filter.ts`).
public struct DocumentFilter: Hashable, Sendable {
	public enum Sort: String, Hashable, Sendable, CaseIterable {
		case edited, name, created
	}

	/// nil shows both kinds.
	public var kind: DocumentSummary.Kind?
	public var query = ""
	/// Every chosen tag must be on the document.
	public var tags: Set<String> = []
	/// Only resumes whose public link is on.
	public var publicOnly = false
	public var sort: Sort = .edited

	public init() {}

	public var isFiltering: Bool {
		kind != nil || !query.trimmingCharacters(in: .whitespaces).isEmpty || !tags.isEmpty || publicOnly
	}

	/// Search covers titles, tags and linked applications.
	public func apply(_ documents: [DocumentSummary]) -> [DocumentSummary] {
		let query = query.trimmingCharacters(in: .whitespaces)
		return documents
			.filter { document in
				(kind == nil || document.kind == kind)
					&& tags.isSubset(of: document.tags)
					&& (!publicOnly || document.isPublic)
					&& (query.isEmpty || Self.matches(document, query))
			}
			.sorted { a, b in
				switch sort {
				case .name: a.name.localizedStandardCompare(b.name) == .orderedAscending
				case .created: a.createdAt > b.createdAt
				case .edited: a.updatedAt > b.updatedAt
				}
			}
	}

	public static func matches(_ document: DocumentSummary, _ query: String) -> Bool {
		([document.name] + document.tags + [document.application?.company, document.application?.role].compactMap(\.self))
			.contains { $0.localizedStandardContains(query) }
	}

	/// Every tag in use, alphabetically.
	public static func tags(in documents: [DocumentSummary]) -> [String] {
		Set(documents.flatMap(\.tags)).sorted { $0.localizedStandardCompare($1) == .orderedAscending }
	}
}
