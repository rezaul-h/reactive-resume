import Foundation
import Testing

@testable import ReactiveResumeKit

@Suite(.serialized) struct AgentStreamTests {
  private func outer(_ inner: String) throws -> Data {
    let encoded = String(data: try JSONEncoder().encode(inner), encoding: .utf8)!
    return Data("event: message\r\ndata: \(encoded)\r\n\r\n".utf8)
  }
  @Test func nestedStreamAcrossEveryByteBoundary() throws {
    let parts = [
      #"{"type":"start","messageId":"reply-1"}"#,
      #"{"type":"text-start","id":"text-1"}"#,
      #"{"type":"text-delta","id":"text-1","delta":"Hello 🌍"}"#,
      #"{"type":"tool-input-available","toolCallId":"tool-1","toolName":"readPage","input":{"url":"https://example.com"}}"#,
      #"{"type":"tool-output-available","toolCallId":"tool-1","output":{"future":{"kept":true}}}"#,
      #"{"type":"data-future","data":{"retained":42}}"#,
      #"{"type":"finish"}"#,
    ]
    let wire = parts.map { "data: \($0)\n\n" }.joined()
    let split = wire.index(wire.startIndex, offsetBy: 30)
    var bytes = try outer(String(wire[..<split])) + outer(String(wire[split...]))
    bytes.append(Data("event: done\ndata: null\n\n".utf8))
    var parser = AgentStreamDecoder()
    var transcript = AgentTranscript()
    var decoded: [JSONValue] = []
    for byte in bytes {
      let values = try parser.feed(Data([byte]))
      decoded += values
      for value in values { transcript.consume(value) }
    }
    try parser.finish()
    #expect(decoded.count == parts.count)
    #expect(transcript.messages.count == 1)
    #expect(transcript.messages[0]["parts"]?.array?[0]["text"]?.string == "Hello 🌍")
    #expect(transcript.messages[0]["parts"]?.array?[1]["output"]?["future"]?["kept"]?.bool == true)
    #expect(decoded.contains { $0["type"]?.string == "data-future" })
  }
  @Test func androidTwinWireFixtureMatchesTextToolsAndData() throws {
    let url = fixture("reply")
    let wire = try Data(contentsOf: url)
    var parser = AgentStreamDecoder()
    var transcript = AgentTranscript()
    for byte in wire { for value in try parser.feed(Data([byte])) { transcript.consume(value) } }
    try parser.finish()
    let message = try #require(transcript.messages.first)
    #expect(message["id"]?.string == "msg-1")
    let parts = message["parts"]?.array ?? []
    #expect(parts.first { $0["type"]?.string == "text" }?["text"]?.string == "Hello wörld — ✓")
    #expect(
      parts.first { $0["type"]?.string == "tool-propose_edits" }?["output"]?["edits"]?.array?
        .first?["id"]?.string == "e1")
    #expect(parts.first { $0["type"]?.string == "data-notice" }?["data"]?["v"]?.number == 2)
    #expect(parts.filter { $0["type"]?.string == "data-notice" }.count == 1)
    #expect(
      parts.first { $0["type"]?.string == "tool-ask_user_question" }?["state"]?.string
        == "input-available")
    #expect(message["metadata"]?["usage"]?["tokens"]?.number == 3)
  }
  private func fixture(_ name: String) -> URL {
    var root = URL(fileURLWithPath: #filePath)
    for _ in 0..<7 { root.deleteLastPathComponent() }
    return root.appending(path: "apps/android/core/src/test/resources/agent/\(name).sse")
  }
  @Test func capturedServerStreamsPreserveTextToolsAndFinishMetadata() throws {
    for name in ["reply", "question", "stop", "resume"] {
      let wire = try Data(contentsOf: fixture("captured-" + name))
      var parser = AgentStreamDecoder()
      var transcript = AgentTranscript()
      for byte in wire { for value in try parser.feed(Data([byte])) { transcript.consume(value) } }
      try parser.finish()
      let message = try #require(transcript.messages.first)
      let parts = message["parts"]?.array ?? []
      switch name {
      case "reply":
        #expect(
          parts.first { $0["type"]?.string == "text" }?["text"]?.string
            == "I tightened one passage. Accept it if it reads right.")
        let edit = try #require(
          parts.first { $0["type"]?.string == "tool-propose_edits" }?["output"]?["edits"]?.array?
            .first)
        #expect(
          edit["after"]?.string
            == "<p>Built accessible tools for twelve teams. (tightened by the stub)</p>")
        #expect(edit["status"]?.string == "pending")
        #expect(message["metadata"]?["model"]?.string == "stub")
      case "question":
        #expect(
          parts.first { $0["type"]?.string == "tool-ask_user_question" }?["state"]?.string
            == "input-available")
      default:
        #expect(
          parts.first { $0["type"]?.string == "text" }?["text"]?.string
            == "word0 word1 word2 word3 word4 ")
      }
    }
  }
  @Test func emptyResumeSucceedsButEmptySendAndPartialResumeStayInterrupted() throws {
    let empty = try Data(contentsOf: fixture("captured-empty-resume"))
    var parser = AgentStreamDecoder()
    #expect(try parser.feed(empty).isEmpty)
    try parser.finish(allowEmptyResume: true)
    #expect(throws: AgentStreamError.self) { try parser.finish() }
    var partial = AgentStreamDecoder()
    _ = try partial.feed(Data("event: message\ndata: ".utf8))
    #expect(throws: AgentStreamError.self) { try partial.finish(allowEmptyResume: true) }
    var started = AgentStreamDecoder()
    _ = try started.feed(outer("data: {\"type\":\"start\",\"messageId\":\"m\"}\n\n"))
    #expect(throws: AgentStreamError.self) { try started.finish(allowEmptyResume: true) }
  }
  @Test func replayReplacesSameMessageRatherThanDuplicatingIt() throws {
    var transcript = AgentTranscript(messages: [
      .object(["id": .string("reply"), "role": .string("assistant"), "parts": .array([])])
    ])
    transcript.consume(.object(["type": .string("start"), "messageId": .string("reply")]))
    #expect(transcript.messages.count == 1)
  }
  @Test func eofAndStreamErrorsNeverBecomeSuccess() throws {
    var parser = AgentStreamDecoder()
    _ = try parser.feed(outer("data: {\"type\":\"text-start\",\"id\":\"1\"}\n\n"))
    #expect(throws: AgentStreamError.self) { try parser.finish() }
    #expect(throws: APIError.self) {
      _ = try parser.feed(
        Data("event: error\ndata: {\"code\":\"FAILED\",\"message\":\"Failure\"}\n\n".utf8))
    }
  }
  @Test func letterDeltasArePlainTextAndEmptyResumeIsGraceful() throws {
    var parser = AgentStreamDecoder()
    let values = try parser.feed(
      outer("<p>Fictional draft</p>") + Data("event: done\ndata: null\n\n".utf8), letter: true)
    #expect(values.first?["delta"]?.string == "<p>Fictional draft</p>")
    try parser.finish()
    var resume = AgentStreamDecoder()
    _ = try resume.feed(Data("event: done\n\n".utf8))
    try resume.finish()
  }
  @Test func aiConsentCoversAllTransmissionPathsAndNeverReporting() {
    for path in [
      "/ai/improvements", "/ai/pdf-parses", "/ai/ats-reviews", "/applications/ai/posting-parses",
      "/agent/threads/t/messages", "/agent/attachments", "/cover-letters/l/drafts",
      "/career/generate", "/career/schedules", "/ai-providers/p/tests", "/career/voice/transcribe",
    ] {
      #expect(AIConsent.requiresConsent(method: "POST", path: path, body: nil))
    }
    #expect(!AIConsent.requiresConsent(method: "POST", path: "/ai/content-reports", body: nil))
    #expect(!AIConsent.requiresConsent(method: "GET", path: "/agent/threads/t/stream", body: nil))
    #expect(
      !AIConsent.requiresConsent(
        method: "POST", path: "/career/schedules", body: Data(#"{"enabled":false}"#.utf8)))
  }
  @Test @MainActor func accountChangeCancelsPendingDecisionAndNeverPersistsApproval() {
    AIConsent.shared.connect(scope: "server:user-a")
    AIConsent.shared.connect(scope: "server:user-b")
    #expect(AIConsent.shared.scope == "server:user-b")
    #expect(AIConsent.shared.request == nil)
    AIConsent.shared.connect(scope: nil)
  }
  @Test @MainActor func declineCancellationAndAccountSwitchBlockConsent() async throws {
    let api = DocumentAPI(
      origin: "https://consent.invalid", credential: .apiKey("fixture"),
      session: ConsentStub.session)
    for action in ["decline", "switch", "cancel", "allow"] {
      AIConsent.shared.connect(scope: "https://consent.invalid:user-a")
      let task = Task {
        try await AIConsent.shared.authorize(
          origin: api.origin, path: "/ai/improvements", body: nil, api: api)
      }
      for _ in 0..<100 {
        if AIConsent.shared.request != nil { break }
        try await Task.sleep(for: .milliseconds(10))
      }
      #expect(AIConsent.shared.request?.provider.contains("Fixture Provider") == true)
      switch action {
      case "switch": AIConsent.shared.connect(scope: "https://consent.invalid:user-b")
      case "cancel": task.cancel()
      default: AIConsent.shared.resolve(action == "allow")
      }
      do {
        let permit = try await task.value
        #expect(action == "allow")
        try AIConsent.shared.check(permit: permit)
        AIConsent.shared.connect(scope: nil)
        AIConsent.shared.connect(scope: "https://consent.invalid:user-a")
        #expect(throws: APIError.self) { try AIConsent.shared.check(permit: permit) }
      } catch { #expect(action != "allow") }
      #expect(AIConsent.shared.request == nil)
    }
    AIConsent.shared.connect(scope: nil)
  }

  @Test @MainActor func voiceConsentNamesSelectedProviderRatherThanManagedDefault() async throws {
    let api = DocumentAPI(
      origin: "https://consent.invalid", credential: .apiKey("fixture"),
      session: ConsentStub.session)
    for path in ["/career/voice/transcribe", "/career/voice/speak"] {
      AIConsent.shared.connect(scope: "voice-test")
      let task = Task {
        try await AIConsent.shared.authorize(
          origin: api.origin, path: path, body: Data(#"{"providerId":"voice"}"#.utf8), api: api)
      }
      for _ in 0..<100 {
        if AIConsent.shared.request != nil { break }
        try await Task.sleep(for: .milliseconds(10))
      }
      #expect(AIConsent.shared.request?.provider.contains("Voice Connection") == true)
      AIConsent.shared.resolve(false)
      do {
        _ = try await task.value
        Issue.record("Decline must block voice")
      } catch {}
      AIConsent.shared.connect(scope: nil)
    }
    AIConsent.shared.connect(scope: "voice-test")
    do {
      _ = try await AIConsent.shared.authorize(
        origin: api.origin, path: "/career/voice/transcribe",
        body: Data(#"{"providerId":"missing"}"#.utf8), api: api)
      Issue.record("Missing voice provider must not fall back to managed provider")
    } catch {}
    AIConsent.shared.connect(scope: nil)
  }
  @Test func voiceTranscriptNumbersMatchWebExamples() {
    #expect(
      TranscriptNumbers.digits(
        "I led a six person team. We interviewed eighteen customers. Activation went from fifty four to seventy one percent over twelve weeks."
      )
        == "I led a six person team. We interviewed 18 customers. Activation went from 54% to 71% over 12 weeks."
    )
    #expect(
      TranscriptNumbers.digits("Twenty-five per cent of one hundred and twenty users")
        == "25% of 120 users")
    #expect(
      TranscriptNumbers.digits("No one said nineteen ninety, someone said two thousand twenty six.")
        == "No one said nineteen ninety, someone said 2026.")
  }

}

private final class ConsentStub: URLProtocol, @unchecked Sendable {
  static var session: URLSession {
    let configuration = URLSessionConfiguration.ephemeral
    configuration.protocolClasses = [ConsentStub.self]
    return URLSession(configuration: configuration)
  }
  override class func canInit(with request: URLRequest) -> Bool { true }
  override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
  override func stopLoading() {}
  override func startLoading() {
    let response = HTTPURLResponse(
      url: request.url!, statusCode: 200, httpVersion: "HTTP/1.1",
      headerFields: ["Content-Type": "application/json"])!
    client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
    client?.urlProtocol(
      self,
      didLoad: Data(
        #"[{"id":"fixture","label":"Fixture Provider","provider":"fixture","enabled":true,"testStatus":"success","managed":true},{"id":"voice","label":"Voice Connection","provider":"openai","enabled":true,"testStatus":"success"}]"#
          .utf8))
    client?.urlProtocolDidFinishLoading(self)
  }
}
