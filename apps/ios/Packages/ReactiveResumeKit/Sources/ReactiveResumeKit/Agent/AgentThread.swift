import Foundation
import Observation

@MainActor @Observable public final class AgentThread {
  public let id: String
  public let api: DocumentAPI
  public private(set) var transcript = AgentTranscript()
  public private(set) var thread: JSONValue = .null
  public private(set) var busy = false
  public private(set) var error: (any Error)?
  private var reader: Task<Void, Never>?
  public init(id: String, api: DocumentAPI) {
    self.id = id
    self.api = api
  }
  private var path: String { "/agent/threads/" + DocumentAPI.component(id) }
  public var messages: [JSONValue] { transcript.messages }
  public var active: Bool { thread["activeRunId"]?.string != nil }
  public func refresh() async {
    do {
      let response = try await api.json("GET", path)
      thread = response["thread"] ?? .null
      transcript = AgentTranscript(messages: response["messages"]?.array ?? [])
    } catch { self.error = error }
  }
  public func send(text: String, attachments: [JSONValue], context: JSONValue) {
    guard !busy, !active else { return }
    let message = JSONValue.object([
      "id": .string(UUID().uuidString), "role": .string("user"),
      "parts": .array(
        [.object(["type": .string("text"), "text": .string(text)])]
          + attachments.map { attachment in
            .object([
              "type": .string("file"), "url": attachment["url"] ?? .string(""),
              "mediaType": attachment["mediaType"] ?? .string("application/octet-stream"),
              "filename": attachment["filename"] ?? .string("Attachment"),
            ])
          }),
    ])
    start(
      method: "POST", suffix: "/messages",
      body: .object([
        "message": message,
        "attachmentIds": .array(attachments.compactMap { $0["id"] }), "context": context,
      ]))
  }
  public func answer(messageID: String, toolID: String, answer: String, context: JSONValue) {
    guard !busy, !active, var message = messages.first(where: { $0["id"]?.string == messageID }),
      var parts = message["parts"]?.array,
      let index = parts.firstIndex(where: {
        $0["toolCallId"]?.string == toolID && $0["type"]?.string == "tool-ask_user_question"
      })
    else { return }
    parts[index]["state"] = .string("output-available")
    parts[index]["output"] = .string(answer)
    message["parts"] = .array(parts)
    start(
      method: "POST", suffix: "/messages", body: .object(["message": message, "context": context]))
  }
  public func resume() {
    guard !busy else { return }
    start(method: "GET", suffix: "/stream", body: nil)
  }
  private func start(method: String, suffix: String, body: JSONValue?) {
    busy = true
    error = nil
    reader = Task {
      do {
        try await api.stream(method, path + suffix, body: body) { [self] part in await consume(part)
        }
      } catch { self.error = error }
      busy = false
      await refresh()
    }
  }
  private func consume(_ part: JSONValue) { transcript.consume(part) }
  public func stop() async {
    // Stopping the reader alone leaves the server generating.
    do {
      _ = try await api.json("DELETE", path + "/run")
      reader?.cancel()
      await reader?.value
      await refresh()
    } catch { self.error = error }
  }
  public func disconnect() { reader?.cancel() }
  public func rename(_ name: String) async throws {
    _ = try await api.json("PATCH", path, body: .object(["title": .string(name)]))
    await refresh()
  }
  public func record(messageID: String, toolID: String, proposalID: String, status: String)
    async throws
  {
    _ = try await api.json(
      "PATCH", path + "/messages/" + DocumentAPI.component(messageID) + "/edits",
      body: .object([
        "toolCallId": .string(toolID),
        "edits": .array([.object(["id": .string(proposalID), "status": .string(status)])]),
      ]))
    await refresh()
  }
}
