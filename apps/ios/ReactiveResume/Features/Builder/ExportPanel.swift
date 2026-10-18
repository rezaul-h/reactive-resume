import ReactiveResumeKit
import SwiftUI
import UniformTypeIdentifiers

/// Export on the device: PDF from the native core, DOCX and ODT through the core's exporters, JSON and Markdown.
/// Files are made when the panel opens, then shared with the system share sheet (Save to Files, AirDrop, Mail…).
struct ExportPanel: View {
	let draft: DraftSession
	let renderer: DocumentRenderer
	@State private var files: [ExportFile] = []
	@State private var failure: String?
	@State private var working = false

	struct ExportFile: Identifiable {
		let id: String
		let title: LocalizedStringKey
		let systemImage: String
		let url: URL
	}

	var body: some View {
		List {
			Section {
				ForEach(files) { file in
					ShareLink(item: file.url) {
						Label(file.title, systemImage: file.systemImage)
					}
				}
				if working {
					HStack { ProgressView(); Text("Preparing…").foregroundStyle(.secondary) }
				}
			} footer: {
				if let failure { Label { Text(verbatim: failure) } icon: { Image(systemName: "exclamationmark.triangle") } }
			}
		}
		.task(id: draft.changes) { await prepare() }
	}

	private func prepare() async {
		guard let document = draft.document else { return }
		try? await Task.sleep(for: .milliseconds(300))
		guard !Task.isCancelled else { return }
		working = true
		defer { working = false }
		let name = (document["name"]?.string ?? "Document").replacingOccurrences(of: "/", with: "-")
		let directory = URL.temporaryDirectory.appending(path: "Export-\(draft.id)", directoryHint: .isDirectory)
		try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
		func write(_ data: Data, _ ext: String) throws -> URL {
			let url = directory.appending(path: "\(name).\(ext)")
			try data.write(to: url, options: .atomic)
			return url
		}
		var made: [ExportFile] = []
		do {
			let isResume = draft.kind == .resume
			let source: RenderSource = isResume ? .resume(data: document["data"] ?? .null) : .letter(document)
			made.append(.init(id: "pdf", title: "PDF", systemImage: "doc.richtext", url: try write(try await renderer.render(source).pdf, "pdf")))
			let data = isResume ? document["data"] ?? .null : try await renderer.composeLetter(document)
			made.append(.init(id: "docx", title: "Word (DOCX)", systemImage: "doc.text", url: try write(try await renderer.export("docx", data: data), "docx")))
			made.append(.init(id: "odt", title: "OpenDocument (ODT)", systemImage: "doc.text", url: try write(try await renderer.export("odt", data: data), "odt")))
			if isResume {
				made.append(.init(id: "md", title: "Markdown", systemImage: "text.alignleft", url: try write(Data(try await renderer.markdown(data: data).utf8), "md")))
			}
			let json = try JSONSerialization.data(withJSONObject: JSONSerialization.jsonObject(with: (isResume ? data : document).data()), options: [.prettyPrinted, .sortedKeys])
			made.append(.init(id: "json", title: "JSON", systemImage: "curlybraces", url: try write(json, "json")))
			failure = nil
		} catch {
			failure = String(describing: error)
		}
		files = made
	}
}
