import Foundation

/// How resumes and letters differ for drafts: what an undo step holds, how versions compare, what a save sends and
/// which error means "changed elsewhere". Mirrors the web save path (resume `expectedUpdatedAt`, letter
/// `expectedRevision`) and the old app's adapters.
extension DocumentAPI.Kind {
	/// Debounce before a save (web: resume 500 ms, letter 800 ms).
	public var saveDelay: Duration { self == .resume ? .milliseconds(500) : .milliseconds(800) }

	/// Fields a person edits; server-owned IDs, locks and versions never travel through undo or saves.
	var editableFields: [String] {
		switch self {
		case .resume: ["name", "slug", "tags", "isPublic", "showDownloadButtons", "data"]
		case .letter:
			[
				"name", "recipient", "content", "greeting", "signOff", "recipientName", "recipientCompany", "letterDate",
				"sourceResumeId", "sourceApplicationId", "senderLinked", "designLinked", "style",
			]
		}
	}

	/// What an undo step holds: a resume's `data`; a letter's editable fields.
	func content(of document: JSONValue) -> JSONValue {
		switch self {
		case .resume: document["data"] ?? .null
		case .letter: .object(Dictionary(uniqueKeysWithValues: editableFields.compactMap { key in document[key].map { (key, $0) } }))
		}
	}

	func document(_ document: JSONValue, withContent content: JSONValue) -> JSONValue {
		var document = document
		switch self {
		case .resume: document["data"] = content
		case .letter:
			for key in editableFields { document[key] = content[key] }
		}
		return document
	}

	/// Grows with every server write: a resume's `updatedAt`, a letter's `revision`.
	func version(of document: JSONValue) -> Double {
		switch self {
		case .resume: document["updatedAt"]?.string.flatMap(Self.parseDate)?.timeIntervalSince1970 ?? 0
		case .letter: document["revision"]?.number ?? 0
		}
	}

	static func parseDate(_ string: String) -> Date? {
		(try? Date(string, strategy: .iso8601.year().month().day().time(includingFractionalSeconds: true)))
			?? (try? Date(string, strategy: .iso8601))
	}

	func changedFields(_ document: JSONValue, from baseline: JSONValue) -> [String] {
		editableFields.filter { document[$0] != baseline[$0] }
	}

	/// Whether two copies hold the same edits.
	func matches(_ left: JSONValue, _ right: JSONValue) -> Bool {
		changedFields(left, from: right).isEmpty
	}

	/// The saved document with the fields edited since `submitted` laid over it. Server-owned metadata (version, lock)
	/// always comes from the save.
	func merge(saved: JSONValue, submitted: JSONValue, current: JSONValue) -> JSONValue {
		var merged = saved
		for field in changedFields(current, from: submitted) { merged[field] = current[field] }
		// The authored resume data stays as typed across the server's normalized echo.
		if self == .resume { merged["data"] = current["data"] }
		return merged
	}

	/// The `PUT` body: changed fields, the editing session, and the version it was based on. Always versioned: "Keep
	/// mine" rebases onto the server copy, so a later save can still catch a newer edit from elsewhere.
	func saveBody(document: JSONValue, baseline: JSONValue, sessionID: String) -> JSONValue {
		var body: [String: JSONValue] = ["sessionId": .string(sessionID)]
		let changed = changedFields(document, from: baseline)
		switch self {
		case .resume:
			for field in changed { body[field] = document[field] }
			if let updatedAt = baseline["updatedAt"] { body["expectedUpdatedAt"] = updatedAt }
		case .letter:
			body["expectedRevision"] = baseline["revision"]
			let renamed = ["sourceResumeId": "resumeId", "sourceApplicationId": "applicationId"]
			for field in changed where field != "style" { body[renamed[field] ?? field] = document[field] ?? .null }
			if changed.contains("style") {
				let old = baseline[path: ["style", "metadata"]]
				let new = document[path: ["style", "metadata"]]
				if old?["template"] != new?["template"] { body["template"] = new?["template"] }
				var metadata: [String: JSONValue] = [:]
				for key in ["typography", "design", "page"] where old?[key] != new?[key] { metadata[key] = new?[key] }
				if !metadata.isEmpty { body["metadata"] = .object(metadata) }
			}
		}
		return .object(body)
	}

	/// The server's "changed elsewhere" answer to a save.
	public func isConflict(_ error: APIError) -> Bool {
		guard case let .server(failure) = error else { return false }
		return switch self {
		case .resume: failure.code == "RESUME_VERSION_CONFLICT"
		case .letter: failure.code == "CONFLICT" || failure.status == 409
		}
	}

	/// "Save a copy": the local version as a new document named "<name> (mine)". Returns its ID. `remember` gets the ID
	/// as soon as the copy exists, so a retry after a failed rename never creates a second copy.
	func saveCopy(
		of document: JSONValue, existing: String?, api: DocumentAPI, remember: @MainActor (String) async -> Void
	) async throws(APIError) -> String {
		let name = JSONValue.string("\(document["name"]?.string ?? "") (mine)".prefixUTF16(100))
		switch self {
		case .resume:
			let id: String
			if let existing {
				id = existing
			} else {
				id = try await api.importResume(data: document["data"] ?? .null)
				await remember(id)
			}
			_ = try await api.update(.resume, id: id, body: .object(["name": name, "tags": document["tags"] ?? .array([])]))
			return id
		case .letter:
			if let existing { return existing }
			var copy: [String: JSONValue] = ["format": .string("reactive-resume-cover-letter"), "version": .number(1), "name": name]
			for key in ["recipient", "content", "greeting", "signOff", "style", "layout", "recipientName", "recipientCompany", "letterDate"] {
				copy[key] = document[key] ?? .null
			}
			return try await api.importLetter(document: .object(copy))
		}
	}
}

/// Undo coalescing, as the web's `shouldCoalesceEdit`: a burst of edits to one field (typing a sentence) is one undo
/// step. Unkeyed edits coalesce within 500 ms, keyed ones within 1 s; `newStep` always starts a step.
public struct EditStamp: Sendable, Equatable {
	public var at: ContinuousClock.Instant
	public var key: String?
	public var canCoalesce: Bool

	public static func shouldCoalesce(previous: EditStamp?, at: ContinuousClock.Instant, key: String?, newStep: Bool) -> Bool {
		guard let previous, !newStep, previous.canCoalesce, previous.key == key else { return false }
		return at - previous.at < (key == nil ? .milliseconds(500) : .seconds(1))
	}
}
