import Foundation

/// What the core prints: a resume's data, or a letter with the words it's composed with.
public enum RenderSource: Sendable, Hashable {
	case resume(data: JSONValue)
	case letter(JSONValue)

	/// Parameters for `pdf.*` / `letter.*`.
	var payload: JSONValue {
		switch self {
		case let .resume(data): .object(["data": data])
		case let .letter(letter): .object(["letter": letter, "words": Self.words(for: letter)])
		}
	}

	var methods: (assets: String, render: String) {
		switch self {
		case .resume: ("pdf.assets", "pdf.render")
		case .letter: ("letter.assets", "letter.render")
		}
	}

	/// The web's English letter words (`apps/web/src/features/letters/compose.ts`), with the date in the letter's
	/// locale. ponytail: English words for every letter language; translate when the app ships other languages.
	static func words(for letter: JSONValue) -> JSONValue {
		var words: [String: JSONValue] = [
			"greeting": .string("Dear {name},"),
			"teamGreeting": .string("Dear hiring team,"),
			"hiringTeam": .string("Hiring team"),
			"signOff": .string("Kind regards,"),
		]
		if let date = letter["letterDate"]?.string, let parsed = try? Date("\(date)T12:00:00Z", strategy: .iso8601) {
			let locale = letter[path: ["style", "metadata", "page", "locale"]]?.string ?? "en-US"
			var style = Date.FormatStyle(date: .long, time: .omitted, locale: Locale(identifier: locale))
			style.timeZone = .gmt
			words["date"] = .string(parsed.formatted(style))
		}
		return .object(words)
	}
}

public struct RenderedPDF: Sendable {
	public let pdf: Data
	/// Characters no font could draw (they print as "?"); nil when everything rendered.
	public let lostCharacters: [String]?
}

/// Renders documents on the device: asks the core what it needs, loads that from the disk cache or the network,
/// then renders. Works offline once a document's fonts and pictures are cached.
public struct DocumentRenderer: Sendable {
	public let api: DocumentAPI
	let engine: NativeCoreEngine
	let assets: AssetCache

	public init(api: DocumentAPI, engine: NativeCoreEngine = .shared, assets: AssetCache = .shared) {
		self.api = api
		self.engine = engine
		self.assets = assets
	}

	public func render(_ source: RenderSource) async throws -> RenderedPDF {
		let payload = try source.payload.data()
		struct Listed: Decodable { let fonts: [String]; let images: [String] }
		let listed = try JSONDecoder().decode(Listed.self, from: try await engine.call(source.methods.assets, json: payload).json)
		let blobs = await load(listed.fonts, listed.images)
		let result = try await engine.call(source.methods.render, json: payload, blobs: blobs)
		guard let pdf = result.blobs["pdf"] else { throw NativeCoreError.failed("No PDF") }
		struct Info: Decodable { let lostCharacters: [String]? }
		let info = try? JSONDecoder().decode(Info.self, from: result.json)
		return RenderedPDF(pdf: pdf, lostCharacters: info?.lostCharacters)
	}

	/// Fonts and pictures by the names the core listed them under. A source that can't be loaded is left out: a
	/// missing picture is dropped (as on the web); a missing font fails the render with the core's message.
	private func load(_ fonts: [String], _ images: [String]) async -> [String: Data] {
		let api = api
		let assets = assets
		return await withTaskGroup(of: (String, Data?).self) { group in
			for font in fonts {
				group.addTask { (font, try? await assets.bytes(for: font) { try await downloadFont(font) }) }
			}
			for image in images {
				guard let url = URL(string: image, relativeTo: URL(string: api.origin))?.absoluteURL else { continue }
				group.addTask { (image, try? await assets.bytes(for: url.absoluteString) { try await api.download(url) }) }
			}
			var blobs: [String: Data] = [:]
			for await (name, data) in group {
				if let data { blobs[name] = data }
			}
			return blobs
		}
	}

	/// `export.docx` / `export.odt` → the file's bytes.
	public func export(_ format: String, data: JSONValue) async throws -> Data {
		let result = try await engine.call("export.\(format)", json: try JSONValue.object(["data": data]).data())
		guard let file = result.blobs["file"] else { throw NativeCoreError.failed("No file") }
		return file
	}

	/// Any JSON-only core method (`ats.lint`, `ats.match`, `ats.surfaceForms`, `stylesheet.compile`…).
	public func core(_ method: String, _ input: JSONValue) async throws -> JSONValue {
		try JSONValue(data: try await engine.call(method, json: try input.data()).json)
	}

	public func markdown(data: JSONValue) async throws -> String {
		let result = try await engine.call("resume.markdown", json: try JSONValue.object(["data": data]).data())
		return try JSONDecoder().decode(String.self, from: result.json)
	}

	/// A letter as resume data (`letter.compose`), for the DOCX/ODT/Markdown exports.
	public func composeLetter(_ letter: JSONValue) async throws -> JSONValue {
		try JSONValue(data: try await engine.call("letter.compose", json: try RenderSource.letter(letter).payload.data()).json)
	}
}
