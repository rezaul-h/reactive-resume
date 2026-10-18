import ReactiveResumeKit
import SwiftUI

/// Write for letters, as the web's: For (the application), To (recipient, company, date), From (the resume, live or
/// copied), the letter (greeting, rich-text body, sign-off), its length and a note on the design. Typed fields go
/// through the draft (save, undo, preview); links are server changes, as on the web.
struct LetterWritePanel: View {
	let draft: DraftSession
	let api: DocumentAPI
	let renderer: DocumentRenderer
	let library: DocumentLibrary?
	var openDesign: () -> Void
	@State private var failure: String?
	@State private var working = false

	private var letter: JSONValue { draft.document ?? .object([:]) }
	private var structured: Bool { letter["layout"]?.string != "freeform" }
	private var disabled: Bool { draft.isLocked || working }

	var body: some View {
		Form {
			if draft.isLocked {
				Section { Label("This letter is locked. Unlock it from its menu to edit.", systemImage: "lock.fill") }
			}
			if let failure {
				Section { Label(failure, systemImage: "exclamationmark.triangle").foregroundStyle(.red) }
			}
			LetterForSection(draft: draft, api: api, library: library, disabled: disabled, change: change)
			if structured {
				LetterToSection(draft: draft, linked: letter["sourceApplicationId"]?.string != nil, disabled: draft.isLocked)
			} else {
				WriteRichText(field: WriteBinding(draft: draft, path: ["recipient"]), title: "Recipient", improves: false)
					.disabled(draft.isLocked)
			}
			LetterFromSection(draft: draft, library: library, disabled: disabled, change: change)
			LetterBodySections(draft: draft, renderer: renderer, structured: structured)
			LetterDraftSection(draft: draft, renderer: renderer)
			LetterLengthSection(html: letter["content"]?.string ?? "")
			LetterDesignNote(letter: letter, openDesign: openDesign)
		}
	}

	/// A server change (links, sender details): typed edits are saved first, then the server's letter is taken here.
	private func change(_ changes: [String: JSONValue]) {
		working = true
		failure = nil
		Task {
			do { try await draft.updateLetter(changes, api: api) } catch {
				failure = (error as? APIError) == .offline
					? String(localized: "You're offline. Try again when you're connected.")
					: String(localized: "Couldn't save that change. Try again.")
			}
			working = false
		}
	}
}

// MARK: For

/// The application the letter is for. Linking one fills the recipient; without one, drafting uses the resume.
private struct LetterForSection: View {
	let draft: DraftSession
	let api: DocumentAPI
	let library: DocumentLibrary?
	let disabled: Bool
	let change: ([String: JSONValue]) -> Void
	@State private var applications: [JobApplication] = []

	private var linkedID: String? { draft.document?["sourceApplicationId"]?.string }
	/// The linked application's role and company, from the list or (when closed) from the library's summary.
	private var linked: DocumentSummary.Application? {
		guard let linkedID else { return nil }
		if let open = applications.first(where: { $0.id == linkedID }) {
			return .init(id: open.id, company: open.company, role: open.role)
		}
		return library?.documents.first { $0.documentID == draft.id }?.application
	}

	var body: some View {
		Section {
			Menu {
				ForEach(applications) { application in
					Button { choose(application) } label: { Text(verbatim: "\(application.role) · \(application.company)") }
				}
				if applications.isEmpty { Text("No applications yet. Add one in Applications first.") }
				if linkedID != nil {
					Divider()
					Button("No Application", systemImage: "link.badge.plus") { change(["applicationId": .null]) }
				}
			} label: {
				if let linked {
					LabeledContent {
						Text("Change")
					} label: {
						Text(verbatim: linked.role)
						Text(verbatim: linked.company)
					}
				} else {
					Label("Link an Application", systemImage: "briefcase")
				}
			}
			.disabled(disabled)
		} header: {
			Text("For")
		} footer: {
			if linkedID == nil {
				Text("Without one, you fill in the recipient yourself and drafting uses only your resume.")
			}
		}
		.task { applications = (try? await library?.openApplications()) ?? [] }
	}

	/// The recipient comes from the application: its company, and its first contact when it has one.
	private func choose(_ application: JobApplication) {
		Task {
			var changes: [String: JSONValue] = ["applicationId": .string(application.id)]
			if draft.document?["layout"]?.string != "freeform" {
				let path = "/applications/\(application.id.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? application.id)"
				let contact = (try? await api.json("GET", path))?["contacts"]?.array?.first?["name"]?.string
				changes["recipientCompany"] = .string(application.company)
				changes["recipientName"] = .string(contact ?? "")
			}
			change(changes)
		}
	}
}

