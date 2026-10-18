import CoreText
import Foundation
import PDFKit
import Synchronization
import Testing
@testable import ReactiveResumeKit

/// Draft rules and the save path, through the real transport and middleware (StubProtocol). In `APITests`' serialized
/// suite because the stub's handler is shared.
extension APITests {
	static func resume(updatedAt: String, name: String) -> JSONValue {
		.object([
			"id": .string("r1"), "name": .string("CV"), "isLocked": .bool(false), "updatedAt": .string(updatedAt),
			"data": .object(["basics": .object(["name": .string(name)])]),
		])
	}

	@Test func cleanDocumentsOpenOfflineAfterStoreRecreation() async throws {
		let userID = UUID().uuidString
		let scope = Account(server: "https://offline.invalid", userID: userID).scope
		let otherScopes = [
			Account(server: "https://offline.invalid", userID: UUID().uuidString).scope,
			Account(server: "https://other.invalid", userID: userID).scope,
		]
		defer {
			for scope in [scope] + otherScopes { DraftStore.removeCache(scope: scope) }
		}
		let api = DocumentAPI(origin: origin, credential: .apiKey("key"), session: StubProtocol.session)
		let resume = Self.resume(updatedAt: "2026-10-18T10:00:00.000Z", name: "Sam")
		let letter: JSONValue = .object(["id": .string("r1"), "revision": .number(1), "content": .string("<p>Letter</p>")])
		for kind in [DocumentAPI.Kind.resume, .letter] {
			let body = kind == .resume ? resume : letter
			StubProtocol.handler.withLock { $0 = { _ in (200, try body.data()) } }
			do {
				let cache = try DraftCache.open(scope: scope)
				let draft = await DraftSession(kind: kind, id: "r1", api: api, cache: cache, isOnline: { true }, wentOffline: {})
				await draft.open()
				#expect(await draft.document == body)
				#expect(await !cache.all().contains { $0.key == DraftCache.key(kind, "r1") })
			}
			StubProtocol.handler.withLock { $0 = { _ in throw URLError(.notConnectedToInternet) } }
			let reopenedCache = try DraftCache.open(scope: scope)
			let reopened = await DraftSession(kind: kind, id: "r1", api: api, cache: reopenedCache, isOnline: { false }, wentOffline: {})
			await reopened.open()
			#expect(await reopened.document == body)
			#expect(await reopened.loadError == nil)
			#expect(await !reopened.hasUnsavedChanges)
			#expect(await !reopenedCache.all().contains { $0.key == DraftCache.key(kind, "r1") })
			// Clean snapshots do not cross server/account scopes or enter the replay queue.
			for otherScope in otherScopes {
				let otherCache = try DraftCache.open(scope: otherScope)
				let other = await DraftSession(kind: kind, id: "r1", api: api, cache: otherCache, isOnline: { false }, wentOffline: {})
				await other.open()
				#expect(await other.document == nil)
				#expect(await other.loadError == .offline)
			}
			await MainActor.run {
				reopened.update { content in
					if kind == .resume { content[path: ["basics", "name"]] = .string("Mine") }
					else { content["content"] = .string("<p>Mine</p>") }
				}
			}
			await reopened.flush()
			let again = await DraftSession(kind: kind, id: "r1", api: api, cache: try DraftCache.open(scope: scope), isOnline: { false }, wentOffline: {})
			await again.open()
			#expect(await again.hasUnsavedChanges)
			#expect(await again.content == reopened.content)
		}
		DraftStore.removeCache(scope: scope)
		let cleared = try DraftCache.open(scope: scope)
		for kind in [DocumentAPI.Kind.resume, .letter] {
			let signedOut = await DraftSession(kind: kind, id: "r1", api: api, cache: cleared, isOnline: { false }, wentOffline: {})
			await signedOut.open()
			#expect(await signedOut.document == nil)
		}
		#expect(await cleared.all().isEmpty)
	}

