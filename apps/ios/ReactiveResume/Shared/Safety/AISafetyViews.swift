import ReactiveResumeKit
import SwiftUI
import UIKit

extension SessionModel {
  var aiAPI: DocumentAPI? { drafts?.api }
  var accountScope: String? {
    if case .signedIn(let account) = state { account.scope } else { nil }
  }
}

/// Present stock SwiftUI consent sheet above current feature sheets, including file/letter editors.
struct AIConsentPresenter: ViewModifier {
  @Environment(SessionModel.self) private var session
  @State private var presented: UIViewController?
  func body(content: Content) -> some View {
    content
      .task(id: session.accountScope) { AIConsent.shared.connect(scope: session.accountScope) }
      .onChange(of: AIConsent.shared.request?.id) { _, _ in present() }
  }
  private func present() {
    presented?.dismiss(animated: false)
    presented = nil
    guard let request = AIConsent.shared.request else { return }
    var controller = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
      .flatMap(\.windows).first(where: \.isKeyWindow)?.rootViewController
    while let next = controller?.presentedViewController { controller = next }
    guard let controller else {
      AIConsent.shared.resolve(false)
      return
    }
    let sheet = UIHostingController(rootView: AIConsentSheet(request: request))
    sheet.modalPresentationStyle = .pageSheet
    sheet.isModalInPresentation = true
    presented = sheet
    controller.present(sheet, animated: true)
  }
}
struct AIConsentSheet: View {
  let request: AIConsent.Request
  var body: some View {
    NavigationStack {
      Form {
        Section("Destination") {
          LabeledContent("Server", value: request.server)
          LabeledContent("AI Provider", value: request.provider)
        }
        Section("Data Sharing") {
          if request.operation == "/career/voice/transcribe" {
            Text(
              "Your recording may contain personal information. This operation uploads it through the selected server to the named transcription provider. The server saves the transcript, never the recording."
            )
          } else if request.operation == "/career/voice/speak" {
            Text(
              "The question text may contain personal information. This operation sends it through the selected server to the named speech provider to generate spoken audio."
            )
          } else {
            Text(
              "Your request and relevant resume, letter, posting, application, career knowledge, conversation history and attachments can contain personal information. This operation sends data through your server to this provider, according to the feature and context you selected."
            )
            Text(
              "If web access is used, links and search terms also go to the configured web search service and the sites being read."
            )
          }
          if request.scheduled {
            Text(
              "This enables recurring processing while the schedule is on, using your server's selected providers. Turn the schedule off to stop future runs. Email delivery is separately optional."
            )
          }
          Text(
            "Provider retention and use follow its privacy policy. Declining prevents this operation and leaves other app features available."
          )
        }
        Section {
          Button(request.scheduled ? "Allow Scheduled Sharing" : "Allow This Operation") {
            AIConsent.shared.resolve(true)
          }
          Button("Don't Share", role: .cancel) { AIConsent.shared.resolve(false) }
        }
      }.navigationTitle("Share with AI?")
    }
  }
}

struct AIReportButton: View {
  let source: String
  let content: String
  @State private var report = false
  var body: some View {
    Button("Report AI Content", systemImage: "flag") { report = true }
      .sheet(isPresented: $report) { AIReportView(source: source, initialContent: content) }
  }
}
struct AIReportView: View {
  let source: String
  var initialContent = ""
  @Environment(SessionModel.self) private var session
  @Environment(\.dismiss) private var dismiss
  @State private var content = ""
  @State private var reason = "other"
  @State private var note = ""
  @State private var busy = false
  @State private var receipt: String?
  @State private var error: String?
  var body: some View {
    NavigationStack {
      Form {
        Section {
          Text(
            "Reports are private. They go to the operator of your selected server for review, not to other users. Include only content needed to review the problem."
          )
          Picker("Reason", selection: $reason) {
            ForEach(["hate", "sexual", "violence", "dangerous", "other"], id: \.self) {
              Text($0.capitalized).tag($0)
            }
          }
          TextField("Content or Public Resume URL", text: $content, axis: .vertical)
          TextField("Additional Details (Optional)", text: $note, axis: .vertical)
        }
        if let receipt {
          Section {
            Label("Report received", systemImage: "checkmark.circle")
            Text(receipt).font(.caption)
          }
        }
        if let error { Text(error).foregroundStyle(.red) }
        if receipt == nil {
          Button("Send Private Report") { Task { await send() } }
            .disabled(
              busy || content.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                || content.utf16.count > 20000 || note.utf16.count > 1000)
        }
      }.disabled(busy)
        .navigationTitle(source == "public-resume" ? "Report Public Resume" : "Report AI Content")
        .toolbar {
          ToolbarItem(placement: .cancellationAction) {
            Button("Close") { dismiss() }.disabled(busy)
          }
        }
        .task { content = initialContent.prefixUTF16(20000) }
    }.interactiveDismissDisabled(busy)
  }
  private func send() async {
    guard let api = session.aiAPI else { return }
    busy = true
    error = nil
    defer { busy = false }
    do {
      let result = try await SafetyAPI(api: api).report(
        source: source, reason: reason, content: content, note: note)
      guard let id = result["id"]?.string else { throw APIError.invalidResponse }
      receipt = id
    } catch { self.error = AIErrorText.describe(error) }
  }
}

