import Foundation

/// A saved state in History (resumes and letters share it).
public struct DocumentVersion: Sendable, Hashable, Identifiable {
	public let id: String
	/// created, import, auto, named, before-restore, restored, ai or sent.
	public let kind: String
	public let name: String?
	public let createdAt: Date

	init?(_ value: JSONValue) {
		guard let id = value["id"]?.string, let kind = value["kind"]?.string,
		      let createdAt = value["createdAt"]?.string.flatMap(DocumentAPI.Kind.parseDate) else { return nil }
		self.id = id
		self.kind = kind
		name = value["name"]?.string
		self.createdAt = createdAt
	}
}

/// The public link's address check (`GET /resumes/{id}/slug-check`).
public struct SlugCheck: Sendable, Equatable {
	/// available, current, invalid or taken.
	public let status: String
	/// The resume already using the address, when taken.
	public let takenBy: String?
	public let suggestion: String?
}

/// One day of public views and downloads.
public struct DailyStatistic: Sendable, Hashable {
	public let date: String
	public let views: Int
	public let downloads: Int
}

/// Share and History requests: the public link (address, password, visitor downloads), its counts, and versions.
/// Writes that change the document go through `DraftSession.serverWrite`, so the draft keeps their new version.
extension DocumentAPI {
	private func versionsPath(_ kind: Kind, _ id: String) -> String {
		kind == .resume ? "/resumes/\(escaped(id))/versions" : "/cover-letters/\(escaped(id))/versions"
	}

	private func escaped(_ part: String) -> String {
		part.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed.subtracting(["/"])) ?? part
	}

	public func versions(_ kind: Kind, id: String) async throws(APIError) -> [DocumentVersion] {
		try await json("GET", versionsPath(kind, id)).array?.compactMap(DocumentVersion.init) ?? []
	}

	public func createVersion(_ kind: Kind, id: String, name: String) async throws(APIError) {
		_ = try await json("POST", versionsPath(kind, id), body: .object(["name": .string(name)]))
	}

	public func renameVersion(_ kind: Kind, id: String, versionID: String, name: String) async throws(APIError) {
		_ = try await json("PATCH", "\(versionsPath(kind, id))/\(escaped(versionID))", body: .object(["name": .string(name)]))
	}

	public func deleteVersion(_ kind: Kind, id: String, versionID: String) async throws(APIError) {
		_ = try await json("DELETE", "\(versionsPath(kind, id))/\(escaped(versionID))")
	}

	/// A version's saved content (`data`: resume data, or the letter's fields), to show it read-only.
	public func versionContent(_ kind: Kind, id: String, versionID: String) async throws(APIError) -> JSONValue {
		try await json("GET", "\(versionsPath(kind, id))/\(escaped(versionID))")["data"] ?? .null
	}

	/// Restores a version (the server keeps the current state as "Before restore"); returns the restored document.
	public func restoreVersion(_ kind: Kind, id: String, versionID: String) async throws(APIError) -> JSONValue {
		try await json("POST", "\(versionsPath(kind, id))/\(escaped(versionID))/restore")
	}

	/// Share settings (`isPublic`, `slug`, `showDownloadButtons`); returns the saved resume.
	public func updateSharing(resumeID: String, _ fields: [String: JSONValue]) async throws(APIError) -> JSONValue {
		try await json("PATCH", "/resumes/\(escaped(resumeID))/metadata", body: .object(fields))
	}

	public func checkSlug(resumeID: String, slug: String) async throws(APIError) -> SlugCheck {
		let query = slug.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed.subtracting(["&", "=", "+"])) ?? slug
		let value = try await json("GET", "/resumes/\(escaped(resumeID))/slug-check?slug=\(query)")
		return SlugCheck(status: value["status"]?.string ?? "invalid", takenBy: value["takenBy"]?.string, suggestion: value["suggestion"]?.string)
	}

	public func setPassword(resumeID: String, password: String) async throws(APIError) {
		_ = try await json("PUT", "/resumes/\(escaped(resumeID))/password", body: .object(["password": .string(password)]))
	}

	public func removePassword(resumeID: String) async throws(APIError) {
		_ = try await json("DELETE", "/resumes/\(escaped(resumeID))/password")
	}

	/// Totals: `lastViewedAt` for "since last view".
	public func lastViewed(resumeID: String) async throws(APIError) -> Date? {
		try await json("GET", "/resumes/\(escaped(resumeID))/statistics")["lastViewedAt"]?.string.flatMap(Kind.parseDate)
	}

	public func dailyStatistics(resumeID: String, days: Int = 30) async throws(APIError) -> [DailyStatistic] {
		try await json("GET", "/resumes/\(escaped(resumeID))/statistics/daily?days=\(days)").array?.compactMap { day in
			guard let date = day["date"]?.string else { return nil }
			return DailyStatistic(date: date, views: Int(day["views"]?.number ?? 0), downloads: Int(day["downloads"]?.number ?? 0))
		} ?? []
	}
}
