import CryptoKit
import Foundation
import Observation
import OpenAPIRuntime

/// A job application, as pickers need it (Copy for a job, Link to application).
public struct JobApplication: Identifiable, Hashable, Sendable {
	public let id: String
	public let company: String
	public let role: String
}

/// How many of a batch action's documents changed; locked documents (and letters, for public links) are skipped.
public struct BatchResult: Equatable, Sendable {
	public let done: Int
	public let total: Int
	public var isComplete: Bool { done == total }
}

/// One account's documents: the cached list, refreshed from the server, and every library action. The UI observes it;
/// network and disk work run off the main actor.
@MainActor @Observable
public final class DocumentLibrary {
	public let origin: String
	public private(set) var newDocumentIDs: [String] = []
	@ObservationIgnored private let newDocumentsKey: String
	/// Live documents (not in Trash).
	public private(set) var documents: [DocumentSummary] = []
	public private(set) var trashed: [DocumentSummary] = []
	/// False until the cache or the server has answered once; screens show a skeleton until then.
	public private(set) var hasLoaded = false
	public private(set) var hasLoadedTrash = false
	public private(set) var isRefreshing = false
	/// The account's username, for public resume links (`<origin>/<username>/<slug>`).
	public private(set) var username: String?
	/// The last refresh's failure, cleared by the next success. `.offline` drives the offline indicator.
	public private(set) var error: APIError?

	@ObservationIgnored private let client: Client
	@ObservationIgnored private let cache: LibraryCache?
	@ObservationIgnored private var templateReads: Set<String> = []

	public init(origin: String, scope: String, credential: APICredential) throws {
		self.origin = origin
		newDocumentsKey =
			"me.rxresu.new-documents."
			+ SHA256.hash(data: Data(scope.utf8)).map { String(format: "%02x", $0) }.joined()
		newDocumentIDs = UserDefaults.standard.stringArray(forKey: newDocumentsKey) ?? []
		client = try Client(origin: origin, credential: credential, accountScope: scope)
		cache = try? LibraryCache.open(scope: scope)
	}

	/// Deletes an account's cached documents (sign-out).
	public nonisolated static func removeCache(scope: String) {
		LibraryCache.remove(scope: scope)
	}

	public func markNew(kind: DocumentSummary.Kind, id: String) {
		let key = "\(kind.rawValue):\(id)"
		newDocumentIDs = Array(([key] + newDocumentIDs.filter { $0 != key }).prefix(50))
		UserDefaults.standard.set(newDocumentIDs, forKey: newDocumentsKey)
	}

	public func markOpened(kind: DocumentSummary.Kind, id: String) {
		newDocumentIDs.removeAll { $0 == "\(kind.rawValue):\(id)" }
		UserDefaults.standard.set(newDocumentIDs, forKey: newDocumentsKey)
	}

	public var isOffline: Bool { error == .offline }

	/// Shows the cache at once, then refreshes from the server.
	public func start() async {
		if let cached = await cache?.documents(), !cached.isEmpty {
			apply(cached.filter { $0.trashedAt == nil }, trashed: false)
			apply(cached.filter { $0.trashedAt != nil }, trashed: true)
			hasLoaded = true
		}
		await refresh()
		if username == nil { username = try? await client.getProfile().ok.body.json.username }
	}

	/// A resume's public address, or nil while its link is off.
	public func publicURL(for document: DocumentSummary) -> URL? {
		guard document.kind == .resume, document.isPublic, let slug = document.slug, let username else {
			return nil
		}
		return URL(string: "\(origin)/\(username)/\(slug)")
	}

	public func refresh() async {
		await load(trashed: false)
	}

	public func refreshTrash() async {
		await load(trashed: true)
	}

	private func load(trashed: Bool) async {
		isRefreshing = true
		defer { isRefreshing = false }
		do {
			let rows = try await client.listDocuments(query: .init(trashed: trashed)).ok.body.json
			let next = rows.map(DocumentSummary.init)
			apply(next, trashed: trashed)
			if trashed { hasLoadedTrash = true } else { hasLoaded = true }
			error = nil
			try? await cache?.replace(trashed: trashed, with: next)
		} catch {
			self.error = APIError(error)
		}
	}

