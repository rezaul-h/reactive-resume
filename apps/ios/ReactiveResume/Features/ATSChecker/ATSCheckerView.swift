import ReactiveResumeKit
import SwiftUI
import UniformTypeIdentifiers

struct ATSCheckerView: View {
  var initialPDF: Data?
  @State private var loadedInitial = false
  @Environment(SessionModel.self) private var session
  @Environment(Router.self) private var router
  @State private var choosing = false
  @State private var pdf: Data?
  @State private var filename = "resume.pdf"
  @State private var posting = ""
  @State private var result: LocalAtsResult?
  @State private var report: JSONValue?
  @State private var fullText = ""
  @State private var error: String?
  @State private var localFailed = false
  @State private var serverConsent = false
  @State private var busy = false
  @State private var task: Task<Void, Never>?
  @State private var lens = "Report"
  @State private var usedServer = false

  private var api: DocumentAPI {
    session.drafts?.api ?? DocumentAPI(origin: session.server, credential: .anonymous)
  }
  var body: some View {
    Group {
      if busy {
        VStack(spacing: 16) {
          ProgressView("Reading and checking your PDF…")
          Button("Cancel") {
            task?.cancel()
            busy = false
          }
        }
      } else if result != nil || report != nil {
        VStack(spacing: 0) {
          Picker("Results View", selection: $lens) {
            ForEach(["Report", "Original", "As Read"], id: \.self) {
              Text(LocalizedStringKey($0)).tag($0)
            }
          }.pickerStyle(.segmented).padding()
          if lens == "Original", let pdf {
            PublicPDFView(data: pdf)
          } else if lens == "As Read" {
            ScrollView {
              Text(
                fullText.isEmpty
                  ? String(
                    localized:
                      "No text could be read from this file."
                  ) : fullText
              ).font(.body.monospaced()).textSelection(.enabled).padding()
            }
          } else {
            results
          }
        }
      } else {
        input
      }
    }
    .navigationTitle("ATS Checker")
    .navigationBarTitleDisplayMode(.inline)
    .fileImporter(isPresented: $choosing, allowedContentTypes: [.pdf]) { selection in
      if case .success(let url) = selection { pick(url) }
    }
    .confirmationDialog(
      "Check on the server?", isPresented: $serverConsent, titleVisibility: .visible
    ) {
      Button("Upload and Check") { run(server: true) }
    } message: {
      Text(
        "Local reading failed. This uploads your PDF and optional posting to the connected server. Files up to 25 MB, at most 30 pages; the server stores nothing. Continue only if you agree."
      )
    }
    .task {
      if !loadedInitial, let initialPDF {
        loadedInitial = true
        pdf = initialPDF
        run(server: false)
      }
    }
    .onDisappear { task?.cancel() }
  }
  private var input: some View {
    Form {
      Section {
        Text("See what software reads").font(.title2.bold())
        Text("Checked on your device. Nothing is uploaded. No AI provider is needed.")
        Button("Choose PDF", systemImage: "doc.badge.plus") { choosing = true }
        Button("Try a Sample") {
          task = Task {
            do {
              pdf = try await api.download(
                URL(string: session.server + "/templates/pdf/onyx.pdf")!
              )
              guard !Task.isCancelled else { return }
              filename = String(localized: "Sample resume.pdf")
              run(server: false)
            } catch {
              busy = false
              self.error = APIError(error).message
            }
          }
        }
      } footer: {
        Text("PDF only, up to 25 MB. At most 30 pages are checked.")
      }
      Section("Optional Job Posting") {
        TextField("Paste a job posting…", text: $posting, axis: .vertical).lineLimit(4...10)
          .onChange(of: posting) { _, value in posting = String(value.prefix(20_000)) }
      }
      if let error { Section { Text(error).foregroundStyle(.red) } }
      if localFailed {
        Section {
          Button("Use Server Check…") { serverConsent = true }
        } footer: {
          Text(
            "Your file stays on this device unless you explicitly choose server processing."
          )
        }
      }
    }
  }
  private var results: some View {
    Form {
      if let report {
        Section {
          let score = report["score"]?.number ?? 0
          Gauge(value: score, in: 0...100) {
            Text("Readability Score")
          } currentValueLabel: {
            Text("\(Int(score)) / 100")
          }
          Text(
            score >= 80
              ? "Reads cleanly"
              : score >= 50 ? "Mostly readable" : "Hard for software to read"
          ).font(.headline)
          Text(
            "\(Int(report["passedChecks"]?.number ?? 0)) of \(Int(report["applicableChecks"]?.number ?? 0)) checks pass."
          )
          if report[path: ["document", "truncated"]]?.bool == true {
            Text("Only the first 30 pages were checked.")
          }
          Text(
            "\(Int(report["skippedChecks"]?.number ?? 0)) checks skipped because the required data was unavailable."
          ).font(.footnote)
        } footer: {
          Text(
            "The score reflects how reliably text is extracted, not your chances of being shortlisted."
          )
        }
        let findings = (report["findings"]?.array ?? []) + (report["tips"]?.array ?? [])
        ForEach(
          ["parseability", "layout", "sections", "contact", "dates", "content"],
          id: \.self
        ) {
          category in
          let shown = findings.filter { $0["category"]?.string == category }
          if !shown.isEmpty {
            Section(category.capitalized) {
              ForEach(Array(shown.enumerated()), id: \.offset) {
                index, finding in
                let code = finding["code"]?.string ?? ""
                let message = PDFCheckMessages.all[code]
                DisclosureGroup {
                  Text(message?.1 ?? code)
                  if let snippet = finding[path: [
                    "evidence", "snippet",
                  ]]?.string {
                    Text(snippet).font(.footnote)
                      .foregroundStyle(.secondary)
                  }
                } label: {
                  Label(
                    "\(index + 1). \(message?.0 ?? code)",
                    systemImage: finding["severity"]?.string
                      == "tip"
                      ? "info.circle"
                      : "exclamationmark.circle")
                }
              }
            }
          }
        }
        if let jd = report["jd"], jd != .null {
          Section("Terms from the Posting · Not Scored") {
            Text(
              "\(Int(jd["matchedCount"]?.number ?? 0)) of \(Int(jd["totalTerms"]?.number ?? 0)) terms appear"
            )
            Text(
              "Not found: "
                + (jd["missingTerms"]?.array?.compactMap(\.string)
                  .joined(separator: ", ") ?? ""))
          }
        }
      } else {
        Section("As Software Reads It") {
          Text(
            "Local parser results are available. Full scoring requires the shared PDF checker engine update."
          )
          if let parser = result?.parser {
            LabeledContent(
              "Pages", value: "\(Int(parser["pageCount"]?.number ?? 0))")
            LabeledContent(
              "Words", value: "\(Int(parser["wordCount"]?.number ?? 0))")
          }
        }
      }
      Section {
        if session.library != nil, let pdf, pdf.count <= 10_000_000 {
          Button("Fix These in the Editor") { importFile(pdf) }
        } else if pdf != nil {
          Text(
            "Import supports files up to 10 MB. Start a blank resume or choose a smaller PDF."
          )
        }
        Button("Check Another File") {
          result = nil
          report = nil
          pdf = nil
          error = nil
        }
      } footer: {
        VStack(alignment: .leading) {
          Text(
            usedServer
              ? "Checked on the server; no file was stored."
              : "Checked locally. Nothing uploaded.")
          Text(
            "Importing into the editor uploads this PDF to your server to create a saved resume."
          )
        }
      }
      if let error { Section { Text(error).foregroundStyle(.red) } }
    }
  }
  private func pick(_ url: URL) {
    task?.cancel()
    busy = true
    task = Task {
      do {
        let bytes = try await Task.detached {
          let scoped = url.startAccessingSecurityScopedResource()
          defer { if scoped { url.stopAccessingSecurityScopedResource() } }
          let handle = try FileHandle(forReadingFrom: url)
          defer { try? handle.close() }
          return try handle.read(upToCount: 25_000_001) ?? Data()
        }.value
        guard !Task.isCancelled else { return }
        guard bytes.count <= 25_000_000 else {
          throw NativeCoreError.failed(
            "That file is too large to check. PDFs up to 25 MB work.")
        }
        guard bytes.starts(with: Data("%PDF-".utf8)) else {
          throw NativeCoreError.failed("That file couldn't be read as a PDF.")
        }
        pdf = bytes
        filename = url.lastPathComponent
        run(server: false)
      } catch {
        busy = false
        self.error = String(describing: error)
      }
    }
  }
  private func run(server: Bool) {
    guard let pdf else { return }
    busy = true
    error = nil
    localFailed = false
    usedServer = server
    task = Task {
      defer { if !Task.isCancelled { busy = false } }
      do {
        if server {
          let value = try await api.checkPDF(pdf, jobDescription: posting)
          guard !Task.isCancelled else { return }
          report = value
          fullText = value["fullText"]?.string ?? ""
        } else {
          let value = try await LocalAtsCheck.run(pdf: pdf, jobDescription: posting)
          guard !Task.isCancelled else { return }
          result = value
          report = value.report
          fullText = value.fullText
        }
      } catch {
        if !Task.isCancelled {
          self.error = String(describing: error)
          localFailed = !server
        }
      }
    }
  }
  private func importFile(_ pdf: Data) {
    busy = true
    task = Task {
      defer { busy = false }
      do {
        let id = try await api.importCheckedPDF(pdf)
        await session.library?.refresh()
        session.library?.markNew(kind: .resume, id: id)
        router.push(.document(kind: .resume, id: id, name: filename, panel: .check))
      } catch { self.error = APIError(error).message }
    }
  }
}
