import Foundation
import Observation

/// The save state the builder shows under the title, as the web's: Saved, Saving…, Offline · saved on this device,
/// Not saved · Retry.
public enum SaveStatus: Sendable, Equatable {
	case idle, saving, saved, offline, error
}

/// One open document's draft: edits with undo/redo, a debounced save, the copy kept on this device until the server
/// has it, and conflicts when the server copy moved on. Same rules as the web's `draft.ts` and the old app's draft
/// store; server and disk work run off the main actor.
@MainActor @Observable
public final class DraftSession {
	public let kind: DocumentAPI.Kind
	public let id: String

	/// The document as edited (nil until loaded).
	public private(set) var document: JSONValue?
	public private(set) var status: SaveStatus = .idle
	public private(set) var isLocked = false
	/// The server copy that changed elsewhere; the conflict sheet shows while it's set.
	public private(set) var conflict: JSONValue?
	/// Couldn't load at all (no cached draft and the server failed).
	public private(set) var loadError: APIError?
	/// Bumped whenever `document` changes, so views react without comparing documents.
	public private(set) var changes = 0
	public private(set) var canUndo = false
	public private(set) var canRedo = false
	/// Bumped on every new undo step, and on reset, so the view can mirror the history into `UndoManager`.
	public private(set) var historyEvent = HistoryEvent.reset(0)

	public enum HistoryEvent: Equatable, Sendable {
		case step(Int)
		case reset(Int)
	}

	@ObservationIgnored private let api: DocumentAPI
	@ObservationIgnored private let cache: DraftCache?
	@ObservationIgnored private let isOnline: @MainActor () -> Bool
	@ObservationIgnored private let wentOffline: @MainActor () -> Void
	@ObservationIgnored private var record: DraftRecord?
	@ObservationIgnored private var dirty = false
	@ObservationIgnored private var undoStack: [JSONValue] = []
	@ObservationIgnored private var redoStack: [JSONValue] = []
	@ObservationIgnored private var lastEdit: EditStamp?
	@ObservationIgnored private var saveTimer: Task<Void, Never>?
	@ObservationIgnored private var persistTimer: Task<Void, Never>?
	@ObservationIgnored private var inflight: Task<Void, Never>?
	@ObservationIgnored private var resolving = false
	@ObservationIgnored private var events = 0

	static let maxHistory = 200

	init(
		kind: DocumentAPI.Kind,
		id: String,
		api: DocumentAPI,
		cache: DraftCache?,
		isOnline: @escaping @MainActor () -> Bool,
		wentOffline: @escaping @MainActor () -> Void
	) {
		self.wentOffline = wentOffline
		self.kind = kind
		self.id = id
		self.api = api
		self.cache = cache
		self.isOnline = isOnline
	}

	private var key: String { DraftCache.key(kind, id) }

	/// The undo-step content (resume `data`, letter fields).
	public private(set) var lastSavedCopyID: String?

	public var content: JSONValue? { document.map(kind.content(of:)) }

	/// The editing session saves are grouped under in History.
	var sessionID: String? { record?.sessionID }

	// MARK: Open