// MARK: To

/// Name or team, company and date for structured letters. The greeting follows the name.
private struct LetterToSection: View {
	let draft: DraftSession
	let linked: Bool
	let disabled: Bool

	var body: some View {
		Section {
			field("Name or Team", key: "recipientName", prompt: "Hiring team")
			field("Company", key: "recipientCompany", prompt: nil)
			if let date = date.wrappedValue {
				HStack {
					DatePicker("Date", selection: Binding { date } set: { self.date.wrappedValue = $0 }, displayedComponents: .date)
					Button("Remove Date", systemImage: "xmark.circle.fill") { self.date.wrappedValue = nil }
						.labelStyle(.iconOnly)
						.foregroundStyle(.secondary)
						.buttonStyle(.borderless)
				}
			} else {
				Button("Add Date", systemImage: "calendar") { date.wrappedValue = .now }
			}
		} header: {
			Text("To")
		} footer: {
			if linked { Text("Filled from the application. The greeting follows the name.") } else { Text("The greeting follows the name.") }
		}
		.disabled(disabled)
	}

	private func field(_ title: LocalizedStringKey, key: String, prompt: LocalizedStringKey?) -> some View {
		TextField(title, text: Binding {
			draft.document?[key]?.string ?? ""
		} set: { value in
			draft.update(coalesceKey: key) { $0[key] = .string(String(value.prefix(200))) }
		}, prompt: prompt.map { Text($0) })
		.textContentType(key == "recipientCompany" ? .organizationName : .name)
	}

	/// `letterDate` is `YYYY-MM-DD` (a calendar day, no time zone).
	private var date: Binding<Date?> {
		Binding {
			draft.document?["letterDate"]?.string.flatMap { try? Date("\($0)T12:00:00Z", strategy: .iso8601) }
		} set: { value in
			draft.update(newStep: true) { content in
				content["letterDate"] = value.map { .string(Self.day($0)) } ?? .null
			}
		}
	}

	/// The day the picker shows (local calendar) as `YYYY-MM-DD`.
	private static func day(_ date: Date) -> String {
		let parts = Calendar.current.dateComponents([.year, .month, .day], from: date)
		return String(format: "%04d-%02d-%02d", parts.year ?? 0, parts.month ?? 0, parts.day ?? 0)
	}
}

// MARK: From

/// The resume the sender's details come from, and whether they stay live or are copied into the letter.
private struct LetterFromSection: View {
	let draft: DraftSession
	let library: DocumentLibrary?
	let disabled: Bool
	let change: ([String: JSONValue]) -> Void

	private var resumeID: String? { draft.document?["sourceResumeId"]?.string }
	private var resumes: [DocumentSummary] { library?.documents.filter { $0.kind == .resume } ?? [] }
	private var senderLinked: Bool { draft.document?["senderLinked"]?.bool == true }

	var body: some View {
		Section {
			Picker("Resume", selection: Binding<String> { resumeID ?? "" } set: { setResume($0.isEmpty ? nil : $0) }) {
				Text("No Resume").tag("")
				ForEach(resumes) { resume in Text(verbatim: resume.name).tag(resume.documentID) }
				if let resumeID, !resumes.contains(where: { $0.documentID == resumeID }) {
					Text("The resume").tag(resumeID)
				}
			}
			if let resumeID {
				let name = resumes.first { $0.documentID == resumeID }?.name ?? String(localized: "the resume")
				Toggle(isOn: Binding { senderLinked } set: { change(["senderLinked": .bool($0)]) }) {
					Text("Use details from “\(name)”")
					Text(senderLinked
						? "Linked. Name, email, phone and city update when the resume does."
						: "Off. The letter keeps its own copy of your details.")
				}
			}
		} header: {
			Text("From")
		} footer: {
			if resumeID == nil { Text("Your name and contact details come from a resume.") }
		}
		.disabled(disabled)
	}

	/// A letter taking a resume for the first time takes its details and design with it.
	private func setResume(_ id: String?) {
		var changes: [String: JSONValue] = ["resumeId": id.map(JSONValue.string) ?? .null]
		if id != nil, resumeID == nil {
			changes["senderLinked"] = .bool(true)
			changes["designLinked"] = .bool(true)
		}
		change(changes)
	}
}

// MARK: Letter

/// Greeting, body and sign-off. Greeting and sign-off show the letter-language defaults until written; clearing
/// one omits it.
private struct LetterBodySections: View {
	let draft: DraftSession
	let renderer: DocumentRenderer
	let structured: Bool
	@State private var defaults: (greeting: String, signOff: String)?

