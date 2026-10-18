import ReactiveResumeKit
import SwiftUI
import UniformTypeIdentifiers

struct AccountDataView: View {
  @Environment(SessionModel.self) private var session
  @State private var context: SettingsContext
  init(context: SettingsContext = SettingsContext()) { _context = State(initialValue: context) }
  @State private var busy = false
  @State private var message: String?
  @State private var document: SettingsExport?
  @State private var exporting = false
  var body: some View {
    Form {
      Section {
        Button("Export Everything", systemImage: "square.and.arrow.up") {
          Task {
            busy = true
            message = nil
            defer { busy = false }
            do {
              context.connect(session)
              guard let api = context.api else { throw APIError.sessionExpired }
              document = SettingsExport(data: try await api.exportAccount())
              exporting = true
            } catch { message = APIError(error).message }
          }
        }.disabled(busy)
        if busy { ProgressView() }
      } header: {
        Text("Your Data")
      } footer: {
        Text(
          "All account data, documents, applications, career records and conversations as JSON. Attachments remain references."
        )
      }
      SettingsActionError(message: message)
      Section {
        SettingsWebLink(
          title: "Delete Account", path: "/dashboard/settings/account?deleteAccount=true",
          destructive: true)
      } footer: {
        Text(
          "Permanently removes everything. Export first if you want a copy. Account deletion opens in a browser sheet."
        )
      }
    }.navigationTitle("Account Data").navigationBarTitleDisplayMode(.inline)
      .fileExporter(
        isPresented: $exporting, document: document, contentType: .json,
        defaultFilename: "reactive-resume-account"
      ) { result in
        if case .failure(let error) = result { message = error.localizedDescription }
        document = nil
      }
  }
}
private nonisolated struct SettingsExport: FileDocument {
  static var readableContentTypes: [UTType] { [.json] }
  let data: Data
  init(data: Data) { self.data = data }
  init(configuration: ReadConfiguration) throws {
    data = configuration.file.regularFileContents ?? Data()
  }
  func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
    FileWrapper(regularFileWithContents: data)
  }
}

struct APIKeysView: View {
  @State private var context: SettingsContext
  init(context: SettingsContext = SettingsContext()) { _context = State(initialValue: context) }
  var body: some View {
    SettingsPage<SettingsKeyList, _>(title: "API Keys", resource: .apiKeys) {
      list, api, reload in
      Section {
        SettingsWebLink(title: "Create API Key", path: "/dashboard/settings/ai")
      } footer: {
        Text(
          "For scripts, extensions and MCP clients. Keys act as you and can read and edit your documents. Creation opens in a browser sheet."
        )
      }
      let keys = list.apiKeys.filter {
        $0.enabled
          && ($0.expiresAt.flatMap { SettingsDate.parse($0) }.map { $0 > Date() }
            ?? ($0.expiresAt == nil))
      }.sorted { $0.createdAt > $1.createdAt }
      if keys.isEmpty {
        Section {
          ContentUnavailableView(
            "No API Keys", systemImage: "key",
            description: Text("Create a key in web settings to connect a script or MCP client."))
        }
      }
      ForEach(keys) { key in APIKeyRow(key: key, api: api, reload: reload) }
    }.environment(context)
  }
}
private struct APIKeyRow: View {
  let key: SettingsKey
  let api: SettingsAPI
  let reload: () async -> Void
  @State private var deleting = false
  @State private var busy = false
  @State private var message: String?
  var body: some View {
    Section {
      LabeledContent("Name", value: key.name ?? "Unnamed Key")
      if let start = key.start { Text(start + "…").font(.body.monospaced()) }
      LabeledContent("Created", value: String(key.createdAt.prefix(10)))
      LabeledContent("Last Used", value: key.lastRequest.map { String($0.prefix(10)) } ?? "Never")
      LabeledContent("Expires", value: key.expiresAt.map { String($0.prefix(10)) } ?? "Never")
      Button("Delete Key", role: .destructive) { deleting = true }.disabled(busy)
      if busy { ProgressView() }
      if let message { Text(message).foregroundStyle(.secondary) }
    }.confirmationDialog(
      "Delete this API key? Apps using it stop working immediately. This cannot be undone.",
      isPresented: $deleting, titleVisibility: .visible
    ) {
      Button("Delete Key", role: .destructive) {
        Task {
          busy = true
          defer { busy = false }
          do {
            try await api.deleteKey(id: key.id)
            await reload()
          } catch { message = APIError(error).message }
        }
      }
    }
  }
}

struct DeveloperSettingsView: View {
  @Environment(SessionModel.self) private var session
  @State private var copied = false
  var body: some View {
    Form {
      Section {
        SettingsWebLink(title: "Manage Connected Applications", path: "/dashboard/settings/ai")
      } header: {
        Text("Connected Applications")
      } footer: {
        Text(
          "Revoke an application's access to your account. This server exposes consent management in browser settings."
        )
      }
      Section {
        Text(session.server + "/mcp").font(.body.monospaced()).textSelection(.enabled)
        Button(
          copied ? "Copied" : "Copy Address",
          systemImage: copied ? "checkmark" : "document.on.document"
        ) {
          UIPasteboard.general.string = session.server + "/mcp"
          copied = true
        }
        Link(
          "Setup Guide",
          destination: URL(string: "https://docs.rxresu.me/guides/using-the-mcp-server")!)
      } header: {
        Text("MCP Server")
      } footer: {
        Text("Let AI clients like Claude or Cursor read and edit your resumes, using an API key.")
      }
      Section {
        NavigationLink {
          WebAccessView()
        } label: {
          Text("Web Access & Job Search")
        }
      } footer: {
        Text(
          "Integrations and job search use the web access connection in AI & developer settings.")
      }
    }.navigationTitle("Connected Apps & MCP").navigationBarTitleDisplayMode(.inline)
  }
}

