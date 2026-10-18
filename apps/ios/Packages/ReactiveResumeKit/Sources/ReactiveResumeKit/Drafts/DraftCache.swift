import CryptoKit
import Foundation
import SwiftData

/// An unsaved draft: the server copy it started from (`baseline`) and the edited document.
public struct DraftRecord: Codable, Sendable, Equatable {
	public var baseline: JSONValue
	public var document: JSONValue
	/// One autosave version in History per editing visit, as on the web.
	public var sessionID: String
	/// The copy made by "Save a copy", so a retry doesn't make a second one.
	public var copyID: String?
}

@Model
final class StoredDraft {
	#Unique<StoredDraft>([\.key])

	/// `<kind>:<id>`
	var key: String
	var record: Data
	var storedAt: Date

	init(key: String, record: Data) {
		self.key = key
		self.record = record
		storedAt = .now
	}
}

/// Last server-confirmed body, distinct from drafts waiting to be sent.
@Model
final class StoredDocumentBody {
	#Unique<StoredDocumentBody>([\.key])
	var key: String
	var body: Data
	init(key: String, body: Data) {
		self.key = key
		self.body = body
	}
}

/// Unsaved drafts for one account, so edits survive the app closing and replay when the device reconnects. One
/// SwiftData store per account (named by a hash of `Account.scope`), deleted on sign-out. Runs off the main actor.
@ModelActor
public actor DraftCache {
	static func open(scope: String) throws -> DraftCache {
		try FileManager.default.createDirectory(at: LibraryCache.directory, withIntermediateDirectories: true)
		let configuration = ModelConfiguration(url: storeURL(scope: scope))
		return DraftCache(modelContainer: try ModelContainer(for: StoredDraft.self, StoredDocumentBody.self, configurations: configuration))
	}

	static func storeURL(scope: String) -> URL {
		let hash = SHA256.hash(data: Data(scope.utf8)).prefix(16).map { String(format: "%02x", $0) }.joined()
		return LibraryCache.directory.appending(path: "drafts-\(hash).store")
	}

	static func remove(scope: String) {
		let url = storeURL(scope: scope)
		for suffix in ["", "-shm", "-wal"] {
			try? FileManager.default.removeItem(at: URL(filePath: url.path(percentEncoded: false) + suffix))
		}
	}

	static func key(_ kind: DocumentAPI.Kind, _ id: String) -> String { "\(kind.rawValue):\(id)" }

	private func stored(_ key: String) throws -> StoredDraft? {
		var descriptor = FetchDescriptor<StoredDraft>(predicate: #Predicate { $0.key == key })
		descriptor.fetchLimit = 1
		return try modelContext.fetch(descriptor).first
	}

	func read(_ key: String) -> DraftRecord? {
		guard let stored = try? stored(key) else { return nil }
		guard let record = try? JSONDecoder().decode(DraftRecord.self, from: stored.record) else {
			// A corrupt record can't be restored; it must not block the server copy forever.
			modelContext.delete(stored)
			try? modelContext.save()
			return nil
		}
		return record
	}

	func write(_ key: String, _ record: DraftRecord) throws {
		let data = try JSONEncoder().encode(record)
		if let stored = try stored(key) {
			stored.record = data
			stored.storedAt = .now
		} else {
			modelContext.insert(StoredDraft(key: key, record: data))
		}
		try modelContext.save()
	}

	func remove(_ key: String) {
		guard let stored = try? stored(key) else { return }
		modelContext.delete(stored)
		try? modelContext.save()
	}

	func snapshot(_ key: String) -> JSONValue? {
		var query = FetchDescriptor<StoredDocumentBody>(predicate: #Predicate { $0.key == key })
		query.fetchLimit = 1
		guard let row = try? modelContext.fetch(query).first else { return nil }
		return try? JSONValue(data: row.body)
	}

	func cacheSnapshot(_ key: String, document: JSONValue) throws {
		var query = FetchDescriptor<StoredDocumentBody>(predicate: #Predicate { $0.key == key })
		query.fetchLimit = 1
		let data = try document.data()
		if let row = try modelContext.fetch(query).first {
			row.body = data
		} else {
			modelContext.insert(StoredDocumentBody(key: key, body: data))
		}
		try modelContext.save()
	}

	func removeSnapshot(_ key: String) {
		let query = FetchDescriptor<StoredDocumentBody>(predicate: #Predicate { $0.key == key })
		for row in (try? modelContext.fetch(query)) ?? [] { modelContext.delete(row) }
		try? modelContext.save()
	}

	/// Every queued draft, by key.
	func all() -> [(key: String, record: DraftRecord)] {
		let rows = (try? modelContext.fetch(FetchDescriptor<StoredDraft>())) ?? []
		return rows.compactMap { row in
			(try? JSONDecoder().decode(DraftRecord.self, from: row.record)).map { (row.key, $0) }
		}
	}
}
