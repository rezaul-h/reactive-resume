import ReactiveResumeKit
import SwiftUI
import UniformTypeIdentifiers

/// Export on the device: PDF from the native core, DOCX and ODT through the core's exporters, Markdown and JSON.
/// Letters also offer their resume with them (two PDFs named to match), as the web's Download tab. Files are made
/// when the panel opens, then shared with the system share sheet (Save to Files, AirDrop, Mail…).
struct ExportPanel: View {
	let draft: DraftSession
	let renderer: DocumentRenderer
	@State private var files: [ExportFile] = []
	@State private var failure: String?
	@State private var working = false
	@State private var fileName: String?
	@State private var linkedLetter: JSONValue?
	@State private var withLetter = false
	@State private var pairFailure: String?
	@State private var workspace: ExportWorkspace?
	@State private var preparation = UUID()

	struct ExportFile: Identifiable {
		let id: String
		let title: LocalizedStringKey
		let detail: LocalizedStringKey
		let systemImage: String
		let urls: [URL]
	}

	private var isResume: Bool { draft.kind == .resume }

	/// "First-Last-Resume" / "First-Last-Cover-Letter", from the name on the page.
	private var defaultName: String {
		let document = draft.document ?? .object([:])
		let person =
			(isResume
			? document[path: ["data", "basics", "name"]] : document[path: ["style", "basics", "name"]])?
			.string
		return ExportFileName.make(
			person: person ?? "", documentName: document["name"]?.string ?? "", letter: !isResume)
	}

	var body: some View {
		List {
			Section {
				TextField(
					"File Name",
					text: Binding {
						fileName ?? defaultName
					} set: {
						fileName = $0
					}
				)
				.autocorrectionDisabled()
			} footer: {
				if !isResume {
					Text("Recruiters see this name. Your name plus “Cover Letter” works well.")
				}
			}
			if isResume, let linkedLetter {
				Section {
					Toggle("Also Download the Cover Letter", isOn: $withLetter)
				} footer: {
					Text(verbatim: linkedLetter["name"]?.string ?? "")
				}
			}
			if let pairFailure { Section { Text(verbatim: pairFailure).foregroundStyle(.red) } }
			Section {
				ForEach(files) { file in
					ShareLink(items: file.urls) {
						Label {
							Text(file.title)
							Text(file.detail)
						} icon: {
							Image(systemName: file.systemImage)
						}
					}
				}
				if working {
					HStack {
						ProgressView()
						Text("Preparing…").foregroundStyle(.secondary)
					}
				}
			} footer: {
				if let failure {
					Label {
						Text(verbatim: failure)
					} icon: {
						Image(systemName: "exclamationmark.triangle")
					}
				}
			}
		}
		.onDisappear {
			let current = workspace
			Task { await current?.clear() }
		}
		.task(id: draft.document?["applicationId"]) { await loadLinkedLetter() }
		.task(id: [
			String(draft.changes), fileName ?? "", String(withLetter), linkedLetter?["id"]?.string ?? "",
		]) { await prepare() }
	}