struct WebAccessView: View {
  @State private var context: SettingsContext
  init(context: SettingsContext = SettingsContext()) { _context = State(initialValue: context) }
  var body: some View {
    SettingsPage<SettingsWebStatus, _>(title: "Web Access", resource: .webAccess) {
      status, api, reload in
      WebAccessFields(status: status, api: api, reload: reload)
    }.environment(context)
  }
}
private struct WebAccessFields: View {
  let status: SettingsWebStatus
  let api: SettingsAPI
  let reload: () async -> Void
  @State private var provider = "firecrawl"
  @State private var key = ""
  @State private var editing = false
  @State private var busy = false
  @State private var deleting = false
  @State private var message: String?
  @State private var test: SettingsWebTest?
  var body: some View {
    Section {
      Label("Built-in Reader Active", systemImage: "checkmark.circle")
      Text(
        "Reads supported public job pages. No account needed. Saving and preparing jobs works without a connection."
      )
    }
    Section {
      LabeledContent(
        "Connection",
        value: status.managed
          ? "Managed by Server" : status.configured ? "Connection Saved" : "Optional")
      if let provider = status.provider { LabeledContent("Provider", value: provider.capitalized) }
      Text(
        "Search from Applications and the assistant, and read pages the built-in reader can't. One service covers both."
      )
      if status.configured {
        Button("Test Connection") { run("POST", suffix: "/tests") }
        if status.canSave && !status.managed {
          Button("Change Connection") { editing = true }
          Button("Remove Connection", role: .destructive) { deleting = true }
        }
      } else if status.canSave {
        Button("Connect a Service") { editing = true }
      }
      if !status.canSave && !status.managed {
        Text(
          "Ask your server administrator to enable credential encryption or configure a shared web connection."
        )
      }
      if status.managed {
        Text(
          "Search and reading are set up for everyone here. Ask your administrator about changes.")
      }
    }.disabled(busy)
    if editing && status.canSave && !status.managed {
      Section {
        Picker("Provider", selection: $provider) {
          Text("Firecrawl").tag("firecrawl")
          Text("Tavily").tag("tavily")
          Text("Exa").tag("exa")
        }
        SecureField("API Key", text: $key).textInputAutocapitalization(.never)
          .autocorrectionDisabled()
        Button("Save Connection") { run("PUT") }.disabled(
          key.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || key.utf16.count > 2000)
        Button("Cancel", role: .cancel) {
          editing = false
          key = ""
        }
      } footer: {
        Text("Your key is stored encrypted and used only for your requests.")
      }.disabled(busy)
    }
    if busy { Section { ProgressView() } }
    if let test {
      Section("Connection Test") {
        Label(
          test.search.success ? "Search Works" : "Search Failed",
          systemImage: test.search.success ? "checkmark.circle" : "exclamationmark.triangle")
        if let error = test.search.error { Text(failureMessage(error)) }
        Label(
          test.read.success ? "Reading Works" : "Enhanced Reading Failed",
          systemImage: test.read.success ? "checkmark.circle" : "exclamationmark.triangle")
        if let error = test.read.error { Text(failureMessage(error)) }
        Text("The built-in reader remains active. Only this service was tested.")
      }
    }
    SettingsActionError(message: message)
      .task { provider = status.provider ?? "firecrawl" }
      .onDisappear { key = "" }
      .confirmationDialog(
        "Remove this web connection? The built-in reader remains active.", isPresented: $deleting,
        titleVisibility: .visible
      ) { Button("Remove Connection", role: .destructive) { run("DELETE") } }
  }
  private func failureMessage(_ code: String) -> String {
    switch code {
    case "auth": String(localized: "The service rejected the credentials.")
    case "quota": String(localized: "The service quota is exhausted.")
    case "timeout": String(localized: "The service did not respond in time.")
    case "rate-limit": String(localized: "Too many requests. Try again later.")
    default: String(localized: "The service is unavailable or does not support this operation.")
    }
  }
  private func run(_ method: String, suffix: String = "") {
    Task {
      busy = true
      message = nil
      test = nil
      defer { busy = false }
      do {
        if method == "PUT" {
          try await api.saveWebAccess(
            provider: provider, apiKey: key.trimmingCharacters(in: .whitespacesAndNewlines))
          key = ""
          editing = false
        } else {
          if method == "POST" {
            test = try await api.testWebAccess()
          } else {
            try await api.deleteWebAccess()
          }
        }
        await reload()
      } catch { message = APIError(error).message }
    }
  }
}

private enum SettingsDate {
  static func parse(_ value: String) -> Date? {
    let formatter = ISO8601DateFormatter()
    formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
    if let date = formatter.date(from: value) { return date }
    formatter.formatOptions = [.withInternetDateTime]
    return formatter.date(from: value)
  }
}