	/// Restores this device's unsaved draft (if any), then reconciles with the server copy.
	public func open() async {
		if let stored = await cache?.read(key) {
			record = stored
			dirty = true
			publish(stored.document)
			status = isOnline() ? .saving : .offline
		}
		let restored = record?.document
		let remote: JSONValue
		do {
			remote = try await api.read(kind, id: id)
		} catch {
			if record == nil, error == .offline, let snapshot = await cache?.snapshot(key) {
				record = DraftRecord(baseline: snapshot, document: snapshot, sessionID: UUID().uuidString)
				publish(snapshot)
				loadError = nil
				status = .offline
			} else if record == nil {
				loadError = error
			} else {
				status = error == .offline ? .offline : .error
			}
			if case .server(let failure) = error, [403, 404].contains(failure.status) {
				await cache?.removeSnapshot(key)
			}
			return
		}
		loadError = nil
		if let inflight { await inflight.value }
		if let record, kind.version(of: remote) < kind.version(of: record.baseline) { return }
		try? await cache?.cacheSnapshot(key, document: remote)
		guard dirty, var record else {
			record = DraftRecord(baseline: remote, document: remote, sessionID: UUID().uuidString)
			publish(remote)
			status = .saved
			return
		}
		if kind.version(of: remote) < kind.version(of: record.baseline) { return }
		if kind.matches(remote, record.document) || restored.map({ kind.matches(remote, $0) }) == true {
			// The last save may have landed without its answer. Keep anything typed during this read.
			record.document = kind.merge(
				saved: remote, submitted: restored ?? record.document, current: record.document)
			record.baseline = remote
			self.record = record
			dirty = !kind.matches(remote, record.document)
			publish(record.document)
			conflict = nil
			if dirty {
				status = .saving
				await flush()
			} else {
				status = .saved
				await cache?.remove(key)
			}
		} else if kind.version(of: remote) > kind.version(of: record.baseline) {
			conflict = remote
			isLocked = remote["isLocked"]?.bool ?? false
			status = .error
		} else if remote["isLocked"]?.bool == true {
			isLocked = true
			status = .error
		} else {
			await flush()
		}
	}

	// MARK: Edits

	/// Changes the undo-step content (a resume's `data`, a letter's fields). Locked documents and open conflicts
	/// ignore edits. `coalesceKey` names the field, so typing undoes as a whole.
	public func update(
		coalesceKey: String? = nil, newStep: Bool = false, _ change: (inout JSONValue) -> Void
	) {
		guard let record, !isLocked, !resolving, conflict == nil else { return }
		let before = kind.content(of: record.document)
		var next = before
		change(&next)
		guard next != before else { return }
		let now = ContinuousClock.now
		if !EditStamp.shouldCoalesce(previous: lastEdit, at: now, key: coalesceKey, newStep: newStep) {
			undoStack.append(before)
			if undoStack.count > Self.maxHistory { undoStack.removeFirst() }
			events += 1
			historyEvent = .step(events)
		}
		redoStack = []
		lastEdit = EditStamp(at: now, key: coalesceKey, canCoalesce: !newStep)
		updateHistory()
		queue(kind.document(record.document, withContent: next))
	}

	public func undo() { travel(from: \.undoStack, to: \.redoStack) }
	public func redo() { travel(from: \.redoStack, to: \.undoStack) }

	private func travel(
		from: ReferenceWritableKeyPath<DraftSession, [JSONValue]>,
		to: ReferenceWritableKeyPath<DraftSession, [JSONValue]>
	) {
		guard let record, !isLocked, !resolving, let next = self[keyPath: from].popLast() else {
			return
		}
		self[keyPath: to].append(kind.content(of: record.document))
		if self[keyPath: to].count > Self.maxHistory { self[keyPath: to].removeFirst() }
		lastEdit = nil
		updateHistory()
		queue(kind.document(record.document, withContent: next))
	}

	private func updateHistory() {
		canUndo = !undoStack.isEmpty
		canRedo = !redoStack.isEmpty
	}

	private func resetHistory() {
		undoStack = []
		redoStack = []
		lastEdit = nil
		updateHistory()
		events += 1
		historyEvent = .reset(events)
	}

	private func publish(_ document: JSONValue) {
		self.document = document
		changes += 1
		isLocked = document["isLocked"]?.bool ?? false
	}

	@ObservationIgnored private var dateSync: Task<Void, Never>?

	private func queue(_ document: JSONValue) {
		guard record != nil else { return }
		record?.document = document
		dirty = true
		publish(document)
		synchronizeDates()
		status = isOnline() ? .saving : .offline
		schedulePersist()
		saveTimer?.cancel()
		let delay = kind.saveDelay
		saveTimer = Task { [weak self] in
			try? await Task.sleep(for: delay)
			guard !Task.isCancelled else { return }
			await self?.flush()
		}
	}

