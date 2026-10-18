import ReactiveResumeKit
import SwiftUI

struct PublicResumeView: View {
  let username: String
  let slug: String
  var origin: String? = nil
  var safetyActions: (any PublicSafetyActions)? = nil
  @Environment(SessionModel.self) private var session
  @Environment(Router.self) private var router
  @Environment(\.dismiss) private var dismiss
  @State private var api: DocumentAPI?
  @State private var safety: (any PublicSafetyActions)?
  @State private var resume: JSONValue?
  @State private var sections: [ReflowSection] = []
  @State private var pdf: Data?
  @State private var mode = "Text"
  @State private var password = ""
  @State private var needsPassword = false
  @State private var blocked = false
  @State private var loading = true
  @State private var busy = false
  @State private var unavailable = false
  @State private var error: String?
  @State private var report = false
  @State private var confirmBlock = false
  @State private var signIn = false
  @State private var export: PublicExport?
  @State private var exportDirectory: URL?

  private var server: String { origin ?? session.server }
  private var activeSlug: String { resume?["slug"]?.string ?? slug }
  private var path: String { "/resumes/\(encode(username))/\(encode(activeSlug))" }
  private var url: URL { URL(string: "\(server)/\(encode(username))/\(encode(activeSlug))")! }
  private var canUseSafety: Bool { session.state.isSignedIn && session.server == server }

  var body: some View {
    Group {
      if blocked {
        ContentUnavailableView(
          "Author Blocked", systemImage: "hand.raised",
          description: Text("Shared resumes from this author are hidden on this device."))
      } else if needsPassword {
        Form {
          Section {
            SecureField("Resume Password", text: $password).onSubmit { Task { await unlock() } }
            Button("Unlock Resume") { Task { await unlock() } }.disabled(password.isEmpty || busy)
          } header: {
            Text("This resume is password protected")
          }
          if let error { Section { Text(error).foregroundStyle(.red) } }
        }
      } else if unavailable {
        ContentUnavailableView(
          "This resume isn't shared right now.", systemImage: "doc.questionmark",
          description: Text("If someone sent you this link, ask them for a new one."))
      } else if let resume {
        VStack(spacing: 0) {
          Picker("Resume View", selection: $mode) {
            Text("Text").tag("Text")
            Text("PDF").tag("PDF")
          }
          .accessiblePickerStyle().padding()
          if let error {
            Text(error).font(.footnote).foregroundStyle(.secondary).padding(.horizontal)
          }
          if mode == "Text" {
            PublicReflowView(data: resume["data"] ?? .null, sections: sections)
          } else if let pdf {
            PublicPDFView(data: pdf)
          } else if busy {
            ProgressView().frame(maxHeight: .infinity)
          } else {
            ContentUnavailableView {
              Label("Couldn't Show the PDF", systemImage: "doc.questionmark")
            } actions: {
              Button("Try Again") { Task { await readPDF() } }
            }
          }
        }
        .toolbar {
          ToolbarItemGroup(placement: .bottomBar) {
            if resume["showDownloadButtons"]?.bool == true {
              Button("Download PDF", systemImage: "arrow.down.doc") { Task { await download() } }
                .disabled(busy)
            }
            ShareLink(item: url)
            Menu("Safety", systemImage: "ellipsis.circle") {
              Button("Report This Resume", systemImage: "flag") {
                if canUseSafety { report = true } else { signIn = true }
              }
              Button("Block Author", systemImage: "hand.raised", role: .destructive) {
                if canUseSafety { confirmBlock = true } else { signIn = true }
              }
            }
          }
        }
      } else if loading {
        ProgressView()
      } else {
        ContentUnavailableView {
          Label("Couldn't Open Resume", systemImage: "wifi.slash")
        } description: {
          Text(error ?? "Try again when you're online.")
        } actions: {
          Button("Try Again") { Task { await load() } }
        }
      }
    }
    .navigationTitle(resume?["name"]?.string ?? String(localized: "Public Resume"))
    .navigationBarTitleDisplayMode(.inline)
    .task(id: server + username + slug) { await setup() }
    .task(id: mode) { if mode == "PDF", pdf == nil { await readPDF() } }
    .sheet(isPresented: $report) { PublicReportSheet(url: url, safety: safety) }
    .sheet(item: $export, onDismiss: cleanExport) { item in
      PublicExportSheet(url: item.url) { completed in
        if completed, let api {
          Task { _ = try? await api.json("POST", path + "/statistics/download") }
        }
      }
    }
    .confirmationDialog("Block this author?", isPresented: $confirmBlock, titleVisibility: .visible)
    {
      Button("Block Author", role: .destructive) {
        Task {
          do {
            guard let safety else { return }
            try await safety.block(username: username)
            blocked = true
            resume = nil
            pdf = nil
            sections = []
          } catch { self.error = APIError(error).message }
        }
      }
    } message: {
      Text("All their shared resumes will be hidden on this device for this account and server.")
    }
    .alert("Sign In for Safety Actions", isPresented: $signIn) {
      Button("Cancel", role: .cancel) {}
      if !session.state.isSignedIn {
        Button("Sign In") {
          router.pendingPublicLink = Router.PublicLink(
            origin: server, username: username, slug: activeSlug)
          session.targetServer = server
          dismiss()
        }
      }
    } message: {
      Text(
        "Sign in to this resume's server to report content or block its author. Public reading stays available without an account."
      )
    }
    .onDisappear(perform: cleanExport)
  }