	private func prepare() async {
		guard let document = draft.document else { return }
		let token = UUID()
		preparation = token
		files = []
		working = true
		defer { if preparation == token { working = false } }
		do { try await Task.sleep(for: .milliseconds(300)) } catch { return }
		guard !Task.isCancelled else { return }
		let name =
			ExportFileName.sanitize(fileName ?? "").isEmpty
			? defaultName : ExportFileName.sanitize(fileName ?? "")
		let output = ExportWorkspace()
		func write(_ data: Data, _ file: String) async throws -> URL {
			try await output.write(data, name: file)
		}

		var made: [ExportFile] = []
		do {
			let source: RenderSource =
				isResume ? .resume(data: document["data"] ?? .null) : .letter(document)
			let pdf = try await write(try await renderer.render(source).pdf, "\(name).pdf")
			made.append(
				.init(
					id: "pdf", title: "PDF",
					detail: "Looks exactly like the page. Use it for applications and email.",
					systemImage: "doc.richtext", urls: [pdf]))
			if !isResume, let pair = try await resumeWithLetter(document, letterPDF: pdf, write: write) {
				made.append(pair)
			}
			let data = isResume ? document["data"] ?? .null : try await renderer.composeLetter(document)
			made.append(
				.init(
					id: "docx", title: "Word",
					detail: "For portals or recruiters who ask for Word. Layout is simplified.",
					systemImage: "doc.text",
					urls: [
						try await write(
							try await renderer.export("docx", data: data), "\(name).docx")
					]
				))
			made.append(
				.init(
					id: "odt", title: "OpenDocument",
					detail: "For LibreOffice and other open-source editors. Layout is simplified.",
					systemImage: "doc.text",
					urls: [
						try await write(
							try await renderer.export("odt", data: data), "\(name).odt")
					]))
			made.append(
				.init(
					id: "md", title: "Markdown",
					detail: "Plain text with headings. Paste into application forms and notes.",
					systemImage: "text.alignleft",
					urls: [
						try await write(
							Data(try await renderer.markdown(data: data).utf8), "\(name).md"
						)
					]))
			// Letters: the server's letter document, which imports back as a letter (the web's JSON download).
			let json =
				isResume
				? data
				: try await renderer.api.json(
					"GET",
					"/cover-letters/\(draft.id.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? draft.id)/export"
				)
			let pretty = try JSONSerialization.data(
				withJSONObject: JSONSerialization.jsonObject(with: json.data()),
				options: [.prettyPrinted, .sortedKeys])
			made.append(
				.init(
					id: "json",
					title: "JSON",
					detail: isResume
						? "Complete data backup. Imports back into Reactive Resume or JSON Resume tools."
						: "A backup of this letter. Imports back into Reactive Resume as a letter.",
					systemImage: "curlybraces",
					urls: [try await write(pretty, "\(name).json")]
				))
			failure = nil
		} catch {
			failure = String(describing: error)
		}
		if isResume, withLetter, let letter = linkedLetter {
			do {
				let letterName = ExportFileName.make(
					person: letter[path: ["style", "basics", "name"]]?.string ?? "",
					documentName: letter["name"]?.string ?? "", letter: true)
				let data = try await renderer.composeLetter(letter)
				var paired: [ExportFile] = []
				for file in made {
					let bytes: Data
					switch file.id {
					case "pdf": bytes = try await renderer.render(.letter(letter)).pdf
					case "docx", "odt": bytes = try await renderer.export(file.id, data: data)
					case "md": bytes = Data(try await renderer.markdown(data: data).utf8)
					case "json":
						bytes = try await renderer.api.json(
							"GET",
							"/cover-letters/"
								+ DocumentAPI.component(letter["id"]?.string ?? "")
								+ "/export"
						).data()
					default: continue
					}
					let url = try await write(bytes, "\(letterName).\(file.id)")
					paired.append(
						.init(
							id: file.id, title: file.title,
							detail: "Resume and cover letter, shared together.",
							systemImage: "doc.on.doc", urls: file.urls + [url]))
				}
				made = paired
			} catch {
				// Never label a partial pair as complete.
				made = []
				failure = APIError(error).message
			}
		}
		guard !Task.isCancelled, preparation == token else {
			await output.clear()
			return
		}
		let previous = workspace
		workspace = output
		files = made
		await previous?.clear()
	}

	private func loadLinkedLetter() async {
		guard isResume else { return }
		do {
			let applications = try await renderer.api.json("GET", "/applications").array ?? []
			let linked = applications.first {
				$0["coverLetterId"]?.string != nil
					&& ($0["id"] == draft.document?["applicationId"]
						|| $0["resumeId"]?.string == draft.id)
			}
			if let id = linked?["coverLetterId"]?.string {
				linkedLetter = try await renderer.api.read(.letter, id: id)
			} else {
				linkedLetter = nil
				withLetter = false
			}
			pairFailure = nil
		} catch { pairFailure = APIError(error).message }
	}

	/// "Resume + letter": the linked resume (as saved on the server) and this letter as two PDFs named to match,
	/// First-Last-Resume.pdf and First-Last-Cover-Letter.pdf. Nil without a linked resume.
	private func resumeWithLetter(
		_ letter: JSONValue, letterPDF: URL, write: (Data, String) async throws -> URL
	) async throws -> ExportFile? {
		guard let resumeID = letter["sourceResumeId"]?.string else { return nil }
		let resume = try await renderer.api.read(.resume, id: resumeID)
		let resumeName = ExportFileName.make(
			person: resume[path: ["data", "basics", "name"]]?.string ?? "",
			documentName: resume["name"]?.string ?? "",
			letter: false
		)
		let resumePDF = try await write(
			try await renderer.render(.resume(data: resume["data"] ?? .null)).pdf, "\(resumeName).pdf")
		let letterName = ExportFileName.make(
			person: letter[path: ["style", "basics", "name"]]?.string ?? "",
			documentName: letter["name"]?.string ?? "", letter: true)
		let pairLetter =
			letterPDF.lastPathComponent == "\(letterName).pdf"
			? letterPDF
			: try await write(try await outputRead(letterPDF), "\(letterName).pdf")
		return .init(
			id: "both",
			title: "Resume + letter",
			detail: "This letter and “\(resume["name"]?.string ?? "")” as two PDFs, named to match.",
			systemImage: "doc.on.doc",
			urls: [resumePDF, pairLetter]
		)
	}
}

/// Each preparation owns a distinct directory; canceled renders cannot replace another export's files.
private actor ExportWorkspace {
	private let directory = URL.temporaryDirectory.appending(
		path: "Export-" + UUID().uuidString, directoryHint: .isDirectory)
	func write(_ data: Data, name: String) throws -> URL {
		try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
		let url = directory.appending(path: name)
		try data.write(to: url, options: .atomic)
		return url
	}
	func clear() { try? FileManager.default.removeItem(at: directory) }
}
@concurrent private func outputRead(_ url: URL) async throws -> Data { try Data(contentsOf: url) }