	/// Keeps templates already read for the same `updatedAt`.
	private func apply(_ next: [DocumentSummary], trashed: Bool) {
		let known = Dictionary((documents + self.trashed).map { ($0.id, $0) }, uniquingKeysWith: { $1 })
		let merged = next.map { document in
			var document = document
			if document.template == nil, let old = known[document.id], old.updatedAt == document.updatedAt {
				document.template = old.template
			}
			return document
		}
		if trashed { self.trashed = merged } else { documents = merged }
	}

	/// Runs `action`, then refreshes both lists whatever happened, and rethrows its failure as an `APIError`.
	private func mutate<T: Sendable>(_ action: () async throws -> T) async throws(APIError) -> T {
		do {
			let result = try await action()
			await refreshAll()
			return result
		} catch {
			await refreshAll()
			throw APIError(error)
		}
	}

	private func refreshAll() async {
		await refresh()
		if hasLoadedTrash { await refreshTrash() }
	}

	private func reference(_ document: DocumentSummary)
		-> Operations.RenameDocument.Input.Body.JsonPayload._TypePayload
	{
		document.kind == .resume ? .resume : .letter
	}

	// MARK: Templates (thumbnails)

	/// The resume's template, read once per edit: the list doesn't carry it.
	/// ponytail: one `GET /resumes/{id}` per resume (full data); a list field would make it free.
	public func loadTemplate(for document: DocumentSummary) async {
		let read = "\(document.id)@\(document.updatedAt.timeIntervalSince1970)"
		guard document.kind == .resume, document.template == nil, !templateReads.contains(read) else {
			return
		}
		templateReads.insert(read)
		guard
			let resume = try? await client.getResume(path: .init(id: document.documentID)).ok.body.json
		else { return }
		let template = resume.data.metadata.template.rawValue
		for index in documents.indices
		where documents[index].id == document.id && documents[index].updatedAt == document.updatedAt {
			documents[index].template = template
		}
		for index in trashed.indices
		where trashed[index].id == document.id && trashed[index].updatedAt == document.updatedAt {
			trashed[index].template = template
		}
		try? await cache?.setTemplate(template, key: document.id, readAt: document.updatedAt)
	}

	// MARK: One document

	public func rename(_ document: DocumentSummary, to name: String) async throws(APIError) {
		let name = name.trimmingCharacters(in: .whitespacesAndNewlines)
		guard !name.isEmpty, name != document.name else { return }
		let type = reference(document)
		try await mutate {
			_ = try await client.renameDocument(
				body: .json(.init(_type: type, id: document.documentID, name: String(name.prefix(100))))
			).ok
		}
	}

	/// Returns the copy's ID.
	public func duplicate(_ document: DocumentSummary, copyName: String) async throws(APIError)
		-> String
	{
		let id = try await mutate {
			switch document.kind {
			case .resume:
				try await client.duplicateResume(
					path: .init(id: document.documentID),
					body: .json(.init(name: copyName, tags: document.tags))
				).ok.body.json
			case .letter:
				try await client.duplicateCoverLetter(path: .init(id: document.documentID)).ok.body.json
					.id
			}
		}
		markNew(kind: document.kind, id: id)
		return id
	}

	public func purge(_ document: DocumentSummary) async throws(APIError) {
		let type = Operations.PurgeDocument.Input.Body.JsonPayload._TypePayload(
			rawValue: document.kind.rawValue)!
		try await mutate {
			_ = try await client.purgeDocument(body: .json(.init(_type: type, id: document.documentID)))
				.ok
		}
	}

	public func linkApplication(_ document: DocumentSummary, applicationID: String?)
		async throws(APIError)
	{
		let type = Operations.LinkDocumentApplication.Input.Body.JsonPayload._TypePayload(
			rawValue: document.kind.rawValue)!
		try await mutate {
			_ = try await client.linkDocumentApplication(
				body: .json(.init(_type: type, id: document.documentID, applicationId: applicationID))
			).ok
		}
	}

	// MARK: Batches (one document is a batch of one)