enum AIErrorText {
  static func describe(_ error: any Error) -> String {
    if error is CancellationError {
      return String(localized: "Data sharing cancelled. No new AI request was sent.")
    }
    if let safety = error as? AISafetyError {
      switch safety {
      case .providerRequired:
        return String(
          localized: "Choose a tested AI provider in Settings → AI Providers, then try again.")
      case .staleProposal:
        return String(localized: "This passage changed. Ask for a fresh suggestion.")
      }
    }
    if error is AgentStreamError {
      return String(
        localized: "Reply interrupted. Resume or refresh the transcript; do not resend the message."
      )
    }
    return APIError(error).message
  }
}
struct AIProviderLink: View {
  var body: some View {
    NavigationLink("AI Providers") { AIProvidersView(context: SettingsContext()) }
  }
}

/// Human-readable rendering of structured tool results; raw JSON never substitutes for a workflow.
struct AIResultView: View {
  let value: JSONValue
  var body: some View {
    switch value {
    case .null: EmptyView()
    case .string(let text): AgentMarkdown(text: text)
    case .number(let number): Text(number.formatted())
    case .bool(let flag): Text(flag ? "Yes" : "No")
    case .array(let values):
      ForEach(Array(values.enumerated()), id: \.offset) { _, child in
        AnyView(AIResultView(value: child))
      }
    case .object(let values):
      ForEach(values.keys.sorted(), id: \.self) { key in
        if !["id", "applicationId", "userId", "aiProviderId"].contains(key),
          let child = values[key], child != .null
        {
          DisclosureGroup(key.replacingOccurrences(of: "_", with: " ").capitalized) {
            AnyView(AIResultView(value: child))
          }
        }
      }
    }
  }
}

struct SafetySettingsView: View {
  @Environment(SessionModel.self) private var session
  @State private var authors: [String] = []
  var body: some View {
    Form {
      Section { NavigationLink("Report AI Content") { AIReportView(source: "other") } }
      Section {
        if authors.isEmpty { Text("No blocked authors.").foregroundStyle(.secondary) }
        ForEach(authors, id: \.self) { author in
          HStack {
            Text(author)
            Spacer()
            Button("Unblock") {
              if let scope = session.accountScope {
                SharedAuthorBlock.set(author, blocked: false, scope: scope)
                load()
              }
            }
          }
        }
      } header: {
        Text("Blocked Shared Authors")
      } footer: {
        Text(
          "Blocking hides all shared resumes at this username on this device, for this account and server. It is not a server-wide ban. A changed username is a new address."
        )
      }
    }.navigationTitle("Safety").task(id: session.accountScope) { load() }
  }
  private func load() { authors = session.accountScope.map(SharedAuthorBlock.authors) ?? [] }
}

struct PublicResumeSafetyActions: View {
  let username: String
  let slug: String
  var changed: () -> Void = {}
  @Environment(SessionModel.self) private var session
  @State private var confirm = false
  @State private var blocked = false
  var body: some View {
    Group {
      if blocked { Label("Shared Author Blocked", systemImage: "hand.raised.fill") }
      AIReportButton(
        source: "public-resume",
        content: session.server + "/" + DocumentAPI.component(username) + "/"
          + DocumentAPI.component(slug))
      Button(blocked ? "Unblock Shared Author" : "Block Shared Author", systemImage: "hand.raised")
      { confirm = true }
    }
    .confirmationDialog(
      blocked ? "Unblock this shared author?" : "Block this shared author?", isPresented: $confirm,
      titleVisibility: .visible
    ) {
      Button(blocked ? "Unblock" : "Block", role: blocked ? nil : .destructive) {
        if let scope = session.accountScope {
          SharedAuthorBlock.set(username, blocked: !blocked, scope: scope)
          blocked.toggle()
          changed()
        }
      }
    } message: {
      Text(
        "This hides every shared resume at this username on this device, scoped to your account and server. It does not ban the author or send a report."
      )
    }
    .task(id: session.accountScope) {
      blocked =
        session.accountScope.map { SharedAuthorBlock.contains(username, scope: $0) } ?? false
    }
  }
}
