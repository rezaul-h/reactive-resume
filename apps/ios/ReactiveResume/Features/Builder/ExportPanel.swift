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
		let person = (isResume ? document[path: ["data", "basics", "name"]] : document[path: ["style", "basics", "name"]])?.string
		return ExportFileName.make(person: person ?? "", documentName: document["name"]?.string ?? "", letter: !isResume)
	}

	var body: some View {
		List {
			Section {
				TextField("File Name", text: Binding { fileName ?? defaultName } set: { fileName = $0 })
					.autocorrectionDisabled()
			} footer: {
				if !isResume { Text("Recruiters see this name. Your name plus “Cover Letter” works well.") }
			}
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
					HStack { ProgressView(); Text("Preparing…").foregroundStyle(.secondary) }
				}
			} footer: {
				if let failure { Label { Text(verbatim: failure) } icon: { Image(systemName: "exclamationmark.triangle") } }
			}
		}
		.task(id: [String(draft.changes), fileName ?? ""]) { await prepare() }
	}

	private func prepare() async {
		guard let document = draft.document else { return }
		try? await Task.sleep(for: .milliseconds(300))
		guard !Task.isCancelled else { return }
		working = true
		defer { working = false }
		let name = ExportFileName.sanitize(fileName ?? "").isEmpty ? defaultName : ExportFileName.sanitize(fileName ?? "")
		let directory = URL.temporaryDirectory.appending(path: "Export-\(draft.id)", directoryHint: .isDirectory)
		try? FileManager.default.removeItem(at: directory)
		try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
		func write(_ data: Data, _ file: String) throws -> URL {
			let url = directory.appending(path: file)
			try data.write(to: url, options: .atomic)
			return url
		}
		var made: [ExportFile] = []
		do {
			let source: RenderSource = isResume ? .resume(data: document["data"] ?? .null) : .letter(document)
			let pdf = try write(try await renderer.render(source).pdf, "\(name).pdf")
			made.append(.init(id: "pdf", title: "PDF", detail: "Looks exactly like the page. Use it for applications and email.", systemImage: "doc.richtext", urls: [pdf]))
			if !isResume, let pair = try await resumeWithLetter(document, letterPDF: pdf, write: write) {
				made.append(pair)
			}
			let data = isResume ? document["data"] ?? .null : try await renderer.composeLetter(document)
			made.append(.init(id: "docx", title: "Word", detail: "For portals or recruiters who ask for Word. Layout is simplified.", systemImage: "doc.text", urls: [try write(try await renderer.export("docx", data: data), "\(name).docx")]))
			made.append(.init(id: "odt", title: "OpenDocument", detail: "For LibreOffice and other open-source editors. Layout is simplified.", systemImage: "doc.text", urls: [try write(try await renderer.export("odt", data: data), "\(name).odt")]))
			made.append(.init(id: "md", title: "Markdown", detail: "Plain text with headings. Paste into application forms and notes.", systemImage: "text.alignleft", urls: [try write(Data(try await renderer.markdown(data: data).utf8), "\(name).md")]))
			// Letters: the server's letter document, which imports back as a letter (the web's JSON download).
			let json = isResume ? data : try await renderer.api.json("GET", "/cover-letters/\(draft.id.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? draft.id)/export")
			let pretty = try JSONSerialization.data(withJSONObject: JSONSerialization.jsonObject(with: json.data()), options: [.prettyPrinted, .sortedKeys])
			made.append(.init(
				id: "json",
				title: "JSON",
				detail: isResume
					? "Complete data backup. Imports back into Reactive Resume or JSON Resume tools."
					: "A backup of this letter. Imports back into Reactive Resume as a letter.",
				systemImage: "curlybraces",
				urls: [try write(pretty, "\(name).json")]
			))
			failure = nil
		} catch {
			failure = String(describing: error)
		}
		files = made
	}

	/// "Resume + letter": the linked resume (as saved on the server) and this letter as two PDFs named to match,
	/// First-Last-Resume.pdf and First-Last-Cover-Letter.pdf. Nil without a linked resume.
	private func resumeWithLetter(_ letter: JSONValue, letterPDF: URL, write: (Data, String) throws -> URL) async throws -> ExportFile? {
		guard let resumeID = letter["sourceResumeId"]?.string else { return nil }
		let resume = try await renderer.api.read(.resume, id: resumeID)
		let resumeName = ExportFileName.make(
			person: resume[path: ["data", "basics", "name"]]?.string ?? "",
			documentName: resume["name"]?.string ?? "",
			letter: false
		)
		let resumePDF = try write(try await renderer.render(.resume(data: resume["data"] ?? .null)).pdf, "\(resumeName).pdf")
		let letterName = ExportFileName.make(person: letter[path: ["style", "basics", "name"]]?.string ?? "", documentName: letter["name"]?.string ?? "", letter: true)
		let pairLetter = letterPDF.lastPathComponent == "\(letterName).pdf"
			? letterPDF
			: try write(try Data(contentsOf: letterPDF), "\(letterName).pdf")
		return .init(
			id: "both",
			title: "Resume + letter",
			detail: "This letter and “\(resume["name"]?.string ?? "")” as two PDFs, named to match.",
			systemImage: "doc.on.doc",
			urls: [resumePDF, pairLetter]
		)
	}
}
