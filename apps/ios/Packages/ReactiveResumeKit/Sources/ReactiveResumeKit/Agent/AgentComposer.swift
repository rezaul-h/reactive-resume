import Foundation
import Observation

/// Unsent content belongs to one account cache and exact thread. Attachments are server-owned;
/// only uploaded metadata is stored here, never picker URLs, bytes, or temporary files.
@MainActor @Observable public final class AgentComposer {
  public var text: String { didSet { persist() } }
  public private(set) var attachments: [JSONValue] { didSet { persist() } }
  public private(set) var error: (any Error)?
  private var pending: JSONValue?
  private let cache: CareerCache
  private let key: String
  private let token: UUID
  private var writing: Task<Void, any Error>?

  public static func open(cache: CareerCache, threadID: String) async -> AgentComposer {
    let key = "agent-composer:" + threadID
    let token = await cache.beginDraft(key)
    let value = await cache.read(key)
    return AgentComposer(cache: cache, key: key, token: token, value: value)
  }

  private init(cache: CareerCache, key: String, token: UUID, value: JSONValue?) {
    self.cache = cache
    self.key = key
    self.token = token
    text = value?["text"]?.string ?? ""
    attachments = value?["attachments"]?.array ?? []
    pending = value?["pending"]
  }

  private var value: JSONValue {
    .object([
      "text": .string(text), "attachments": .array(attachments), "pending": pending ?? .null,
    ])
  }

  private func persist() {
    let previous = writing
    let value = value
    writing = Task { [cache, key, token] in
      _ = try? await previous?.value
      do {
        try await cache.writeDraft(value, key: key, token: token)
      } catch {
        self.error = error
        throw error
      }
    }
  }

  public func flush() async throws { try await writing?.value }

  public func append(_ attachment: JSONValue) { attachments.append(attachment) }
  public func remove(id: String) { attachments.removeAll { $0["id"]?.string == id } }

  /// Save the exact submitted baseline before network IO, so a killed/reopened app can reconcile it.
  public func prepareSend(id: String, text: String) async throws {
    pending = .object(["id": .string(id), "text": .string(text)])
    persist()
    try await flush()
  }

  /// Only an authoritative transcript acknowledges a send. An old equal-text message cannot clear a draft.
  /// Edits made while replying survive; consumed attachments cannot be sent twice.
  public func reconcile(messages: [JSONValue], uploaded: [JSONValue], baseline: [JSONValue]) {
    if let pending, let id = pending["id"]?.string,
      messages.contains(where: { $0["id"]?.string == id && $0["role"]?.string == "user" })
    {
      if text == pending["text"]?.string { text = "" }
      self.pending = nil
    }
    // Also recover an upload interrupted between the server response and the local disk write.
    let baselineIDs = Set(baseline.compactMap { $0["id"]?.string })
    let currentIDs = Set(attachments.compactMap { $0["id"]?.string })
    let serverIDs = Set(uploaded.compactMap { $0["id"]?.string })
    let newer = attachments.filter {
      !baselineIDs.contains($0["id"]?.string ?? "") && !serverIDs.contains($0["id"]?.string ?? "")
    }
    attachments =
      uploaded.filter {
        ($0["messageId"] == nil || $0["messageId"] == .null)
          && (!baselineIDs.contains($0["id"]?.string ?? "")
            || currentIDs.contains($0["id"]?.string ?? ""))
      } + newer
    persist()
  }
}