	private func batch(
		_ documents: [DocumentSummary],
		alreadyDone: (DocumentSummary) -> Bool = { _ in false },
		applies: (DocumentSummary) -> Bool,
		_ task: @escaping @Sendable (Client, DocumentSummary) async throws -> Void
	) async -> (BatchResult, [DocumentSummary]) {
		let targets = documents.filter { !alreadyDone($0) && applies($0) }
		let client = client
		let changed = await withTaskGroup(of: DocumentSummary?.self) { group in
			for document in targets {
				group.addTask { (try? await task(client, document)) == nil ? nil : document }
			}
			var changed: [DocumentSummary] = []
			for await document in group {
				if let document { changed.append(document) }
			}
			return changed
		}
		await refreshAll()
		return (
			BatchResult(
				done: changed.count + documents.filter(alreadyDone).count, total: documents.count),
			changed
		)
	}

	public func setLocked(_ documents: [DocumentSummary], _ isLocked: Bool) async -> BatchResult {
		await batch(documents, alreadyDone: { $0.isLocked == isLocked }, applies: { _ in true }) {
			client, document in
			let type = Operations.LockDocument.Input.Body.JsonPayload._TypePayload(
				rawValue: document.kind.rawValue)!
			_ = try await client.lockDocument(
				body: .json(.init(_type: type, id: document.documentID, isLocked: isLocked))
			).ok
		}.0
	}

	/// Resumes only; letters have no public link.
	public func setPublic(_ documents: [DocumentSummary], _ isPublic: Bool) async -> BatchResult {
		await batch(
			documents,
			alreadyDone: { $0.isPublic == isPublic },
			applies: { $0.kind == .resume && !$0.isLocked }
		) { client, document in
			_ = try await client.patchResumeMetadata(
				path: .init(id: document.documentID), body: .json(.init(isPublic: isPublic))
			).ok
		}.0
	}

	/// Moves unlocked documents to Trash; returns the ones moved, for Undo.
	public func trash(_ documents: [DocumentSummary]) async -> (BatchResult, [DocumentSummary]) {
		await batch(documents, applies: { !$0.isLocked }) { client, document in
			let type = Operations.TrashDocument.Input.Body.JsonPayload._TypePayload(
				rawValue: document.kind.rawValue)!
			_ = try await client.trashDocument(body: .json(.init(_type: type, id: document.documentID)))
				.ok
		}
	}

	public func restore(_ documents: [DocumentSummary]) async -> BatchResult {
		await batch(documents, applies: { _ in true }) { client, document in
			let type = Operations.RestoreDocument.Input.Body.JsonPayload._TypePayload(
				rawValue: document.kind.rawValue)!
			_ = try await client.restoreDocument(body: .json(.init(_type: type, id: document.documentID)))
				.ok
		}.0
	}

	/// The tags every one of these documents has.
	public static func sharedTags(_ documents: [DocumentSummary]) -> [String] {
		documents.first?.tags.filter { tag in documents.allSatisfy { $0.tags.contains(tag) } } ?? []
	}

	/// A tag added goes on each document and a tag removed comes off each, leaving their other tags alone. Locked
	/// documents keep theirs.
	public func setTags(_ documents: [DocumentSummary], to next: [String]) async -> BatchResult {
		let shared = Self.sharedTags(documents)
		let removed = Set(shared).subtracting(next)
		let added = next.filter { !shared.contains($0) }
		return await batch(documents, applies: { !$0.isLocked }) { client, document in
			let tags =
				document.tags.filter { !removed.contains($0) }
				+ added.filter { !document.tags.contains($0) }
			let type = Operations.SetDocumentTags.Input.Body.JsonPayload._TypePayload(
				rawValue: document.kind.rawValue)!
			_ = try await client.setDocumentTags(
				body: .json(.init(_type: type, id: document.documentID, tags: tags))
			).ok
		}.0
	}

	// MARK: New documents

	/// A blank resume whose name follows its headline until renamed. Returns its ID.
	public func createBlankResume(name: String) async throws(APIError) -> String {
		let id = try await mutate {
			try await client.createResume(
				body: .json(.init(name: name, tags: [], autoName: true, withSampleData: false))
			).ok.body.json
		}
		markNew(kind: .resume, id: id)
		return id
	}