	private func synchronizeDates() {
		guard kind == .resume, let snapshot = content else { return }
		dateSync?.cancel()
		dateSync = Task { [weak self] in
			do {
				try await Task.sleep(for: .milliseconds(100))
				let input = JSONValue.object(["data": snapshot])
				let synced = try JSONValue(
					data: await NativeCoreEngine.shared.call("dates.sync", json: input.data()).json)
				guard !Task.isCancelled, let self, self.content == snapshot, synced != snapshot,
					let document = self.record?.document, !self.isLocked, self.conflict == nil
				else { return }
				let next = self.kind.document(document, withContent: synced)
				self.record?.document = next
				self.publish(next)
				self.schedulePersist()
			} catch { /* Keep authored structured/raw dates untouched when normalization is unavailable. */
			}
		}
	}

	// MARK: Persist (this device)

	/// Continuous typing still reaches disk at least every 300 ms.
	private func schedulePersist() {
		guard persistTimer == nil else { return }
		persistTimer = Task { [weak self] in
			try? await Task.sleep(for: .milliseconds(300))
			await self?.persist()
		}
	}

	private func persist() async {
		persistTimer?.cancel()
		persistTimer = nil
		guard let record, dirty, let cache else { return }
		do {
			try await cache.write(key, record)
		} catch {
			// Keep the in-memory draft and say so; never claim it's safe on disk.
			status = .error
		}
	}

	// MARK: Save (server)

	/// Sends pending edits now. Offline it keeps them on this device for the replay.
	public func flush() async {
		saveTimer?.cancel()
		if let dateSync { await dateSync.value }
		await persist()
		if let inflight {
			await inflight.value
			return await flush()
		}
		guard record != nil, dirty, conflict == nil, !isLocked else { return }
		// Cleared inside the task, before any waiter resumes: a waiter that saw it still set would call `flush()`
		// again, find the finished task and spin on the main actor forever.
		let task = Task {
			await saveLoop()
			inflight = nil
		}
		inflight = task
		await task.value
	}

	private func saveLoop() async {
		status = .saving
		while dirty, var active = record, conflict == nil, !isLocked {
			let submitted = active.document
			let body = kind.saveBody(
				document: submitted, baseline: active.baseline, sessionID: active.sessionID)
			do {
				let saved = try await api.update(kind, id: id, body: body)
				try? await cache?.cacheSnapshot(key, document: saved)
				guard let current = record else { return }
				active = current
				active.baseline = saved
				dirty = current.document != submitted
				active.document = kind.merge(
					saved: saved, submitted: submitted, current: current.document)
				record = active
				publish(active.document)
				if dirty {
					await persist()
				} else {
					await cache?.remove(key)
					status = .saved
				}
			} catch {
				status = error == .offline ? .offline : .error
				if error == .offline { wentOffline() }
				if kind.isConflict(error), let remote = try? await api.read(kind, id: id), record != nil
				{
					conflict = remote
					isLocked = remote["isLocked"]?.bool ?? false
				} else if case .server(let failure) = error, failure.code == "RESUME_LOCKED" {
					isLocked = true
				}
				await persist()
				return
			}
		}
	}

	/// "Not saved · Retry", and the reconnect replay for the open document.
	public func retry() {
		guard dirty, conflict == nil else { return }
		status = .saving
		Task { await flush() }
	}

	public var hasUnsavedChanges: Bool { dirty }

	// MARK: Conflicts

	public enum Resolution: Sendable {
		/// Save this device's version over the server's.
		case keepMine
		/// Discard local edits and load the server's version.
		case takeTheirs
		/// Save local edits as a new document and load the server's version here.
		case saveCopy
	}

