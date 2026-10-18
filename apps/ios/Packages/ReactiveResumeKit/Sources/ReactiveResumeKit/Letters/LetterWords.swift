import Foundation

/// The words a structured letter is composed with, in the letter's language (`style.metadata.page.locale`).
/// native-core owns the catalog (`letter.words`, `letter.framing`, generated from the web's catalogs); the app only
/// formats the date. Until the core on this build has those methods, everything falls back to the web's English words.
public enum LetterWords {
	/// The web's English words (`apps/web/src/features/letters/compose.ts`), used only when the core has no catalog.
	static let english: [String: JSONValue] = [
		"greeting": .string("Dear {name},"),
		"teamGreeting": .string("Dear hiring team,"),
		"hiringTeam": .string("Hiring team"),
		"signOff": .string("Kind regards,"),
	]

	/// Whether the core carries the letter-word catalog. Probed once per process on the shared core.
	/// ponytail: probes `NativeCoreEngine.shared`; a second engine would need its own probe.
	static let catalogAvailable = Task<Bool, Never> {
		(try? await NativeCoreEngine.shared.call("letter.words", json: Data(#"{"locale":"en-US"}"#.utf8))) != nil
	}

	/// The `words` a `letter.*` call takes: only the date (as the web prints it) when the core has the catalog, so
	/// greeting and sign-off come from it in the letter's language; the English words otherwise.
	static func payload(for letter: JSONValue) async -> JSONValue {
		var words = await catalogAvailable.value ? [:] : english
		if let date = formattedDate(letter) { words["date"] = .string(date) }
		return .object(words)
	}

	/// The letter date as the web prints it: `toLocaleDateString(locale, { day: "numeric", month: "long",
	/// year: "numeric", timeZone: "UTC" })`.
	public static func formattedDate(_ letter: JSONValue) -> String? {
		guard let date = letter["letterDate"]?.string,
		      let parsed = try? Date("\(date)T12:00:00Z", strategy: .iso8601) else { return nil }
		let locale = letter[path: ["style", "metadata", "page", "locale"]]?.string ?? "en-US"
		return parsed.formatted(Date.FormatStyle(locale: Locale(identifier: locale), timeZone: .gmt).day().month(.wide).year())
	}

	/// The greeting and sign-off a structured letter shows when the person hasn't written their own (the Write
	/// panel's defaults): `letter.framing`, or the English rules when the core has no catalog.
	public static func framing(_ letter: JSONValue, renderer: DocumentRenderer) async -> (greeting: String, signOff: String) {
		if await catalogAvailable.value,
		   let framing = try? await renderer.core("letter.framing", .object(["letter": letter])),
		   let greeting = framing["greeting"]?.string, let signOff = framing["signOff"]?.string {
			return (greeting, signOff)
		}
		let name = greetingName(letter["recipientName"]?.string ?? "")
		let greeting = name.map { "Dear \($0)," } ?? "Dear hiring team,"
		let sender = letter[path: ["style", "basics", "name"]]?.string?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
		return (greeting, ["Kind regards,", sender].filter { !$0.isEmpty }.joined(separator: "\n"))
	}

	/// `greetingName` (`packages/resume/src/cover-letter.ts`): a first name, a title with the surname, a team as
	/// written; nil without a name or for "Hiring team".
	static func greetingName(_ recipient: String) -> String? {
		let words = recipient.split(whereSeparator: \.isWhitespace).map(String.init)
		guard let first = words.first, words.joined(separator: " ").lowercased() != "hiring team" else { return nil }
		let rest = words.dropFirst()
		if rest.last?.lowercased() == "team" { return words.joined(separator: " ") }
		if first.wholeMatch(of: /(?i)(mr|mrs|ms|mx|dr|prof)\.?/) != nil, let last = rest.last { return "\(first) \(last)" }
		return first
	}
}

/// The body's length against the 180–320 words most recruiters read (`apps/web/src/features/letters/length.ts`).
public enum LetterLength: Sendable, Equatable {
	case empty, short, comfortable, long

	public static let min = 180
	public static let max = 320
	/// Where the bar ends.
	public static let scale = 450

	/// Whitespace-separated words of the body's text. ponytail: as the web, text without spaces counts low.
	public static func countWords(html: String) -> Int {
		let text = html
			.replacingOccurrences(of: "<[^>]*>", with: " ", options: .regularExpression)
			.replacingOccurrences(of: "&nbsp;|&#160;", with: " ", options: .regularExpression)
		return text.split(whereSeparator: \.isWhitespace).count
	}

	public init(words: Int) {
		self = words == 0 ? .empty : words < Self.min ? .short : words <= Self.max ? .comfortable : .long
	}
}

/// Export file names as the web's `getDefaultFileName` / `sanitizeFileName`: "First-Last-Resume",
/// "First-Last-Cover-Letter", else the document's name.
public enum ExportFileName {
	public static func sanitize(_ value: String) -> String {
		value.replacingOccurrences(of: #"[\\/:*?"<>|]"#, with: "", options: .regularExpression)
			.trimmingCharacters(in: .whitespacesAndNewlines)
	}

	/// `person` is the name on the page (`basics.name`, a letter's `style.basics.name`).
	public static func make(person: String, documentName: String, letter: Bool) -> String {
		let words = { (text: String) in sanitize(text).split(whereSeparator: \.isWhitespace).map(String.init) }
		let suffix = letter ? ["Cover", "Letter"] : ["Resume"]
		let name = words(person)
		if !name.isEmpty { return (name + suffix).joined(separator: "-") }
		let fallback = (words(documentName) + (letter ? suffix : [])).joined(separator: "-")
		return fallback.isEmpty ? "Resume" : fallback
	}
}

extension DraftSession {
	/// A letter change the server makes, as the web's `change`: the linked application, resume, sender details,
	/// design matching or template. Typed edits are saved first, then the server's answer (with the resume's
	/// details and design it pulled in) becomes the letter here. Undo history starts over, so undoing typing can't
	/// quietly revert the link (the web's letters have no undo at all).
	public func updateLetter(_ changes: [String: JSONValue], api: DocumentAPI) async throws(APIError) {
		try await serverWrite(resetsHistory: true) { [self] () async throws(APIError) -> JSONValue? in
			var body = changes
			body["expectedRevision"] = document?["revision"]
			if let sessionID { body["sessionId"] = .string(sessionID) }
			return try await api.update(.letter, id: id, body: .object(body))
		}
	}
}