	@Test func editsCoalesceIntoOneUndoStepAndOneDebouncedSave() async throws {
		let api = DocumentAPI(origin: origin, credential: .apiKey("key"), session: StubProtocol.session)
		StubProtocol.requests.withLock { $0 = [] }
		StubProtocol.handler.withLock {
			$0 = { request in
				if request.httpMethod == "PUT" {
					return (200, try Self.resume(updatedAt: "2026-10-18T10:00:01.000Z", name: "Sam Rivera").data())
				}
				return (200, try Self.resume(updatedAt: "2026-10-18T10:00:00.000Z", name: "Sam").data())
			}
		}
		let draft = await DraftSession(kind: .resume, id: "r1", api: api, cache: nil, isOnline: { true }, wentOffline: {})
		await draft.open()
		await MainActor.run {
			// Typing a word: one field, one burst.
			for text in ["Sam ", "Sam R", "Sam Ri", "Sam Rivera"] {
				draft.update(coalesceKey: "basics.name") { $0[path: ["basics", "name"]] = .string(text) }
			}
		}
		#expect(await draft.status == .saving)
		// Wait for the debounced save itself rather than a fixed time, so a loaded host can't outrun it.
		let deadline = ContinuousClock.now + .seconds(30)
		while await draft.status != .saved, ContinuousClock.now < deadline { try await Task.sleep(for: .milliseconds(20)) }

		let puts = StubProtocol.requests.withLock { $0.filter { $0.httpMethod == "PUT" } }
		#expect(puts.count == 1)
		let body = try JSONValue(data: try #require(puts.first.flatMap(Self.body)))
		#expect(body[path: ["data", "basics", "name"]] == .string("Sam Rivera"))
		#expect(body["expectedUpdatedAt"] == .string("2026-10-18T10:00:00.000Z"))
		#expect(await draft.status == .saved)

		await MainActor.run {
			#expect(draft.canUndo)
			draft.undo()
			#expect(draft.content?[path: ["basics", "name"]] == .string("Sam"))
			#expect(!draft.canUndo)
		}
	}

	@Test func versionConflictOpensTheConflictWithTheServerCopy() async throws {
		let api = DocumentAPI(origin: origin, credential: .apiKey("key"), session: StubProtocol.session)
		let conflict = Data(#"{"defined":true,"code":"RESUME_VERSION_CONFLICT","status":409,"message":"Changed","data":{"updatedAt":"2026-10-18T11:00:00.000Z"}}"#.utf8)
		let reads = Mutex(0)
		StubProtocol.handler.withLock {
			$0 = { request in
				if request.httpMethod == "PUT" { return (409, conflict) }
				let first = reads.withLock { count in count += 1; return count == 1 }
				let updatedAt = first ? "2026-10-18T10:00:00.000Z" : "2026-10-18T11:00:00.000Z"
				return (200, try Self.resume(updatedAt: updatedAt, name: first ? "Sam" : "Theirs").data())
			}
		}
		let draft = await DraftSession(kind: .resume, id: "r1", api: api, cache: nil, isOnline: { true }, wentOffline: {})
		await draft.open()
		await MainActor.run { draft.update { $0[path: ["basics", "name"]] = .string("Mine") } }
		await draft.flush()
		#expect(await draft.status == .error)
		#expect(await draft.conflict?[path: ["data", "basics", "name"]] == .string("Theirs"))
		// Edits wait while the conflict is open.
		await MainActor.run { draft.update { $0[path: ["basics", "name"]] = .string("Ignored") } }
		#expect(await draft.content?[path: ["basics", "name"]] == .string("Mine"))

		// Keep mine stays versioned against the server copy it replaces, so a later edit elsewhere still conflicts.
		StubProtocol.requests.withLock { $0 = [] }
		try await draft.resolve(.keepMine)
		let put = try #require(StubProtocol.requests.withLock { $0.last { $0.httpMethod == "PUT" } })
		let body = try JSONValue(data: try #require(Self.body(put)))
		#expect(body["expectedUpdatedAt"] == .string("2026-10-18T11:00:00.000Z"))
		#expect(body[path: ["data", "basics", "name"]] == .string("Mine"))
	}

	@Test(.timeLimit(.minutes(1))) func secondFlushDuringASaveReturnsOnceItLands() async throws {
		let api = DocumentAPI(origin: origin, credential: .apiKey("key"), session: StubProtocol.session)
		StubProtocol.handler.withLock {
			$0 = { request in
				if request.httpMethod == "PUT" {
					Thread.sleep(forTimeInterval: 0.3)
					return (200, try Self.resume(updatedAt: "2026-10-18T10:00:01.000Z", name: "Mine").data())
				}
				return (200, try Self.resume(updatedAt: "2026-10-18T10:00:00.000Z", name: "Sam").data())
			}
		}
		let draft = await DraftSession(kind: .resume, id: "r1", api: api, cache: nil, isOnline: { true }, wentOffline: {})
		await draft.open()
		await MainActor.run { draft.update { $0[path: ["basics", "name"]] = .string("Mine") } }
		// Leaving the builder flushes while the debounced save is still waiting for the server.
		async let first: Void = draft.flush()
		try await Task.sleep(for: .milliseconds(100))
		await draft.flush()
		await first
		#expect(await draft.status == .saved)
	}

	@Test func streamUpdateRequiredRaisesTheGate() async throws {
		let server = "https://gate-\(UUID().uuidString.lowercased()).example.org"
		let api = DocumentAPI(origin: server, credential: .apiKey("key"), session: StubProtocol.session)
		StubProtocol.requests.withLock { $0 = [] }
		StubProtocol.handler.withLock {
			$0 = { _ in (426, Data(#"{"code":"APP_UPDATE_REQUIRED","data":{"minimumBuild":999}}"#.utf8)) }
		}
		await #expect(throws: (any Error).self) { try await api.stream("GET", "/agent/threads/t1/stream") { _ in } }
		#expect(StubProtocol.requests.withLock { $0.first?.value(forHTTPHeaderField: "X-Client") } == AppCompatibility.header)
		#expect(await CompatibilityStore.shared.answer(origin: server)?.minimum == 999)
	}

	@Test func unsentCountIncludesDraftsQueuedOnTheDevice() async throws {
		let scope = "https://unsent.invalid|\(UUID().uuidString)"
		defer { DraftStore.removeCache(scope: scope) }
		let store = await DraftStore(origin: "https://unsent.invalid", scope: scope, credential: .apiKey("key"))
		#expect(await store.unsentCount() == 0)
		let resume = Self.resume(updatedAt: "2026-10-18T10:00:00.000Z", name: "Sam")
		try await store.cache?.write("resume:r1", DraftRecord(baseline: resume, document: resume, sessionID: "s"))
		#expect(await store.unsentCount() == 1)
	}

	@Test func retryingSaveACopyAfterAFailedRenameMakesOneCopy() async throws {
		let api = DocumentAPI(origin: origin, credential: .apiKey("key"), session: StubProtocol.session)
		let conflict = Data(#"{"defined":true,"code":"RESUME_VERSION_CONFLICT","status":409,"message":"Changed"}"#.utf8)
		let counts = Mutex((reads: 0, imports: 0, renames: 0))
		StubProtocol.handler.withLock {
			$0 = { request in
				let path = request.url?.path() ?? ""
				switch (request.httpMethod ?? "", path) {
				case ("POST", let p) where p.hasSuffix("/resumes/import"):
					counts.withLock { $0.imports += 1 }
					return (200, Data(#""copy1""#.utf8))
				case ("PUT", let p) where p.hasSuffix("/resumes/copy1"):
					let first = counts.withLock { count in count.renames += 1; return count.renames == 1 }
					return first ? (500, Data(#"{"code":"INTERNAL_SERVER_ERROR","status":500}"#.utf8))
						: (200, try Self.resume(updatedAt: "2026-10-18T12:00:00.000Z", name: "CV (mine)").data())
				case ("PUT", _):
					return (409, conflict)
				default:
					let first = counts.withLock { count in count.reads += 1; return count.reads == 1 }
					let updatedAt = first ? "2026-10-18T10:00:00.000Z" : "2026-10-18T11:00:00.000Z"
					return (200, try Self.resume(updatedAt: updatedAt, name: first ? "Sam" : "Theirs").data())
				}
			}
		}
		let draft = await DraftSession(kind: .resume, id: "r1", api: api, cache: nil, isOnline: { true }, wentOffline: {})
		await draft.open()
		await MainActor.run { draft.update { $0[path: ["basics", "name"]] = .string("Mine") } }
		await draft.flush()
		#expect(await draft.conflict != nil)
		await #expect(throws: APIError.self) { try await draft.resolve(.saveCopy) }
		try await draft.resolve(.saveCopy)
		#expect(counts.withLock { $0.imports } == 1)
		#expect(await draft.lastSavedCopyID == "copy1")
	}

	@Test func conflictCodesAndSaveBodiesFollowEachKind() {
		let failure = { (code: String, status: Int) in
			APIError.server(.init(status: status, code: code, message: "", defined: true, body: Data()))
		}
		#expect(DocumentAPI.Kind.resume.isConflict(failure("RESUME_VERSION_CONFLICT", 409)))
		#expect(!DocumentAPI.Kind.resume.isConflict(failure("RESUME_LOCKED", 403)))
		#expect(DocumentAPI.Kind.letter.isConflict(failure("CONFLICT", 409)))
		#expect(!DocumentAPI.Kind.letter.isConflict(.offline))

		let resume = Self.resume(updatedAt: "2026-10-18T10:00:00.000Z", name: "A")
		var edited = resume
		edited[path: ["data", "basics", "name"]] = .string("B")
		let saved = DocumentAPI.Kind.resume.saveBody(document: edited, baseline: resume, sessionID: "s")
		#expect(saved["expectedUpdatedAt"] == resume["updatedAt"] && saved["data"] != nil && saved["name"] == nil)

		let letter: JSONValue = .object(["revision": .number(3), "content": .string("<p>a</p>"), "sourceResumeId": .string("r1")])
		var changed = letter
		changed["content"] = .string("<p>b</p>")
		changed["sourceResumeId"] = .string("r2")
		let body = DocumentAPI.Kind.letter.saveBody(document: changed, baseline: letter, sessionID: "s")
		#expect(body["expectedRevision"] == .number(3))
		#expect(body["resumeId"] == .string("r2") && body["content"] == .string("<p>b</p>"))
	}

	@Test func editStampCoalescesOnlyBurstsOnOneField() {
		let now = ContinuousClock.now
		let typing = EditStamp(at: now, key: "name", canCoalesce: true)
		#expect(EditStamp.shouldCoalesce(previous: typing, at: now + .milliseconds(900), key: "name", newStep: false))
		#expect(!EditStamp.shouldCoalesce(previous: typing, at: now + .milliseconds(1100), key: "name", newStep: false))
		#expect(!EditStamp.shouldCoalesce(previous: typing, at: now + .milliseconds(100), key: "email", newStep: false))
		#expect(!EditStamp.shouldCoalesce(previous: typing, at: now + .milliseconds(100), key: "name", newStep: true))
		let drag = EditStamp(at: now, key: nil, canCoalesce: true)
		#expect(!EditStamp.shouldCoalesce(previous: drag, at: now + .milliseconds(600), key: nil, newStep: false))
	}

	static func body(_ request: URLRequest) -> Data? {
		if let body = request.httpBody { return body }
		guard let stream = request.httpBodyStream else { return nil }
		stream.open()
		defer { stream.close() }
		var data = Data()
		var buffer = [UInt8](repeating: 0, count: 4096)
		while stream.hasBytesAvailable {
			let count = stream.read(&buffer, maxLength: buffer.count)
			if count <= 0 { break }
			data.append(buffer, count: count)
		}
		return data
	}
}

#if canImport(NativeCore)
	/// The native core links and renders on iOS (simulator test run): a resume through `pdf.assets` and `pdf.render`,
	/// with a system font standing in for every face it asks for.
	@Test func nativeCoreRendersAPDF() async throws {
		let engine = NativeCoreEngine.shared
		let defaults = try JSONValue(data: try await engine.call("resume.defaults", json: Data("{}".utf8)).json)
		var data = defaults
		data[path: ["basics", "name"]] = .string("Smoke Test")
		let payload = try JSONValue.object(["data": data]).data()
		struct Listed: Decodable { let fonts: [String] }
		let listed = try JSONDecoder().decode(Listed.self, from: try await engine.call("pdf.assets", json: payload).json)
		let font = CTFontCreateWithName("Georgia" as CFString, 12, nil)
		let url = try #require(CTFontCopyAttribute(font, kCTFontURLAttribute) as? URL)
		let bytes = try Data(contentsOf: url)
		let blobs = Dictionary(uniqueKeysWithValues: listed.fonts.map { ($0, bytes) })
		let result = try await engine.call("pdf.render", json: payload, blobs: blobs)
		let pdf = try #require(result.blobs["pdf"])
		#expect(pdf.prefix(5) == Data("%PDF-".utf8))
		#expect((PDFDocument(data: pdf)?.pageCount ?? 0) >= 1)
	}
#endif
