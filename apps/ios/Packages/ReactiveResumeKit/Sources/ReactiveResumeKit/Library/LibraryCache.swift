import CryptoKit
import Foundation
import SwiftData

@Model
final class CachedDocument {
	#Unique<CachedDocument>([\.key])

	var key: String
	var kind: String
	var documentID: String
	var name: String
	var tags: [String]
	var isLocked: Bool
	var isPublic: Bool
	var slug: String?
	var trashedAt: Date?
	var createdAt: Date
	var updatedAt: Date
	var applicationID: String?
	var company: String?
	var role: String?
	var template: String?
	/// The `updatedAt` the template was read at; a newer edit may have changed it.
	var templateReadAt: Date?

	init(_ document: DocumentSummary) {
		key = document.id
		kind = document.kind.rawValue
		documentID = document.documentID
		name = document.name
		tags = document.tags
		isLocked = document.isLocked
		isPublic = document.isPublic
		slug = document.slug
		trashedAt = document.trashedAt
		createdAt = document.createdAt
		updatedAt = document.updatedAt
		update(from: document)
	}

	func update(from document: DocumentSummary) {
		name = document.name
		tags = document.tags
		isLocked = document.isLocked
		isPublic = document.isPublic
		slug = document.slug
		trashedAt = document.trashedAt
		updatedAt = document.updatedAt
		applicationID = document.application?.id
		company = document.application?.company
		role = document.application?.role
	}

	var summary: DocumentSummary? {
		guard let kind = DocumentSummary.Kind(rawValue: kind) else { return nil }
		let application = applicationID.map { DocumentSummary.Application(id: $0, company: company ?? "", role: role ?? "") }
		return DocumentSummary(
			kind: kind, documentID: documentID, name: name, tags: tags, isLocked: isLocked, isPublic: isPublic, slug: slug,
			trashedAt: trashedAt, createdAt: createdAt, updatedAt: updatedAt, application: application,
			template: templateReadAt == updatedAt ? template : nil
		)
	}
}

/// The persisted read cache for one account's documents, so the library opens instantly and offline. One SwiftData
/// store per account (file named by a hash of `Account.scope`), deleted on sign-out. Runs off the main actor.
@ModelActor
actor LibraryCache {
	static func open(scope: String) throws -> LibraryCache {
		try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
		let configuration = ModelConfiguration(url: storeURL(scope: scope))
		return LibraryCache(modelContainer: try ModelContainer(for: CachedDocument.self, configurations: configuration))
	}

	/// Deletes the account's store and its SQLite sidecar files.
	static func remove(scope: String) {
		let url = storeURL(scope: scope)
		for suffix in ["", "-shm", "-wal"] {
			try? FileManager.default.removeItem(at: URL(filePath: url.path(percentEncoded: false) + suffix))
		}
	}

	static var directory: URL {
		URL.applicationSupportDirectory.appending(path: "Library", directoryHint: .isDirectory)
	}

	static func storeURL(scope: String) -> URL {
		let hash = SHA256.hash(data: Data(scope.utf8)).prefix(16).map { String(format: "%02x", $0) }.joined()
		return directory.appending(path: "documents-\(hash).store")
	}

	func documents() -> [DocumentSummary] {
		((try? modelContext.fetch(FetchDescriptor<CachedDocument>())) ?? []).compactMap(\.summary)
	}

	/// Makes the cached live (or trashed) set exactly `documents`, keeping templates read at the same `updatedAt`.
	func replace(trashed: Bool, with documents: [DocumentSummary]) throws {
		let existing = try modelContext.fetch(FetchDescriptor<CachedDocument>())
		let incoming = Dictionary(documents.map { ($0.id, $0) }, uniquingKeysWith: { $1 })
		var byKey: [String: CachedDocument] = [:]
		for cached in existing {
			if let document = incoming[cached.key] {
				cached.update(from: document)
				byKey[cached.key] = cached
			} else if (cached.trashedAt != nil) == trashed {
				modelContext.delete(cached)
			}
		}
		for document in documents where byKey[document.id] == nil {
			modelContext.insert(CachedDocument(document))
		}
		try modelContext.save()
	}

	func setTemplate(_ template: String, key: String, readAt: Date) throws {
		var descriptor = FetchDescriptor<CachedDocument>(predicate: #Predicate { $0.key == key })
		descriptor.fetchLimit = 1
		guard let cached = try modelContext.fetch(descriptor).first else { return }
		cached.template = template
		cached.templateReadAt = readAt
		try modelContext.save()
	}
}
