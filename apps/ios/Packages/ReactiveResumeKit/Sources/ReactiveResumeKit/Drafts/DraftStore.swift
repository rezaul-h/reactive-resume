import Foundation
import Network
import Observation

/// One account's drafts: opens documents for editing, replays queued writes when the device reconnects (and from the
/// background refresh), and renders on the device. Deleted with the account's other caches on sign-out.
@MainActor @Observable
public final class DraftStore {
	public let api: DocumentAPI
	public let renderer: DocumentRenderer
	public let thumbnails: ThumbnailStore
	/// From `NWPathMonitor`. A reachable network with the server down still counts as online; saves then report
	/// `.offline` themselves (cannot connect to host).
	public private(set) var isOnline = true
	/// Keys (`<kind>:<id>`) of drafts waiting on this device.
	public private(set) var pending: Set<String> = []

	@ObservationIgnored let cache: DraftCache?
	@ObservationIgnored private var sessions: [String: DraftSession] = [:]
	@ObservationIgnored private let monitor = NWPathMonitor()
	@ObservationIgnored private var replaying: Task<Void, Never>?
	@ObservationIgnored private var retryLoop: Task<Void, Never>?

	public init(origin: String, scope: String, credential: APICredential) {
		api = DocumentAPI(origin: origin, credential: credential, accountScope: scope)
		renderer = DocumentRenderer(api: api)
		cache = try? DraftCache.open(scope: scope)
		thumbnails = ThumbnailStore(scope: scope)
		monitor.pathUpdateHandler = { [weak self] path in
			let online = path.status == .satisfied
			Task { @MainActor in self?.setOnline(online) }
		}
		monitor.start(queue: DispatchQueue(label: "me.rxresu.network"))
		Task { await reloadPending() }
	}

	isolated deinit {
		monitor.cancel()
		retryLoop?.cancel()
	}

	public nonisolated static func removeCache(scope: String) {
		DraftCache.remove(scope: scope)
		ThumbnailStore.remove(scope: scope)
	}

	private func setOnline(_ online: Bool) {
		let reconnected = online && !isOnline
		isOnline = online
		if reconnected { Task { await replay() } }
	}

	/// The open session for a document (one per document, so two screens never race each other's saves).
	public func session(_ kind: DocumentAPI.Kind, id: String) -> DraftSession {
		let key = DraftCache.key(kind, id)
		if let session = sessions[key] { return session }
		let session = DraftSession(kind: kind, id: id, api: api, cache: cache, isOnline: { [weak self] in self?.isOnline ?? true },
			wentOffline: { [weak self] in self?.watchForRetry() }
		)
		sessions[key] = session
		return session
	}

	/// Saves now when a builder goes off screen. Sessions stay open for the account's life (ponytail: a few documents
	/// per run; drop idle ones if memory matters).
	public func leave(_ session: DraftSession) async {
		await session.flush()
		await reloadPending()
		watchForRetry()
	}

	/// The document as last edited on this device, for thumbnails while offline.
	public func draft(_ kind: DocumentAPI.Kind, id: String) async -> JSONValue? {
		if let session = sessions[DraftCache.key(kind, id)], let document = session.document { return document }
		return await cache?.read(DraftCache.key(kind, id))?.document
	}

	/// How many documents have edits only on this device: sign-out deletes them, so it warns first.
	public func unsentCount() async -> Int {
		await reloadPending()
		return pending.union(sessions.filter { $0.value.hasUnsavedChanges }.keys).count
	}

	private func reloadPending() async {
		pending = Set(await cache?.all().map(\.key) ?? [])
	}

	/// Sends every queued draft: open documents through their session, closed ones directly with their saved base
	/// version. Conflicts, locked documents and failures stay queued until the document is opened.
	public func replay() async {
		if let replaying { return await replaying.value }
		let task = Task { await replayQueue() }
		replaying = task
		await task.value
		replaying = nil
		watchForRetry()
	}

	private func replayQueue() async {
		for session in sessions.values where session.hasUnsavedChanges { await session.flush() }
		guard let cache else { return }
		for (key, record) in await cache.all() where sessions[key] == nil {
			guard let colon = key.firstIndex(of: ":"), let kind = DocumentAPI.Kind(rawValue: String(key[..<colon])) else { continue }
			let id = String(key[key.index(after: colon)...])
			let body = kind.saveBody(document: record.document, baseline: record.baseline, sessionID: record.sessionID)
			do {
				let saved = try await api.update(kind, id: id, body: body)
				try? await cache.cacheSnapshot(key, document: saved)
				await cache.remove(key)
			} catch {
				if error == .offline { break }
			}
		}
		await reloadPending()
	}

	/// While a session or the queue is stuck offline, try again every 15 s: a stopped server doesn't change the
	/// network path, so `NWPathMonitor` never says "reconnected".
	private func watchForRetry() {
		let stuck = !pending.isEmpty || sessions.values.contains { $0.status == .offline }
		guard stuck, retryLoop == nil else { return }
		retryLoop = Task { [weak self] in
			while !Task.isCancelled {
				try? await Task.sleep(for: .seconds(15))
				guard let self, !Task.isCancelled else { return }
				let stillStuck = !pending.isEmpty || sessions.values.contains { $0.status == .offline }
				guard stillStuck else { break }
				await replay()
			}
			self?.retryLoop = nil
		}
	}

}
