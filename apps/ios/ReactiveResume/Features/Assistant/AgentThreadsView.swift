import ReactiveResumeKit
import SwiftUI

/// Coach and /agent use the same thread collection. Document assistants filter by exact document identity.
struct AgentThreadsView: View {
  var draft: DraftSession?
  var renderer: DocumentRenderer?
  var applicationID: String?
  var allScopes = false
  var offerIDs: [String] = []
  @Environment(SessionModel.self) private var session
  @State private var threads: [JSONValue] = []
  @State private var error: String?
  @State private var busy = false
  @State private var creationUncertain = false
  @State private var selection: AgentThread?
  @State private var deleting: JSONValue?
  private var matching: [JSONValue] {
    threads.filter {
      if allScopes { return true }
      if let draft {
        return $0[draft.kind == .resume ? "workingResumeId" : "coverLetterId"]?.string == draft.id
          || $0["sourceResumeId"]?.string == draft.id
      }
      if let applicationID { return $0["applicationId"]?.string == applicationID }
      return $0["scope"]?.string == "career"
    }
  }
  var body: some View {
    List {
      if busy { ProgressView() }
      if let error {
        Section {
          Text(error).foregroundStyle(.red)
          AIProviderLink()
          Button("Try Again") { Task { await load() } }
        }
      }
      if matching.isEmpty && !busy {
        ContentUnavailableView(
          "No Conversations", systemImage: "bubble.left.and.bubble.right",
          description: Text("Start with a question about your career or document."))
      }
      ForEach(Array(matching.enumerated()), id: \.offset) { _, thread in
        Button {
          open(thread)
        } label: {
          VStack(alignment: .leading) {
            Text(thread["title"]?.string ?? "Conversation")
            Text(thread["providerLabel"]?.string ?? "").font(.caption).foregroundStyle(.secondary)
          }
        }.contextMenu { Button("Delete", role: .destructive) { deleting = thread } }
      }
    }
    .navigationTitle(draft == nil ? "Coach" : "Assistant")
    .toolbar {
      ToolbarItem(placement: .primaryAction) {
        Button("New Conversation", systemImage: "plus") { Task { await create() } }.disabled(
          busy || creationUncertain)
      }
    }
    .task { await load() }.refreshable { await load() }
    .navigationDestination(
      isPresented: Binding(
        get: { selection != nil },
        set: {
          if !$0 {
            selection = nil
            Task { await load() }
          }
        })
    ) {
      if let selection {
        AgentThreadView(model: selection, draft: draft, renderer: renderer, offerIDs: offerIDs)
      }
    }
    .confirmationDialog(
      "Delete this conversation?",
      isPresented: Binding(get: { deleting != nil }, set: { if !$0 { deleting = nil } })
    ) {
      Button("Delete", role: .destructive) {
        guard let id = deleting?["id"]?.string else { return }
        deleting = nil
        Task {
          do {
            _ = try await session.aiAPI?.json(
              "DELETE", "/agent/threads/" + DocumentAPI.component(id))
            await load()
          } catch { self.error = AIErrorText.describe(error) }
        }
      }
    }
  }
  private func load() async {
    guard let api = session.aiAPI else { return }
    let cache = session.careerCache
    if threads.isEmpty { threads = await cache?.read("threads")?.array ?? [] }
    busy = threads.isEmpty
    defer { busy = false }
    do {
      threads = try await api.json("GET", "/agent/threads").array ?? []
      try? await cache?.write(.array(threads), key: "threads")
      error = nil
      creationUncertain = false
    } catch { self.error = AIErrorText.describe(error) }
  }
  private func open(_ thread: JSONValue) {
    guard let id = thread["id"]?.string, let api = session.aiAPI else { return }
    selection = AgentThread(id: id, api: api)
  }
  private func create() async {
    guard let api = session.aiAPI else { return }
    busy = true
    defer { busy = false }
    var body: JSONValue = .object([
      "scope": .string(applicationID == nil ? "career" : "application")
    ])
    if let applicationID { body["applicationId"] = .string(applicationID) }
    if let draft {
      body["scope"] = .string("document")
      body[draft.kind == .resume ? "resumeId" : "coverLetterId"] = .string(draft.id)
    }
    do {
      open(try await api.json("POST", "/agent/threads", body: body))
      await load()
    } catch {
      creationUncertain = APIError(error) == .network
      self.error =
        creationUncertain
        ? "The conversation may have been created. Refresh the list before starting another."
        : AIErrorText.describe(error)
    }
  }
}

struct AgentThreadDestination: View {
  let id: String
  @Environment(SessionModel.self) private var session
  var body: some View {
    if let api = session.aiAPI, !id.isEmpty {
      AgentThreadView(model: AgentThread(id: id, api: api)).id(id)
    } else {
      ContentUnavailableView(
        "Conversation Unavailable", systemImage: "bubble.left.and.bubble.right")
    }
  }
}
