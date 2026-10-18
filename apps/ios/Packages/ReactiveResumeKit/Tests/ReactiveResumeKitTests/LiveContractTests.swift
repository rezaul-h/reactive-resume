import Foundation
import HTTPTypes
import OpenAPIRuntime
import OpenAPIURLSession
import Testing

@testable import ReactiveResumeKit

/// Explicitly opt in on a disposable local installation. Never use a personal account.
struct LiveContractTests {
  @Test(.enabled(if: ProcessInfo.processInfo.environment["RR_LIVE_SERVER"] != nil))
  func documentsConflictGateAndNativeRender() async throws {
    let environment = ProcessInfo.processInfo.environment
    let origin = try #require(environment["RR_LIVE_SERVER"])
    let host = URL(string: origin)?.host()
    #expect(host == "localhost" || host == "127.0.0.1")
    guard host == "localhost" || host == "127.0.0.1" else { return }
    let key = try #require(environment["RR_LIVE_API_KEY"])
    let client = try Client(origin: origin, credential: .apiKey(key))
    let api = DocumentAPI(origin: origin, credential: .apiKey(key))
    let id = try await client.createResume(
      body: .json(.init(name: "LIVE1 Swift", tags: [], withSampleData: false))
    ).ok.body.json
    let removal: JSONValue = .object(["type": .string("resume"), "id": .string(id)])
    func cleanup() async throws {
      _ = try await api.json("POST", "/documents/trash", body: removal)
      _ = try await api.json("POST", "/documents/purge", body: removal)
    }
    do {
      let documents = try await client.listDocuments().ok.body.json
      #expect(documents.contains { $0.id == id })
      let typed = try await client.getResume(path: .init(id: id)).ok.body.json
      #expect(typed.id == id)
      let baseline = try await api.read(.resume, id: id)
      var edited = baseline
      edited[path: ["data", "basics", "name"]] = .string("LIVE1 Swift Updated")
      let body = DocumentAPI.Kind.resume.saveBody(
        document: edited, baseline: baseline, sessionID: UUID().uuidString, force: false)
      _ = try await api.update(.resume, id: id, body: body)
      do {
        _ = try await api.update(.resume, id: id, body: body)
        Issue.record("Stale write unexpectedly succeeded")
      } catch {
        #expect(DocumentAPI.Kind.resume.isConflict(error))
        guard case .server(let failure) = error else { throw error }
        #expect(failure.status == 409 && failure.code == "RESUME_VERSION_CONFLICT")
      }
      let fetched = try await api.read(.resume, id: id)
      #expect(fetched[path: ["data", "basics", "name"]]?.string == "LIVE1 Swift Updated")
      try renderOnHost(fetched)

      // Swift test bundles have no app build. Override identity at the actual network boundary;
      // production AuthMiddleware still decodes and observes the real server's rejection.
      let gated = Client(
        serverURL: URL(string: origin + "/api/openapi")!,
        transport: OutdatedLiveTransport(), middlewares: [AuthMiddleware(credential: .apiKey(key))])
      do {
        _ = try await gated.listDocuments()
        Issue.record("Build 1 must be rejected (server minimum must exceed 1)")
      } catch {
        guard case .server(let failure) = APIError(error) else { throw error }
        #expect(failure.status == 426 && failure.code == "APP_UPDATE_REQUIRED")
      }
      let answer = await CompatibilityStore.shared.answer(origin: origin)
      #expect(AppCompatibility.blocked(build: 1, minimum: answer?.minimum))
    } catch {
      try await cleanup()
      throw error
    }
    try await cleanup()
    print(
      "LIVE1 Swift: documents, create/read/update, stale conflict, 426 gate, C-ABI render passed")
  }

  private func renderOnHost(_ document: JSONValue) throws {
    var root = URL(fileURLWithPath: #filePath)
    for _ in 0..<7 { root.deleteLastPathComponent() }
    let input = FileManager.default.temporaryDirectory.appending(
      path: "rr-live-swift-" + UUID().uuidString + ".json")
    defer { try? FileManager.default.removeItem(at: input) }
    try document.data().write(to: input)
    let process = Process()
    process.executableURL = URL(fileURLWithPath: "/usr/bin/env")
    process.arguments = [
      "python3", root.appending(path: "tests/native/render-live-resume.py").path(), input.path(),
    ]
    try process.run()
    process.waitUntilExit()
    #expect(process.terminationStatus == 0)
  }
}

private struct OutdatedLiveTransport: ClientTransport {
  func send(_ request: HTTPTypes.HTTPRequest, body: HTTPBody?, baseURL: URL, operationID: String)
    async throws -> (HTTPTypes.HTTPResponse, HTTPBody?)
  {
    var request = request
    request.headerFields[HTTPField.Name("X-Client")!] = "ios/1.0.0 (1)"
    return try await URLSessionTransport().send(
      request, body: body, baseURL: baseURL, operationID: operationID)
  }
}