	var body: some View {
		if structured { framing("Greeting", key: "greeting", fallback: defaults?.greeting) }
		WriteRichText(field: WriteBinding(draft: draft, path: ["content"]), title: "Letter Body")
			.disabled(draft.isLocked)
		if structured {
			framing("Sign-off", key: "signOff", fallback: defaults?.signOff)
				.task(id: framingKey) {
					guard let letter = draft.document else { return }
					defaults = await LetterWords.framing(letter, renderer: renderer)
				}
		}
	}

	/// What the defaults depend on: the recipient's name, the letter's language and the sender's name.
	private var framingKey: [String] {
		[
			draft.document?["recipientName"]?.string ?? "",
			draft.document?[path: ["style", "metadata", "page", "locale"]]?.string ?? "",
			draft.document?[path: ["style", "basics", "name"]]?.string ?? "",
		]
	}

	private func framing(_ title: LocalizedStringKey, key: String, fallback: String?) -> some View {
		let custom = draft.document?[key]?.string
		return Section {
			TextField(title, text: Binding {
				custom ?? fallback ?? ""
			} set: { value in
				draft.update(coalesceKey: key) { $0[key] = .string(String(value.prefix(2_000))) }
			}, axis: .vertical)
			.lineLimit(1...6)
		} header: {
			HStack {
				Text(title)
				Spacer()
				if custom != nil {
					Button("Use Default") { draft.update(newStep: true) { $0[key] = .null } }
						.font(.footnote)
						.textCase(nil)
				}
			}
		} footer: {
			if key == "signOff" {
				Text("Clear the greeting or sign-off to omit it. Clearing the sign-off also removes the automatic signature.")
			}
		}
		.disabled(draft.isLocked)
	}
}

// MARK: Length

/// The word count against the 180 to 320 band most recruiters read, as a hint rather than a rule.
private struct LetterLengthSection: View {
	let html: String

	var body: some View {
		let words = LetterLength.countWords(html: html)
		let length = LetterLength(words: words)
		Section {
			Gauge(value: Double(min(words, LetterLength.scale)), in: 0...Double(LetterLength.scale)) {
				Text("\(words) words")
			}
			.gaugeStyle(.linearCapacity)
			.tint(length == .comfortable ? Color.accentColor : length == .empty ? Color.secondary : Color.orange)
			.accessibilityValue(Text("\(words) words"))
		} header: {
			HStack {
				Text("Length")
				Spacer()
				Text("\(words) words").monospacedDigit().textCase(nil)
			}
		} footer: {
			switch length {
			case .empty: Text("Most recruiters read 180–320 words.")
			case .short: Text("Short and direct. Fine if the posting asks for brevity.")
			case .comfortable: Text("A comfortable length, and it fits on one page.")
			case .long: Text("Getting long. Try cutting the least specific paragraph.")
			}
		}
	}
}

// MARK: Design

/// What the letter looks like, and where to change it.
private struct LetterDesignNote: View {
	let letter: JSONValue
	let openDesign: () -> Void

	private var summary: String {
		let metadata = letter[path: ["style", "metadata"]] ?? .object([:])
		let template = TemplateCatalog.named(metadata["template"]?.string)?.name
		let pairing = DesignPresets.fontPairing(metadata).flatMap { id in DesignPresets.fontPairings.first { $0.id == id }?.label }
		let accent = metadata[path: ["design", "colors", "primary"]]?.string
			.flatMap(DesignPresets.channels(rgba:))
			.map { DesignPresets.hex($0.0, $0.1, $0.2) }
			.flatMap { hex in DesignPresets.accents.first { $0.hex.caseInsensitiveCompare(hex) == .orderedSame }?.label }
		return [template, pairing.map { String(localized: "\($0) type") }, accent].compactMap(\.self).joined(separator: ", ")
	}

	var body: some View {
		Section("Design") {
			if letter["designLinked"]?.bool == true {
				Text("Matches the resume (\(summary)).")
			} else {
				Text("Its own design (\(summary)).")
			}
			Button("Change It in Design", systemImage: "paintpalette", action: openDesign)
		}
	}
}

extension Router {
	/// Pushes `route` onto the selected tab's stack (the builder is open in it).
	func push(_ route: Route) {
		switch tab {
		case .documents: documents.append(route)
		case .applications: applications.append(route)
		case .career: career.append(route)
		case .settings: settings.append(route)
		case .search: search.append(route)
		}
	}
}
