import CryptoKit
import Foundation

/// Font and picture bytes the core asks for, kept on disk (Caches) by source URL so previews render offline once
/// a document has been seen. Oldest files go first past the size cap.
public actor AssetCache {
	public static let shared = AssetCache()

	/// ponytail: one cap for fonts and pictures; CJK faces are 10–15 MB each, so this holds a few scripts' worth.
	static let capBytes = 400 * 1024 * 1024
	private let directory = URL.cachesDirectory.appending(path: "NativeAssets", directoryHint: .isDirectory)
	private var inFlight: [String: Task<Data, any Error>] = [:]

	/// The bytes for `key` (a URL as the core lists it): from disk, else from `download`, then stored.
	public func bytes(for key: String, download: @escaping @Sendable () async throws -> Data) async throws -> Data {
		let file = self.file(for: key)
		if let data = try? Data(contentsOf: file) {
			try? FileManager.default.setAttributes([.modificationDate: Date.now], ofItemAtPath: file.path(percentEncoded: false))
			return data
		}
		if let task = inFlight[key] { return try await task.value }
		let task = Task { try await download() }
		inFlight[key] = task
		defer { inFlight[key] = nil }
		let data = try await task.value
		try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
		try? data.write(to: file, options: .atomic)
		trim()
		return data
	}

	private func file(for key: String) -> URL {
		let hash = SHA256.hash(data: Data(key.utf8)).map { String(format: "%02x", $0) }.joined()
		return directory.appending(path: hash)
	}

	private func trim() {
		let keys: [URLResourceKey] = [.fileSizeKey, .contentModificationDateKey]
		guard let files = try? FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: keys) else { return }
		var entries = files.compactMap { url -> (URL, Int, Date)? in
			guard let values = try? url.resourceValues(forKeys: Set(keys)) else { return nil }
			return (url, values.fileSize ?? 0, values.contentModificationDate ?? .distantPast)
		}
		var total = entries.reduce(0) { $0 + $1.1 }
		guard total > Self.capBytes else { return }
		entries.sort { $0.2 < $1.2 }
		for (url, size, _) in entries where total > Self.capBytes {
			try? FileManager.default.removeItem(at: url)
			total -= size
		}
	}
}

/// Downloads a font, trying Google's mirror host when fonts.gstatic.com fails, as the web does.
func downloadFont(_ source: String) async throws -> Data {
	guard let url = URL(string: source) else { throw URLError(.badURL) }
	let hosts = ["fonts.gstatic.com", "fonts.gstatic.cn"]
	var candidates = [url]
	if let host = url.host(), hosts.contains(host), var components = URLComponents(url: url, resolvingAgainstBaseURL: false) {
		components.host = hosts.first { $0 != host }
		if let mirror = components.url { candidates.append(mirror) }
	}
	var lastError: any Error = URLError(.unknown)
	for candidate in candidates {
		do {
			let (data, response) = try await URLSession.shared.data(from: candidate)
			if let status = (response as? HTTPURLResponse)?.statusCode, status >= 400 { throw URLError(.badServerResponse) }
			return data
		} catch {
			lastError = error
		}
	}
	throw lastError
}
