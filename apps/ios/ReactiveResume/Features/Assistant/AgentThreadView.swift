import ReactiveResumeKit
import SwiftUI
import UIKit
import UniformTypeIdentifiers

struct AgentThreadView: View {
  @Environment(SessionModel.self) private var session
  @State var model: AgentThread
  var draft: DraftSession?
  var renderer: DocumentRenderer?
  var offerIDs: [String] = []
  @State private var includedOffers: [String] = []
  private var text: String { model.composer?.text ?? "" }
  private var attachments: [JSONValue] { model.composer?.attachments ?? [] }
  @State private var shareDocument = true
  @State private var sharePosting = true
  @State private var shareApplication = true
  @State private var shareMemory = true
  @State private var web = false
  @State private var picking = false
  @State private var upload = false
  @State private var error: String?
  @State private var rename = false
  @State private var title = ""
  @State private var providerSheet = false
  @State private var contextLoaded = false
  var body: some View {
    List {
      if model.messages.isEmpty {
        ContentUnavailableView(
          "Start a Conversation", systemImage: "bubble.left.and.bubble.right",
          description: Text("Ask your coach or assistant. Choose the context you want to share."))
      }
      ForEach(Array(model.messages.enumerated()), id: \.offset) { _, message in
        Section(message["role"]?.string == "user" ? "You" : "Assistant") {
          ForEach(Array((message["parts"]?.array ?? []).enumerated()), id: \.offset) { _, part in
            AgentPartView(
              part: part, message: message, model: model, draft: draft, renderer: renderer,
              context: context)
          }
          if message["role"]?.string == "assistant" {
            AIReportButton(source: "assistant", content: reportText(message))
          }
        }
      }
      if let failure = error ?? model.composer?.error.map(AIErrorText.describe)
        ?? model.error.map(AIErrorText.describe)
      {
        Section {
          Text(failure).foregroundStyle(.red)
          AIProviderLink()
          Button("Refresh Transcript") { Task { await model.refresh() } }
        }
      }
      if model.busy { ProgressView("Replying…") }
      Section("Share Context") {
        if draft != nil {
          Toggle("Document", isOn: $shareDocument)
          Toggle("Job Posting", isOn: $sharePosting)
        }
        Toggle("Applications", isOn: $shareApplication)
        Toggle("Career Knowledge", isOn: $shareMemory)
        Toggle("Web Search", isOn: $web)
        if !includedOffers.isEmpty {
          Button("Remove Included Offers (\(includedOffers.count))") { includedOffers = [] }
        }
      }
      Section {
        ForEach(Array(attachments.enumerated()), id: \.offset) { index, attachment in
          HStack {
            Label(attachment["filename"]?.string ?? "Attachment", systemImage: "paperclip")
            Spacer()
            Button("Remove") { removeAttachment(index) }
          }
        }
        TextField(
          "Message", text: Binding(get: { text }, set: { model.composer?.text = $0 }),
          axis: .vertical
        ).lineLimit(3...10).disabled(model.composer == nil)
        Button("Attach File", systemImage: "paperclip") { picking = true }.disabled(
          upload || model.busy || model.composer == nil)
        if upload { ProgressView("Uploading…") }
        Button("Send", systemImage: "arrow.up.circle.fill") { send() }.disabled(
          model.busy || model.active || upload || model.composer == nil
            || text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
      }
    }
    .navigationTitle(model.thread["title"]?.string ?? "Coach")
    .navigationBarTitleDisplayMode(.inline)
    .refreshable { if !model.busy { await model.refresh() } }
    .toolbar {
      ToolbarItemGroup(placement: .primaryAction) {
        if model.busy || model.active {
          Button("Stop", systemImage: "stop.fill") { Task { await model.stop() } }
        }
        if !model.busy { Button("Resume", systemImage: "arrow.clockwise") { model.resume() } }
        Button("AI Provider", systemImage: "cpu") { providerSheet = true }.disabled(
          model.busy || model.active)
        Button("Rename", systemImage: "pencil") {
          title = model.thread["title"]?.string ?? ""
          rename = true
        }
      }
    }
    .alert("Conversation Name", isPresented: $rename) {
      TextField("Name", text: $title)
      Button("Save") {
        Task {
          do { try await model.rename(title) } catch { self.error = AIErrorText.describe(error) }
        }
      }
      Button("Cancel", role: .cancel) {}
    }
    .sheet(isPresented: $providerSheet) { AgentProviderSheet(model: model) }
    .fileImporter(isPresented: $picking, allowedContentTypes: [.data]) { result in
      if case .success(let url) = result { Task { await attach(url) } }
    }
    .task {
      if let scope = session.accountScope,
        let stored = AgentContextPreferences.read(scope: scope, threadID: model.id)
      {
        shareDocument = stored["document"]?.bool ?? true
        sharePosting = stored["posting"]?.bool ?? true
        shareApplication = stored["application"]?.bool ?? true
        shareMemory = stored["memory"]?.bool ?? true
        web = stored["web"]?.bool ?? false
      }
      includedOffers =
        (session.accountScope.flatMap {
          AgentContextPreferences.read(scope: $0, threadID: model.id)
        }?["offerIds"]?.array?.compactMap(\.string)) ?? offerIDs
      if let cache = session.careerCache { await model.connectComposer(cache: cache) }
      contextLoaded = true
      await model.refresh()
      if model.active { model.resume() }
    }
    .onChange(of: model.busy) { wasBusy, busy in
      if wasBusy && !busy {
        let reply = model.messages.last(where: { $0["role"]?.string == "assistant" })
        let announcement =
          error ?? model.composer?.error.map(AIErrorText.describe) ?? model.error.map(
            AIErrorText.describe)
          ?? reply.map(reportText) ?? String(localized: "Reply Complete")
        UIAccessibility.post(notification: .announcement, argument: announcement)
      }
    }
    .onDisappear { model.disconnect() }
    .onChange(of: context) { _, value in
      if contextLoaded, let scope = session.accountScope {
        AgentContextPreferences.write(value, scope: scope, threadID: model.id)
      }
    }
  }

  private func reportText(_ message: JSONValue) -> String {
    let text = (message["parts"]?.array ?? []).compactMap { part -> String? in
      if let text = part["text"]?.string { return text }
      if let output = part["output"], let bytes = try? output.data() {
        return String(data: bytes, encoding: .utf8)
      }
      return part["errorText"]?.string
    }.joined(separator: "\n")
    return text.prefixUTF16(20000)
  }
  private var context: JSONValue {
    .object([
      "document": .bool(draft != nil && shareDocument),
      "posting": .bool(draft != nil && sharePosting), "application": .bool(shareApplication),
      "memory": .bool(shareMemory), "web": .bool(web),
      "offerIds": .array(includedOffers.map(JSONValue.string)),
    ])
  }
  private func send() { model.send(context: context) }
  private func removeAttachment(_ index: Int) {
    let attachment = attachments[index]
    Task {
      do {
        _ = try await model.api.json(
          "DELETE", "/agent/attachments/" + DocumentAPI.component(attachment["id"]?.string ?? ""))
        model.composer?.remove(id: attachment["id"]?.string ?? "")
      } catch { self.error = AIErrorText.describe(error) }
    }
  }
  private func attach(_ url: URL) async {
    guard attachments.count < 10 else { return }
    upload = true
    defer { upload = false }
    do {
      let threadID = model.id
      let payload = try await Task.detached {
        let access = url.startAccessingSecurityScopedResource()
        defer { if access { url.stopAccessingSecurityScopedResource() } }
        let size = try url.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0
        guard size <= 25 * 1024 * 1024 else { throw APIError.invalidResponse }
        let data = try Data(contentsOf: url)
        guard data.count <= 25 * 1024 * 1024 else { throw APIError.invalidResponse }
        return JSONValue.object([
          "threadId": .string(threadID), "filename": .string(url.lastPathComponent),
          "mediaType": .string(
            UTType(filenameExtension: url.pathExtension)?.preferredMIMEType
              ?? "application/octet-stream"), "data": .string(data.base64EncodedString()),
        ])
      }.value
      let attachment = try await model.api.json("POST", "/agent/attachments", body: payload)
      model.composer?.append(attachment)
      try await model.composer?.flush()
    } catch { self.error = AIErrorText.describe(error) }
  }
}

private struct AgentPartView: View {
  let part: JSONValue
  let message: JSONValue
  let model: AgentThread
  var draft: DraftSession?
  var renderer: DocumentRenderer?
  var context: JSONValue
  @State private var answer = ""
  @State private var error: String?
  @State private var applying = false
  @State private var states: [String: String] = [:]
  private var proposals: [JSONValue] {
    part["output"]?["edits"]?.array ?? part["output"]?["proposals"]?.array ?? []
  }
  var body: some View {
    let type = part["type"]?.string ?? ""
    if type == "text" {
      AIResultView(value: part["text"] ?? .null)
    } else if type == "reasoning" {
      DisclosureGroup("Reasoning") { AIResultView(value: part["text"] ?? .null) }
    } else if type == "file" {
      Label(part["filename"]?.string ?? "Attachment", systemImage: "paperclip")
    } else if type == "source-url", let url = part["url"]?.string.flatMap(URL.init(string:)),
      ["http", "https"].contains(url.scheme ?? "")
    {
      Link(part["title"]?.string ?? url.host() ?? "Source", destination: url)
    } else if type == "tool-ask_user_question" {
      Text(part["input"]?["question"]?.string ?? "Question").font(.headline)
      if let reply = part["output"]?.string {
        Text("You answered: \(reply)")
      } else {
        ForEach(part["input"]?["choices"]?.array?.compactMap(\.string) ?? [], id: \.self) {
          choice in
          Button(choice) { answerQuestion(choice) }.disabled(model.busy || model.active)
        }
        TextField("Answer in Your Own Words", text: $answer, axis: .vertical)
        Button("Send Answer") { answerQuestion(answer) }.disabled(
          answer.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || model.busy
            || model.active)
      }
    } else if CareerToolCard.handles(part) {
      CareerToolCard(part: part, api: model.api).id(part["toolCallId"]?.string ?? "")
    } else if type.hasPrefix("tool-") || type == "dynamic-tool" {
      DisclosureGroup(AssistantLabels.tool(type == "dynamic-tool" ? part["toolName"]?.string ?? "" : String(type.dropFirst(5)))) {
        if let output = part["output"], proposals.isEmpty { AIResultView(value: output) }
        if let error = part["errorText"]?.string { Text(error).foregroundStyle(.red) }
        if part["output"] == nil { Text("Working…").foregroundStyle(.secondary) }
      }
      ForEach(Array(proposals.enumerated()), id: \.offset) { _, proposal in
        VStack(alignment: .leading, spacing: 8) {
          Text(proposal["location"]?.string ?? "Suggested Edit").font(.headline)
          Text(AssistantLabels.proposal(states[proposal["id"]?.string ?? ""] ?? proposal["status"]?.string ?? "pending")).font(.caption).foregroundStyle(
            .secondary)
          ProposalPassageView(html: proposal["before"]?.string ?? "").font(.caption)
            .foregroundStyle(.secondary)
          ProposalPassageView(html: proposal["after"]?.string ?? "")
          Text(proposal["why"]?.string ?? "").font(.footnote)
          if let draft, let renderer {
            HStack {
              Button("Accept") {
                decide(proposal, accepted: true, draft: draft, renderer: renderer)
              }
              Button("Reject", role: .destructive) {
                decide(proposal, accepted: false, draft: draft, renderer: renderer)
              }
            }.disabled(
              applying || model.busy || draft.isLocked || draft.conflict != nil
                || states[proposal["id"]?.string ?? ""] != "pending")
          }
        }
      }
      if let error { Text(error).foregroundStyle(.red) }
      Color.clear.frame(height: 0).task(id: "\(draft?.changes ?? 0):\(part.hashValue)") {
        await refreshStates()
      }
    } else if type.hasPrefix("data-") {
      DisclosureGroup("Update") { AIResultView(value: part["data"] ?? .null) }
    }
  }
  private func answerQuestion(_ text: String) {
    guard let messageID = message["id"]?.string, let toolID = part["toolCallId"]?.string else {
      return
    }
    model.answer(messageID: messageID, toolID: toolID, answer: text, context: context)
  }
  private func refreshStates() async {
    guard let draft, let renderer, let source = draft.content, !proposals.isEmpty else { return }
    do {
      let payload =
        draft.kind == .letter
        ? JSONValue.object([
          "value": source["content"] ?? .string(""), "proposals": .array(proposals),
        ]) : .object(["data": source, "proposals": .array(proposals)])
      let method = draft.kind == .letter ? "proposals.stateIn" : "proposals.state"
      let values = try await renderer.core(method, payload).array ?? []
      var next: [String: String] = [:]
      for (proposal, state) in zip(proposals, values) {
        if let id = proposal["id"]?.string, let status = state.string { next[id] = status == "pending" && proposal["status"]?.string == "rejected" ? "rejected" : status }
      }
      states = next
    } catch { self.error = AIErrorText.describe(error) }
  }
  private func decide(
    _ proposal: JSONValue, accepted: Bool, draft: DraftSession, renderer: DocumentRenderer
  ) {
    applying = true
    Task {
      defer { applying = false }
      do {
        if accepted { try await draft.acceptProposal(proposal, renderer: renderer) }
        try await model.record(
          messageID: message["id"]?.string ?? "", toolID: part["toolCallId"]?.string ?? "",
          proposalID: proposal["id"]?.string ?? "", status: accepted ? "accepted" : "rejected")
      } catch { self.error = AIErrorText.describe(error) }
    }
  }
}

private struct AgentProviderSheet: View {
  let model: AgentThread
  @Environment(\.dismiss) private var dismiss
  @State private var providers: [JSONValue] = []
  @State private var error: String?
  @State private var busy = false
  var body: some View {
    NavigationStack {
      List {
        ForEach(Array(providers.enumerated()), id: \.offset) { _, provider in
          Button(provider["label"]?.string ?? "Provider") {
            Task {
              busy = true
              defer { busy = false }
              do {
                _ = try await model.api.json(
                  "PATCH", "/agent/threads/" + DocumentAPI.component(model.id),
                  body: .object(["aiProviderId": provider["id"] ?? .null]))
                await model.refresh()
                dismiss()
              } catch { self.error = AIErrorText.describe(error) }
            }
          }
        }
        if providers.isEmpty { Text("Choose a tested provider in Settings.") }
        AIProviderLink()
        if let error { Text(error).foregroundStyle(.red) }
      }.disabled(busy).navigationTitle("AI Provider")
        .toolbar {
          ToolbarItem(placement: .cancellationAction) {
            Button("Close") { dismiss() }.disabled(busy)
          }
        }
        .task {
          do {
            providers =
              try await model.api.json("GET", "/ai-providers").array?.filter {
                $0["enabled"]?.bool == true && $0["testStatus"]?.string == "success"
              } ?? []
          } catch { self.error = AIErrorText.describe(error) }
        }
    }
  }
}
