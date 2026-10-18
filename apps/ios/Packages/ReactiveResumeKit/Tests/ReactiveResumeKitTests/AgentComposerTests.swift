import Foundation
import Testing

@testable import ReactiveResumeKit

@MainActor struct AgentComposerTests {
  private func attachment(_ id: String, message: String? = nil) -> JSONValue {
    .object([
      "id": .string(id), "filename": .string("notes.txt"),
      "mediaType": .string("text/plain"), "messageId": message.map(JSONValue.string) ?? .null,
    ])
  }

  @Test func restoresOnlyExactAccountServerAndThreadAndClearsAcknowledgedSend() async throws {
    let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: root) }
    let cache = CareerCache(scope: "https://one.test|alice", root: root)
    let composer = await AgentComposer.open(cache: cache, threadID: "thread-one")
    composer.text = "Draft 🧑🏽‍💻"
    composer.append(attachment("file-one"))
    try await composer.flush()
    let otherThread = await AgentComposer.open(cache: cache, threadID: "thread-two")
    #expect(otherThread.text.isEmpty && otherThread.attachments.isEmpty)
    for scope in ["https://one.test|bob", "https://two.test|alice"] {
      let other = await AgentComposer.open(
        cache: CareerCache(scope: scope, root: root), threadID: "thread-one")
      #expect(other.text.isEmpty && other.attachments.isEmpty)
    }
    let restored = await AgentComposer.open(cache: cache, threadID: "thread-one")
    #expect(restored.text == composer.text && restored.attachments == composer.attachments)
    try await restored.prepareSend(id: "new-message", text: restored.text)
    restored.reconcile(
      messages: [.object(["id": .string("old-message"), "role": .string("user")])],
      uploaded: [attachment("file-one")], baseline: restored.attachments)
    #expect(!restored.text.isEmpty)
    restored.text = "Next question"
    restored.reconcile(
      messages: [.object(["id": .string("new-message"), "role": .string("user")])],
      uploaded: [attachment("file-one", message: "database-message")],
      baseline: restored.attachments)
    #expect(restored.text == "Next question" && restored.attachments.isEmpty)
    try await restored.prepareSend(id: "second-message", text: restored.text)
    try await restored.flush()
    let killed = await AgentComposer.open(cache: cache, threadID: "thread-one")
    killed.reconcile(
      messages: [.object(["id": .string("second-message"), "role": .string("user")])],
      uploaded: [], baseline: [])
    try await killed.flush()
    let cleared = await AgentComposer.open(cache: cache, threadID: "thread-one")
    #expect(cleared.text.isEmpty && cleared.attachments.isEmpty)
    // A late write from the old visit must not resurrect the cleared baseline.
    restored.text = "Stale visit"
    try await restored.flush()
    let stillCleared = await AgentComposer.open(cache: cache, threadID: "thread-one")
    #expect(stillCleared.text.isEmpty)
    try await cache.deactivate(remove: true)
    stillCleared.text = "After sign-out"
    try await stillCleared.flush()
    let signedInAgain = await AgentComposer.open(
      cache: CareerCache(scope: "https://one.test|alice", root: root), threadID: "thread-one")
    #expect(signedInAgain.text.isEmpty)
  }

  @Test func refreshPreservesAttachmentChangesMadeWhileFetching() async throws {
    let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: root) }
    let composer = await AgentComposer.open(
      cache: CareerCache(scope: "scope", root: root), threadID: "thread")
    composer.append(attachment("removed"))
    let baseline = composer.attachments
    composer.remove(id: "removed")
    composer.append(attachment("newer"))
    composer.reconcile(
      messages: [], uploaded: [attachment("removed"), attachment("recovered")], baseline: baseline)
    #expect(composer.attachments.compactMap { $0["id"]?.string } == ["recovered", "newer"])
    try await composer.flush()
  }

}
