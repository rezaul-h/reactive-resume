import ReactiveResumeKit
import SwiftUI

/// Career tool results retain server IDs; generic assistant tools stay in their shared renderer.
struct CareerToolCard: View {
  let part: JSONValue
  let api: DocumentAPI
  @Environment(SessionModel.self) private var session
  @State private var status = ""
  @State private var savedID = ""
  @State private var loaded = false
  @State private var busy = false
  @State private var error: String?
  @State private var story: KnowledgeInput?
  private var output: JSONValue { part["output"] ?? .null }
  private var fact: JSONValue { output["fact"] ?? .null }
  private var key: String { "memory." + (part["toolCallId"]?.string ?? "") }
  private var name: String {
    part["toolName"]?.string
      ?? (part["type"]?.string ?? "").replacingOccurrences(of: "tool-", with: "")
  }
  static func handles(_ part: JSONValue) -> Bool {
    let name =
      part["toolName"]?.string
      ?? (part["type"]?.string ?? "").replacingOccurrences(of: "tool-", with: "")
    return ["remember_fact", "save_story"].contains(name)
  }
  var body: some View {
    VStack(alignment: .leading, spacing: 8) {
      if let failure = part["errorText"]?.string {
        Text(failure).foregroundStyle(.red)
      } else if part["state"]?.string != "output-available" {
        ProgressView("Working…")
      } else if name == "save_story" {
        Label("Story Saved", systemImage: "text.book.closed")
        Text(output["data"]?["title"]?.string ?? "Story").font(.headline)
        Button("Review Story") {
          Task {
            do {
              let path =
                "/career/stories"
                + (output["applicationId"]?.string.map {
                  "?applicationId=" + DocumentAPI.component($0)
                } ?? "")
              let rows = try await api.json("GET", path).array ?? []
              guard let current = rows.first(where: { $0["id"] == output["id"] }) else {
                error = "This story is unavailable. Refresh Knowledge and try again."
                return
              }
              story = .init(kind: "story", value: current)
            } catch { self.error = AIErrorText.describe(error) }
          }
        }
      } else if !loaded {
        ProgressView()
      } else {
        Text(fact["text"]?.string ?? "").font(.headline)
        Text(
          fact["applicationId"]?.string == nil
            ? "Shared Career Knowledge" : "Application-specific Knowledge"
        )
        .font(.caption).foregroundStyle(.secondary)
        switch status {
        case "proposed":
          Text("Remember this in Career Knowledge?")
          HStack {
            Button("Remember") { mutate(remember: true) }
            Button("Not Now") {
              status = "dismissed"
              let cache = session.careerCache
              Task { try? await cache?.write(.string("dismissed"), key: key) }
            }
          }.disabled(busy)
        case "saved":
          Label("Remembered", systemImage: "checkmark.circle")
          Button("Undo") { mutate(remember: false) }.disabled(busy || savedID.isEmpty)
        case "excluded": Text("Excluded from Coaching")
        case "forgotten": Text("Not saved. This fact was forgotten before.")
        default: Text("Not Saved")
        }
      }
      if let error {
        Text(error).foregroundStyle(.red)
        if !loaded { Button("Try Again") { Task { await loadMemory() } } }
      }
    }
    .task(id: part["output"]) {
      if name == "remember_fact", part["output"] != nil { await loadMemory() }
    }
    .sheet(item: $story) { input in KnowledgeEditor(input: input) {} }
  }
  private func loadMemory() async {
    do {
      let facts = try await api.json("GET", "/career/facts?all=true").array ?? []
      savedID = output["id"]?.string ?? ""
      let match = facts.first {
        (!savedID.isEmpty && $0["id"]?.string == savedID)
          || ($0["text"] == fact["text"] && $0["source"]?["id"] == fact["source"]?["id"]
            && $0["applicationId"] == fact["applicationId"])
      }
      status = output["status"]?.string ?? "skipped"
      if let match {
        savedID = match["id"]?.string ?? ""
        status =
          match["status"]?.string == "active" ? "saved" : match["status"]?.string ?? "forgotten"
      } else if status == "saved" {
        status = "forgotten"
      }
      if status == "proposed", await session.careerCache?.read(key) == .string("dismissed") {
        status = "dismissed"
      }
      loaded = true
      error = nil
    } catch { self.error = AIErrorText.describe(error) }
  }
  private func mutate(remember: Bool) {
    guard !busy else { return }
    let cache = session.careerCache
    busy = true
    Task {
      defer { busy = false }
      do {
        if remember {
          let saved = try await api.json("POST", "/career/facts", body: fact)
          savedID = saved["id"]?.string ?? ""
          status = savedID.isEmpty ? "forgotten" : "saved"
        } else {
          _ = try await api.json("DELETE", "/career/facts/" + DocumentAPI.component(savedID))
          status = "forgotten"
        }
        try? await cache?.remove("knowledge")
        error = nil
      } catch { self.error = AIErrorText.describe(error) }
    }
  }
}