	public func createSampleResume(name: String) async throws(APIError) -> String {
		let id = try await mutate {
			try await client.createResume(body: .json(.init(name: name, tags: [], withSampleData: true)))
				.ok.body.json
		}
		markNew(kind: .resume, id: id)
		return id
	}

	/// A new letter takes its sender details and design from the resume edited most recently. Returns its ID.
	public func createLetter(name: String) async throws(APIError) -> String {
		let resumeID = documents.filter { $0.kind == .resume }.max { $0.updatedAt < $1.updatedAt }?
			.documentID
		let id = try await mutate {
			try await client.createCoverLetter(
				body: .json(.init(name: name, recipient: "", content: "", resumeId: resumeID))
			).ok.body.json.id
		}
		markNew(kind: .letter, id: id)
		return id
	}

	/// Copies a resume, named from it and the job, and links the job. Returns the copy's ID.
	public func copyForJob(resumeID: String, applicationID: String?, name: String?)
		async throws(APIError) -> String
	{
		let id = try await mutate {
			try await client.copyResumeForJob(
				body: .json(.init(resumeId: resumeID, applicationId: applicationID, name: name))
			).ok.body.json
		}
		markNew(kind: .resume, id: id)
		return id
	}

	/// Open applications, for Copy for a job and Link to application.
	public func openApplications() async throws(APIError) -> [JobApplication] {
		do {
			return try await client.listApplications().ok.body.json
				.filter { $0.status != .closed }
				.map { JobApplication(id: $0.id, company: $0.company, role: $0.role) }
		} catch {
			throw APIError(error)
		}
	}

	public enum Imported: Equatable, Sendable {
		case resume(id: String)
		case letter(id: String)
	}

	public enum ImportFailure: Error, Equatable, Sendable {
		case problem(ImportProblem)
		case api(APIError)
	}

	/// Imports a file the way the web does: JSON, LinkedIn exports and (without AI) PDFs through the server's file
	/// import; PDFs and Word files through the AI parse endpoints when a tested provider exists; letters through the
	/// letter import.
	public enum ImportStage: Int, Sendable { case preparing, reading, saving, complete }

	public func importFile(data: Data, filename: String, progress: (ImportStage) -> Void = { _ in })
		async throws(ImportFailure) -> Imported
	{
		progress(.preparing)
		let kind: ImportKind
		do { kind = try ImportKind.detect(data: data, filename: filename) } catch {
			throw .problem(error)
		}
		var useAI = false
		if kind == .pdf || kind == .docx {
			do {
				useAI = try await hasTestedAIProvider()
			} catch {
				// PDFs have a server reader without AI; an outage listing providers must not block that path.
				if kind == .docx { throw .api(APIError(error)) }
			}
			if kind == .docx, !useAI { throw .problem(.wordNeedsAI) }
		}
		do {
			progress(.reading)
			let imported = try await mutate { () async throws -> Imported in
				switch kind {
				case .coverLetter:
					let document = try JSONDecoder.api.decode(
						Operations.ImportCoverLetter.Input.Body.JsonPayload.DocumentPayload
							.self,
						from: ImportKind.unwrapped(data)
					)
					return .letter(
						id: try await client.importCoverLetter(
							body: .json(.init(document: document))
						).ok.body
							.json.id)
				case .pdf, .docx:
					if useAI {
						return .resume(
							id: try await importWithAI(
								kind: kind, data: data, filename: filename,
								progress: progress))
					}
					return .resume(
						id: try await importOnServer(
							data: data, filename: filename, format: .pdf))
				case .linkedIn:
					return .resume(
						id: try await importOnServer(
							data: data, filename: filename, format: .linkedin))
				case .reactiveResume, .reactiveResumeV4, .jsonResume:
					let format: FileFormat =
						kind == .reactiveResume
						? .reactiveResume
						: kind == .reactiveResumeV4 ? .reactiveResumeV4 : .jsonResume
					return .resume(
						id: try await importOnServer(
							data: ImportKind.unwrapped(data), filename: filename,
							format: format))
				}
			}
			switch imported {
			case .resume(let id): markNew(kind: .resume, id: id)
			case .letter(let id): markNew(kind: .letter, id: id)
			}
			progress(.complete)
			return imported
		} catch {
			throw .api(APIError(error))
		}
	}

