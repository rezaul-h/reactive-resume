import CryptoKit
import Foundation
import PDFKit
#if canImport(UIKit)
	import UIKit
#endif

/// First-page thumbnails rendered on the device, as PNG files in Caches, one folder per account. Keyed by document
/// and edit (`updatedAt`, or the local draft's content), so a card shows its last render instantly and offline.
public actor ThumbnailStore {
	private let directory: URL

	init(scope: String) {
		directory = Self.directory(scope: scope)
	}

	static func directory(scope: String) -> URL {
		let hash = SHA256.hash(data: Data(scope.utf8)).prefix(16).map { String(format: "%02x", $0) }.joined()
		return URL.cachesDirectory.appending(path: "Thumbnails/\(hash)", directoryHint: .isDirectory)
	}

	static func remove(scope: String) {
		try? FileManager.default.removeItem(at: directory(scope: scope))
	}

	private func file(_ key: String) -> URL {
		let hash = SHA256.hash(data: Data(key.utf8)).prefix(20).map { String(format: "%02x", $0) }.joined()
		return directory.appending(path: "\(hash).png")
	}

	public func cached(_ key: String) -> Data? {
		try? Data(contentsOf: file(key))
	}

	func store(_ png: Data, key: String, document: String) {
		try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
		// One file per document: older renders of it go.
		let marker = directory.appending(path: "\(document.replacingOccurrences(of: "/", with: "_")).latest")
		if let old = try? String(contentsOf: marker, encoding: .utf8) { try? FileManager.default.removeItem(atPath: old) }
		let target = file(key)
		try? png.write(to: target, options: .atomic)
		try? target.path(percentEncoded: false).write(to: marker, atomically: true, encoding: .utf8)
	}

	/// Page 1 of a PDF as a PNG about `width` points wide (drawn by PDFKit, off the main actor).
	static func png(fromPDF data: Data, width: CGFloat) -> Data? {
		#if canImport(UIKit)
			guard let page = PDFDocument(data: data)?.page(at: 0) else { return nil }
			let bounds = page.bounds(for: .mediaBox)
			let size = CGSize(width: width, height: width * bounds.height / max(bounds.width, 1))
			return page.thumbnail(of: size, for: .mediaBox).pngData()
		#else
			return nil
		#endif
	}
}

extension DraftStore {
	/// A document's first page as PNG data: the cached render for this edit, else rendered now with the native core
	/// from this device's draft or the server copy. Nil when neither is available (offline, never opened).
	public func thumbnail(for document: DocumentSummary, width: CGFloat = 480) async -> Data? {
		let kind: DocumentAPI.Kind = document.kind == .resume ? .resume : .letter
		let local = await draft(kind, id: document.documentID)
		let edit = local.map { (try? $0.data()).map { SHA256.hash(data: $0).description } ?? "" } ?? "\(document.updatedAt.timeIntervalSince1970)"
		let key = "\(document.id)@\(edit)"
		if let png = await thumbnails.cached(key) { return png }
		guard !Task.isCancelled else { return nil }
		let source: JSONValue
		if let local { source = local } else {
			guard let remote = try? await api.read(kind, id: document.documentID) else { return nil }
			source = remote
		}
		guard !Task.isCancelled else { return nil }
		let render: RenderSource = kind == .resume ? .resume(data: source["data"] ?? .null) : .letter(source)
		guard let pdf = try? await renderer.render(render).pdf, let png = await Self.thumbnailPNG(pdf, width: width) else { return nil }
		await thumbnails.store(png, key: key, document: document.id)
		return png
	}

	/// Async and nonisolated: PDFKit draws on the global executor, not the main actor.
	private nonisolated static func thumbnailPNG(_ pdf: Data, width: CGFloat) async -> Data? {
		ThumbnailStore.png(fromPDF: pdf, width: width)
	}
}
