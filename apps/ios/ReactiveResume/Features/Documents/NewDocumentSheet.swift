import ReactiveResumeKit
import SwiftUI
import UniformTypeIdentifiers

/// New: import a file, copy a resume for a job, start blank, a new letter or a sample. No name or tags are asked for
/// first; creating opens the document.
struct NewDocumentSheet: View {
	let library: DocumentLibrary
	/// Opens straight on Copy for a Job with this resume chosen (from a card's menu).
	var copySource: DocumentSummary?
	let onOpen: (Route) -> Void

	@Environment(\.dismiss) private var dismiss
	@State private var path: [Step] = []
	@State private var creating = false
	@State private var importing: String?
	@State private var importStage = DocumentLibrary.ImportStage.preparing
	@State private var importedRoute: Route?
	@State private var importedSections: Int?
	@State private var importID: UUID?
	@State private var importTask: Task<Void, Never>?
	@State private var failure: String?
	@State private var choosingFile = false

	enum Step: Hashable { case copyForJob }

	var body: some View {
		NavigationStack(path: $path) {
			List {
				if let importing {
					Section {
						HStack(spacing: 12) {
							ProgressView()
							VStack(alignment: .leading) {
								Text("Importing \(importing)…").lineLimit(2)
								Text(stageLabel).font(.caption).foregroundStyle(
									.secondary)
								ProgressView(
									value: Double(importStage.rawValue), total: 3)
							}
							Spacer()
							Button("Cancel") { cancelImport() }
						}
					}
				}
				if let importedRoute {
					Section {
						Label("Import Complete", systemImage: "checkmark.circle")
						if let importedSections {
							Text("Imported: \(importedSections) sections")
						}
						Button("Open Imported Document") { finish(importedRoute) }
					}
				}
				Section {
					Button {
						if importing == nil { choosingFile = true }
					} label: {
						choice(
							"Import a Resume",
							"PDF, Word, Reactive Resume or JSON Resume, or a LinkedIn export. Every section is filled in.",
							"square.and.arrow.down")
					}
					NavigationLink(value: Step.copyForJob) {
						choice(
							"Copy a Resume for a Job",
							"Start from one you have and link the application.",
							"doc.on.doc")
					}
					Button {
						create(.resume) { () async throws(APIError) -> String in
							try await library.createBlankResume(
								name: String(localized: "Untitled resume"))
						}
					} label: {
						choice(
							"Start Blank",
							"Opens the editor on your name. Nothing else to fill in first.",
							"doc.badge.plus")
					}
				}.disabled(importing != nil)
				Section {
					EmptyView()
				} footer: {
					if let failure {
						Label(failure, systemImage: "exclamationmark.triangle.fill")
							.foregroundStyle(.red)
					}
				}
				Section {
					Button {
						create(.letter) { () async throws(APIError) -> String in
							try await library.createLetter(
								name: String(localized: "Untitled letter"))
						}
					} label: {
						Label("New Cover Letter", systemImage: "envelope")
					}
					Button {
						create(.resume) { () async throws(APIError) -> String in
							try await library.createSampleResume(
								name: String(localized: "Sample resume"))
						}
					} label: {
						Label("Try with a Sample Resume", systemImage: "sparkles")
					}
				}
			}
			.disabled(creating)
			.navigationTitle("New Document")
			.navigationBarTitleDisplayMode(.inline)
			.toolbar {
				ToolbarItem(placement: .cancellationAction) {
					Button("Cancel", role: .cancel) {
						cancelImport()
						dismiss()
					}
				}
			}
			.navigationDestination(for: Step.self) { _ in
				CopyForJobView(library: library, initialSourceID: copySource?.documentID) { id, name in
					finish(.document(kind: .resume, id: id, name: name))
				}
			}
			.fileImporter(isPresented: $choosingFile, allowedContentTypes: Self.importTypes) { result in
				if case .success(let url) = result { startImport(url) }
			}
		}
		.presentationDetents([.medium, .large])
		.interactiveDismissDisabled(creating || importing != nil)
		.onAppear { if copySource != nil, path.isEmpty { path = [.copyForJob] } }
	}

	private var stageLabel: String {
		switch importStage {
		case .preparing: String(localized: "Preparing file")
		case .reading: String(localized: "Reading and importing sections")
		case .saving: String(localized: "Saving document")
		case .complete: String(localized: "Import complete")
		}
	}

	private static let importTypes: [UTType] = [
		.pdf, .json, .zip, UTType("org.openxmlformats.wordprocessingml.document") ?? .data,
	]

	private func choice(
		_ title: LocalizedStringKey, _ description: LocalizedStringKey, _ systemImage: String
	) -> some View {
		Label {
			VStack(alignment: .leading, spacing: 2) {
				Text(title).foregroundStyle(Color.primary)
				Text(description).font(.footnote).foregroundStyle(Color.secondary)
			}
		} icon: {
			Image(systemName: systemImage).symbolRenderingMode(.hierarchical)
		}
	}