  private func setup() async {
    api = DocumentAPI(origin: server, credential: .anonymous).publicReader()
    if canUseSafety, let account = session.state.publicAccountScope,
      let signedAPI = session.drafts?.api
    {
      safety = safetyActions ?? LocalPublicSafetyActions(api: signedAPI, scope: account)
      blocked = await safety?.isBlocked(username: username) ?? false
    }
    if !blocked { await load() }
  }
  private func load() async {
    guard let api else { return }
    loading = true
    error = nil
    unavailable = false
    defer { loading = false }
    do {
      let value = try await api.json("GET", path)
      guard !Task.isCancelled else { return }
      resume = value
      needsPassword = false
      sections = try await ResumeReflow.sections(
        data: value["data"] ?? .null, renderer: DocumentRenderer(api: api))
    } catch { handle(error) }
  }
  private func unlock() async {
    guard let api else { return }
    busy = true
    defer { busy = false }
    do {
      let accepted = try await api.json(
        "POST", path + "/password/verify", body: .object(["password": .string(password)]))
      guard accepted.bool == true else {
        error = String(localized: "Incorrect password. Try again.")
        return
      }
      password = ""
      await load()
    } catch { handle(error) }
  }
  @discardableResult private func readPDF() async -> Bool {
    guard let api, resume != nil, !blocked else { return false }
    busy = true
    defer { busy = false }
    do {
      pdf = try await api.download(
        URL(string: "\(server)/api/resumes/\(encode(username))/\(encode(activeSlug))/pdf")!)
      return true
    } catch {
      handle(error)
      return false
    }
  }
  private func download() async {
    guard await readPDF() else { return }
    guard let pdf, !needsPassword, !blocked else { return }
    do {
      let url = try await Task.detached {
        let directory = FileManager.default.temporaryDirectory.appending(
          path: "public-" + UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let url = directory.appending(path: "resume.pdf")
        try pdf.write(to: url)
        return url
      }.value
      if let old = export {
        Task.detached {
          try? FileManager.default.removeItem(at: old.url.deletingLastPathComponent())
        }
      }
      exportDirectory = url.deletingLastPathComponent()
      export = PublicExport(url: url)
    } catch { self.error = APIError(error).message }
  }
  private func cleanExport() {
    if let directory = exportDirectory {
      exportDirectory = nil
      Task.detached { try? FileManager.default.removeItem(at: directory) }
    }
  }
  private func handle(_ error: any Error) {
    let error = APIError(error)
    if case .server(let failure) = error {
      if failure.code == "INVALID_PASSWORD" {
        self.error = String(localized: "Incorrect password. Try again.")
        return
      }
      if failure.code == "NEED_PASSWORD" {
        needsPassword = true
        resume = nil
        pdf = nil
        sections = []
        return
      }
      if [403, 404].contains(failure.status) {
        unavailable = true
        resume = nil
        pdf = nil
        return
      }
    }
    self.error = error.message
  }
  private func encode(_ value: String) -> String {
    value.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? ""
  }
}

extension SessionState {
  var publicAccountScope: String? {
    if case .signedIn(let account) = self { account.scope } else { nil }
  }
}

private struct PublicReportSheet: View {
  let url: URL
  let safety: (any PublicSafetyActions)?
  @Environment(\.dismiss) private var dismiss
  @State private var reason = "other"
  @State private var note = ""
  @State private var busy = false
  @State private var error: String?
  var body: some View {
    NavigationStack {
      Form {
        Section {
          Text(
            "Only this resume's URL, your reason and note are sent privately to the server operator. No report is sent to an AI provider."
          )
          Text(url.absoluteString).font(.footnote).textSelection(.enabled)
          Picker("Reason", selection: $reason) {
            Text("Hate or harassment").tag("hate")
            Text("Sexual content").tag("sexual")
            Text("Violence").tag("violence")
            Text("Dangerous content").tag("dangerous")
            Text("Other").tag("other")
          }
          TextField("Optional Note", text: $note, axis: .vertical).onChange(of: note) { _, value in
            note = value.prefixUTF16(1000)
          }
          if let error { Text(error).foregroundStyle(.red) }
        }
      }
      .navigationTitle("Report Resume")
      .toolbar {
        ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
        ToolbarItem(placement: .confirmationAction) {
          Button("Send Report") {
            Task {
              guard let safety else { return }
              busy = true
              defer { busy = false }
              do {
                try await safety.report(url: url, reason: reason, note: note)
                dismiss()
              } catch { self.error = APIError(error).message }
            }
          }.disabled(busy || safety == nil)
        }
      }
    }
  }
}
