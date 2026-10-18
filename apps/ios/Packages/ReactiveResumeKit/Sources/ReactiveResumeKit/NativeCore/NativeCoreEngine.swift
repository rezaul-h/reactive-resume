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

/// The one native core (QuickJS + Forme) for the app's life. It runs every call on its own thread with a 16 MB stack
/// (template layout recurses deeply; secondary threads default to 512 KB), so the main actor never waits on it.
/// Calls are serialized by the actor; a long render delays the next call rather than overlapping it.
public actor NativeCoreEngine {
	public static let shared = NativeCoreEngine()

	private let thread = CoreThread()
	public nonisolated var unownedExecutor: UnownedSerialExecutor { thread.asUnownedSerialExecutor() }

	private var core: OpaquePointer?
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

	init() {
		let thread = Thread { [self] in run() }
		thread.name = "me.rxresu.native-core"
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