	/// Resolves the open conflict with the latest server copy. Throws if the server can't be reached; the draft stays.
	public func resolve(_ choice: Resolution) async throws(APIError) {
		guard var active = record, conflict != nil, !resolving else { return }
		resolving = true
		defer { resolving = false }
		let remote = try await api.read(kind, id: id)
		conflict = remote
		try? await cache?.cacheSnapshot(key, document: remote)
		switch choice {
		case .keepMine:
			if remote["isLocked"]?.bool == true {
				isLocked = true
				return
			}
			active.baseline = remote
			record = active
			conflict = nil
			isLocked = false
			resolving = false
			await persist()
			await flush()
		case .takeTheirs, .saveCopy:
			if choice == .saveCopy {
				let copy = try await kind.saveCopy(of: active.document, existing: active.copyID, api: api) { id in
					record?.copyID = id
					await persist()
				}
				active.copyID = copy
				lastSavedCopyID = copy
				record = active
				await persist()
			}
			await cache?.remove(key)
			record = DraftRecord(baseline: remote, document: remote, sessionID: active.sessionID)
			dirty = false
			resetHistory()
			publish(remote)
			conflict = nil
			status = .saved
		}
	}

	// MARK: Writes outside the draft

	/// Runs a write the draft doesn't make itself (share settings, password, a version restore) between saves, then
	/// takes the server copy as the new base, so the next save doesn't read as a conflict. Pending edits are sent
	/// first; if they can't be, nothing is written (as the web: "Couldn't save your changes"). Edits wait while it
	/// runs (as during a conflict resolution). `write` returns the saved document, or nil to read it again. A restore
	/// (`resetsHistory`) starts a fresh undo history when the content changed.
	public func serverWrite(
		resetsHistory: Bool = false, _ write: () async throws(APIError) -> JSONValue?
	) async throws(APIError) {
		await flush()
		guard var active = record, !resolving, conflict == nil else { return }
		if dirty { throw status == .offline ? .offline : .network }
		resolving = true
		defer { resolving = false }
		var saved = try await write()
		if saved == nil { saved = try await api.read(kind, id: id) }
		guard let saved, record == active else { return }
		try? await cache?.cacheSnapshot(key, document: saved)
		if resetsHistory, kind.content(of: saved) != kind.content(of: active.document) {
			resetHistory()
		}
		active.baseline = saved
		active.document = saved
		record = active
		publish(saved)
		status = .saved
	}

	/// Picks up a newer server copy when nothing is pending here (the app came back to the foreground).
	/// Invalidation only: canonical data still uses guarded refresh. A dirty draft never gets replaced.
	public func observeUpdates() async {
		guard kind == .resume else { return }
		while !Task.isCancelled {
			do {
				try await api.stream(
					"GET", "/resumes/" + DocumentAPI.component(id) + "/updates", jsonEvents: true
				) { [weak self] event in
					await self?.receiveUpdate(event)
				}
			} catch
			{ /* A disconnected subscription retries; foreground refresh and save conflicts remain authoritative. */
			}
			do { try await Task.sleep(for: .seconds(3)) } catch { return }
		}
	}

	private func receiveUpdate(_ event: JSONValue) async {
		guard event["resumeId"]?.string == id else { return }
		// Wait for a quiet edit burst; the normal version check then rejects stale/same-version events.
		do { try await Task.sleep(for: .seconds(1)) } catch { return }
		while dirty || inflight != nil || resolving {
			do { try await Task.sleep(for: .seconds(1)) } catch { return }
		}
		guard !Task.isCancelled else { return }
		await refresh()
	}

	public func refresh() async {
		guard let active = record, !dirty, inflight == nil, !resolving, isOnline() else { return }
		guard let remote = try? await api.read(kind, id: id), record == active, !dirty else { return }
		guard kind.version(of: remote) > kind.version(of: active.baseline) else { return }
		try? await cache?.cacheSnapshot(key, document: remote)
		guard record == active, !dirty else { return }
		if kind.content(of: remote) != kind.content(of: active.document) { resetHistory() }
		record = DraftRecord(baseline: remote, document: remote, sessionID: active.sessionID)
		publish(remote)
	}
}