	public func importedSectionCount(id: String) async throws -> Int {
		let resume = try await client.getResume(path: .init(id: id)).ok.body.json
		let json = try JSONValue(data: JSONEncoder.api.encode(resume.data))
		guard case .object(let sections) = json["sections"] else { return 0 }
		let summary = (json["summary"]?["content"]?.string ?? "").replacingOccurrences(
			of: "<[^>]*>", with: "", options: .regularExpression
		).trimmingCharacters(in: .whitespacesAndNewlines)
		return (summary.isEmpty ? 0 : 1)
			+ sections.values.filter { section in
				!(section["items"]?.array ?? []).isEmpty || !(section["content"]?.string ?? "").isEmpty
			}.count
			+ (json["customSections"]?.array ?? []).filter { !($0["items"]?.array ?? []).isEmpty }.count
	}

	private func hasTestedAIProvider() async throws -> Bool {
		try await client.listAiProviders().ok.body.json.contains {
			$0.enabled && $0.testStatus == "success"
		}
	}

	private func importWithAI(
		kind: ImportKind, data: Data, filename: String, progress: (ImportStage) -> Void
	) async throws -> String {
		let base64 = data.base64EncodedString()
		let parsed: Data
		if kind == .pdf {
			let result = try await client.parseResumePdf(
				body: .json(.init(file: .init(name: filename, data: base64)))
			).ok.body.json
			parsed = try JSONEncoder.api.encode(result)
		} else {
			let result = try await client.parseResumeDocx(
				body: .json(
					.init(
						file: .init(name: filename, data: base64),
						mediaType:
							.applicationVnd_openxmlformatsOfficedocument_wordprocessingml_document
					))
			).ok.body.json
			parsed = try JSONEncoder.api.encode(result)
		}
		progress(.saving)
		let resume = try JSONDecoder.api.decode(Components.Schemas.ResumeData.self, from: parsed)
		return try await client.importResume(body: .json(.init(data: resume))).ok.body.json
	}

	/// `POST /resumes/file-imports` formats.
	private enum FileFormat: String {
		case reactiveResume = "REACTIVE_RESUME"
		case reactiveResumeV4 = "REACTIVE_RESUME_V4"
		case jsonResume = "JSON_RESUME"
		case linkedin = "LINKEDIN"
		case pdf = "PDF"
	}

	private func importOnServer(
		data: Data,
		filename: String,
		format: FileFormat
	) async throws -> String {
		let parts: MultipartBody<Operations.ImportResumeFile.Input.Body.MultipartFormPayload> = [
			.file(.init(payload: .init(body: HTTPBody(data)), filename: filename)),
			.format(.init(payload: .init(body: HTTPBody(format.rawValue)))),
		]
		return try await client.importResumeFile(body: .multipartForm(parts)).ok.body.json
	}
}

extension DocumentSummary {
	init(_ row: Operations.ListDocuments.Output.Ok.Body.JsonPayloadPayload) {
		self.init(
			kind: row._type == .resume ? .resume : .letter,
			documentID: row.id,
			name: row.name,
			tags: row.tags,
			isLocked: row.isLocked,
			isPublic: row.isPublic,
			slug: row.slug,
			trashedAt: row.trashedAt,
			createdAt: row.createdAt,
			updatedAt: row.updatedAt,
			application: row.application.map { .init(id: $0.id, company: $0.company, role: $0.role) }
		)
	}
}

extension JSONDecoder {
	static let api: JSONDecoder = {
		let decoder = JSONDecoder()
		decoder.dateDecodingStrategy = .iso8601
		return decoder
	}()
}

extension JSONEncoder {
	static let api: JSONEncoder = {
		let encoder = JSONEncoder()
		encoder.dateEncodingStrategy = .iso8601
		return encoder
	}()
}