	private func create(
		_ kind: DocumentSummary.Kind, _ action: @escaping () async throws(APIError) -> String
	) {
		guard importing == nil, !creating else { return }
		creating = true
		failure = nil
		Task {
			defer { creating = false }
			do throws(APIError) {
				let id = try await action()
				finish(
					.document(
						kind: kind, id: id,
						name: library.documents.first { $0.documentID == id }?.name ?? ""))
			} catch {
				failure = error.message
			}
		}
	}

	private func startImport(_ url: URL) {
		failure = nil
		importedRoute = nil
		importedSections = nil
		importStage = .preparing
		let id = UUID()
		importID = id
		importing = url.lastPathComponent
		importTask = Task {
			defer { if importID == id { importing = nil } }
			let data = await Task.detached(priority: .userInitiated) { () -> Data? in
				let scoped = url.startAccessingSecurityScopedResource()
				defer { if scoped { url.stopAccessingSecurityScopedResource() } }
				return try? Data(contentsOf: url)
			}.value
			guard let data, !Task.isCancelled else {
				if !Task.isCancelled { failure = String(localized: "The file couldn’t be opened.") }
				return
			}
			do throws(DocumentLibrary.ImportFailure) {
				let imported = try await library.importFile(
					data: data, filename: url.lastPathComponent,
					progress: { if importID == id { importStage = $0 } })
				guard !Task.isCancelled else { return }
				switch imported {
				case .resume(let id):
					importedRoute = .document(kind: .resume, id: id, name: name(of: id))
					if let data = try? await library.importedSectionCount(id: id) {
						importedSections = data
					}
				case .letter(let id):
					importedRoute = .document(kind: .letter, id: id, name: name(of: id))
				}
			} catch {
				if !Task.isCancelled {
					failure = error.message
				}
			}
		}
	}

	private func name(of id: String) -> String {
		library.documents.first { $0.documentID == id }?.name ?? ""
	}

	private func cancelImport() {
		importTask?.cancel()
		importTask = nil
		importID = nil
		importing = nil
	}

	private func finish(_ route: Route) {
		dismiss()
		onOpen(route)
	}
}

/// Pick a resume and a job; the copy is named from both and linked to the application.
private struct CopyForJobView: View {
	let library: DocumentLibrary
	let initialSourceID: String?
	let onCreated: (_ id: String, _ name: String) -> Void

	@State private var sourceID: String?
	@State private var jobID: String?
	@State private var name: String?
	@State private var applications: [JobApplication] = []
	@State private var loadError: APIError?
	@State private var failure: String?
	@State private var creating = false

	private var resumes: [DocumentSummary] {
		library.documents.filter { $0.kind == .resume }.sorted { $0.updatedAt > $1.updatedAt }
	}

	private var source: DocumentSummary? {
		resumes.first { $0.documentID == sourceID } ?? resumes.first
	}
	private var job: JobApplication? { applications.first { $0.id == jobID } }

	private var suggestedName: String {
		let base = source?.name.components(separatedBy: " — ").first ?? ""
		return job.map { "\(base) — \($0.company)" } ?? String(localized: "\(base) (copy)")
	}

	var body: some View {
		Form {
			if resumes.isEmpty {
				Text(
					"You don’t have a resume to copy yet. Import or create a resume first, then return to copy it for this job."
				)
				.foregroundStyle(.secondary)
			} else {
				Section("Start From") {
					Picker(
						"Resume",
						selection: Binding {
							source?.documentID
						} set: {
							sourceID = $0
							name = nil
						}
					) {
						ForEach(resumes) { resume in
							Text(verbatim: resume.name).tag(Optional(resume.documentID))
						}
					}
					.pickerStyle(.inline)
					.labelsHidden()
				}
				Section {
					Picker(
						"Job",
						selection: Binding {
							jobID
						} set: {
							jobID = $0
							name = nil
						}
					) {
						Text("No job yet").tag(String?.none)
						ForEach(applications) { application in
							Text(verbatim: "\(application.company) · \(application.role)")
								.tag(
									Optional(application.id))
						}
					}
				} header: {
					Text("For")
				} footer: {
					if let loadError {
						Label(loadError.message, systemImage: "exclamationmark.triangle")
					}
				}
				Section("Name") {
					TextField(
						suggestedName,
						text: Binding {
							name ?? suggestedName
						} set: {
							name = $0
						})
				}
				Section {
					Button("Create Copy") { Task { await create() } }
						.disabled(creating || source == nil)
				} footer: {
					if let failure {
						Label(failure, systemImage: "exclamationmark.triangle.fill")
							.foregroundStyle(.red)
					}
				}
			}
		}
		.navigationTitle("Copy for a Job")
		.navigationBarTitleDisplayMode(.inline)
		.task {
			if sourceID == nil { sourceID = initialSourceID }
			do throws(APIError) { applications = try await library.openApplications() } catch {
				loadError = error
			}
		}
	}

	private func create() async {
		guard let source else { return }
		creating = true
		defer { creating = false }
		let finalName = (name ?? suggestedName).trimmingCharacters(in: .whitespacesAndNewlines)
		do throws(APIError) {
			let id = try await library.copyForJob(
				resumeID: source.documentID, applicationID: job?.id,
				name: finalName.isEmpty ? nil : finalName)
			onCreated(id, finalName)
		} catch {
			failure = error.message
		}
	}
}
