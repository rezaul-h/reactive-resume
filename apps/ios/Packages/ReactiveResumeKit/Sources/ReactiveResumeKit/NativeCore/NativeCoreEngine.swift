import Foundation
import os
#if canImport(NativeCore)
	import NativeCore
#endif

public enum NativeCoreError: Error, Equatable, Sendable {
	/// This platform has no native core (the macOS host running `swift test`).
	case unavailable
	case startFailed
	/// The JavaScript error message (and stack) from the core.
	case failed(String)
}

/// The output of one core call: JSON plus named byte buffers (`pdf`, `file`).
public struct NativeCoreResult: Sendable {
	public let json: Data
	public let blobs: [String: Data]
}

/// A native core (QuickJS + Forme). Each engine runs every call on its own thread with a 16 MB stack (template layout
/// recurses deeply; secondary threads default to 512 KB), so the main actor never waits on it. Calls are serialized by
/// the actor; a long call delays the next one on the same engine rather than overlapping it.
public actor NativeCoreEngine {
	/// Previews, exports and every quick method, for the app's life.
	public static let shared = NativeCoreEngine(name: "me.rxresu.native-core")
	/// PDF checks (`ats.checkPdf`, `ats.extractPdf`, `ats.parse`), which take a second or more and can't be interrupted,
	/// so they never hold up a preview. Started on first use and freed after a minute without calls.
	public static let ats = NativeCoreEngine(name: "me.rxresu.native-core.ats", idleRelease: .seconds(60))

	private let thread: CoreThread
	private let idleRelease: Duration?
	public nonisolated var unownedExecutor: UnownedSerialExecutor { thread.asUnownedSerialExecutor() }

	private var core: OpaquePointer?
	/// Counts calls, so an idle release knows whether a call came after it was scheduled.
	private var calls = 0

	init(name: String, idleRelease: Duration? = nil) {
		thread = CoreThread(name: name)
		self.idleRelease = idleRelease
	}
	/// How long the core took to start (bytecode load), for the timing report.
	public private(set) var startDuration: Duration?

	static let signposter = OSSignposter(subsystem: "me.rxresu", category: "NativeCore")

	/// Starts the core if it isn't running yet. Called once at launch; every call also starts it on demand.
	public func start() throws(NativeCoreError) {
		#if canImport(NativeCore)
			guard core == nil else { return }
			let clock = ContinuousClock()
			let begin = clock.now
			let state = Self.signposter.beginInterval("start")
			core = rr_core_new()
			Self.signposter.endInterval("start", state)
			startDuration = clock.now - begin
			Logger(subsystem: "me.rxresu", category: "preview").notice("core start \((clock.now - begin).milliseconds, privacy: .public) ms")
			if core == nil { throw .startFailed }
		#else
			throw .unavailable
		#endif
	}

	/// Calls a `core.js` method (see packages/native-core/README.md) with JSON and named blobs.
	public func call(_ method: String, json: Data, blobs: [String: Data] = [:]) throws(NativeCoreError) -> NativeCoreResult {
		#if canImport(NativeCore)
			try start()
			defer { scheduleRelease() }
			let state = Self.signposter.beginInterval("call", "\(method)")
			defer { Self.signposter.endInterval("call", state) }
			let items = Array(blobs)
			let result: UnsafeMutablePointer<rr_call_result> = json.withUnsafeBytes { json in
				withBlobs(items[...], []) { blobs in
					blobs.withUnsafeBufferPointer { blobs in
						rr_core_call(core, method, json.bindMemory(to: UInt8.self).baseAddress, json.count, blobs.baseAddress, blobs.count)
					}
				}
			}
			defer { rr_result_free(result) }
			let value = result.pointee
			if let error = value.error { throw .failed(String(cString: error)) }
			let output = value.json.map { Data(bytes: $0, count: value.json_len) } ?? Data()
			var outputs: [String: Data] = [:]
			for index in 0..<value.blob_count {
				let blob = value.blobs[index]
				outputs[String(cString: blob.name)] = Data(bytes: blob.data, count: blob.len)
			}
			return NativeCoreResult(json: output, blobs: outputs)
		#else
			throw .unavailable
		#endif
	}

	private func scheduleRelease() {
		guard let idleRelease else { return }
		calls += 1
		let call = calls
		Task {
			try? await Task.sleep(for: idleRelease)
			release(after: call)
		}
	}

	/// Frees the core (pdf.js and cached fonts) when no call came after `call`; the next call starts it again.
	private func release(after call: Int) {
		#if canImport(NativeCore)
			guard call == calls, let core else { return }
			rr_core_free(core)
			self.core = nil
		#endif
	}

	/// `call` with an `Encodable` input and a `Decodable` JSON output.
	public func call<Output: Decodable>(
		_ method: String,
		_ input: some Encodable,
		as _: Output.Type,
		blobs: [String: Data] = [:]
	) throws -> (Output, [String: Data]) {
		let result = try call(method, json: try JSONEncoder().encode(input), blobs: blobs)
		return (try JSONDecoder().decode(Output.self, from: result.json), result.blobs)
	}

	#if canImport(NativeCore)
		/// Keeps every name and buffer alive (and its pointer valid) for the length of the call.
		private func withBlobs<R>(_ items: ArraySlice<(key: String, value: Data)>, _ built: [rr_blob], _ body: ([rr_blob]) -> R) -> R {
			guard let (name, data) = items.first else { return body(built) }
			return name.withCString { name in
				data.withUnsafeBytes { bytes in
					let blob = rr_blob(name: name, data: bytes.bindMemory(to: UInt8.self).baseAddress, len: bytes.count)
					return withBlobs(items.dropFirst(), built + [blob], body)
				}
			}
		}
	#endif
}

/// A serial executor backed by one long-lived thread with a large stack.
private final class CoreThread: SerialExecutor, @unchecked Sendable {
	private let condition = NSCondition()
	private var jobs: [UnownedJob] = []

	init(name: String) {
		let thread = Thread { [self] in run() }
		thread.name = name
		thread.stackSize = 16 << 20
		thread.qualityOfService = .userInitiated
		thread.start()
	}

	func enqueue(_ job: consuming ExecutorJob) {
		let job = UnownedJob(job)
		condition.lock()
		jobs.append(job)
		condition.signal()
		condition.unlock()
	}

	private func run() {
		while true {
			condition.lock()
			while jobs.isEmpty { condition.wait() }
			let job = jobs.removeFirst()
			condition.unlock()
			job.runSynchronously(on: asUnownedSerialExecutor())
		}
	}
}
