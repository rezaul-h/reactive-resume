import CryptoKit
import Foundation
import Observation

/// One ephemeral consent per operation. Never stores prompts, payloads, provider keys or approval decisions.
@MainActor @Observable public final class AIConsent {
  public static let shared = AIConsent()
  public struct Request: Identifiable, Sendable {
    public let id: UUID
    public let server: String
    public let provider: String
    public let operation: String
    public let scheduled: Bool
  }
  public struct Permit: Sendable {
    fileprivate let scope: String
    fileprivate let epoch: Int
  }
  private var epoch = 0
  public private(set) var request: Request?
  public private(set) var scope: String?
  private var continuation: CheckedContinuation<Bool, Never>?
  public func connect(scope: String?) {
    guard self.scope != scope else { return }
    self.scope = scope
    epoch += 1
    resolve(false)
  }
  public func resolve(_ allowed: Bool) {
    let pending = continuation
    continuation = nil
    request = nil
    pending?.resume(returning: allowed)
  }
  public nonisolated static func requiresConsent(method: String, path: String, body: Data?) -> Bool
  {
    guard method != "GET", method != "DELETE" else { return false }
    let p = path.components(separatedBy: "?")[0]
    if p == "/ai/content-reports" { return false }
    if p == "/career/schedules" {
      return (try? JSONValue(data: body ?? Data()))?["enabled"]?.bool != false
    }
    return p.hasPrefix("/ai/") || p.contains("/ai/") || p == "/career/generate"
      || p.hasPrefix("/career/voice/") && !p.contains("transcripts")
      || p == "/agent/attachments" || p.hasPrefix("/agent/threads/") && p.hasSuffix("/messages")
      || p.hasPrefix("/agent/messages/send") || p.hasSuffix("/drafts") || p.hasSuffix("/draft")
      || p.hasPrefix("/ai-providers/") && (p.hasSuffix("/test") || p.hasSuffix("/tests"))
  }
  @discardableResult public func authorize(
    origin: String, path: String, body: Data?, api: DocumentAPI
  ) async throws -> Permit {
    guard let scope, request == nil, api.accountScope == nil || api.accountScope == scope else {
      throw Self.cancelled()
    }
    let generation = epoch
    let input = await Task.detached { try? JSONValue(data: body ?? Data()) }.value
    let providers = try await api.json("GET", "/ai-providers").array ?? []
    var providerID = input?["aiProviderId"]?.string ?? input?["providerId"]?.string
    if path == "/agent/attachments", let id = input?["threadId"]?.string {
      providerID = try await api.json("GET", "/agent/threads/" + DocumentAPI.component(id))[
        "thread"]?["aiProviderId"]?.string
    }
    if path.hasPrefix("/agent/threads/") {
      let components = path.split(separator: "/")
      if components.count >= 3 {
        providerID = try await api.json("GET", "/agent/threads/" + String(components[2]))[
          "thread"]?["aiProviderId"]?.string
      }
    }
    let testing = path.hasPrefix("/ai-providers/")
    if testing { providerID = String(path.split(separator: "/")[1]) }
    let voice = path.hasPrefix("/career/voice/")
    let usable = providers.filter {
      $0["enabled"]?.bool == true && $0["testStatus"]?.string == "success"
    }
    guard
      let provider = (voice ? nil : providers.first(where: { $0["managed"]?.bool == true }))
        ?? (providerID.flatMap { id in
          providers.first { $0["id"]?.string == id && (testing || usable.contains($0)) }
        })
        ?? (providerID == nil && !voice ? usable.first : nil)
    else {
      throw APIError.response(
        status: 400,
        body: try JSONValue.object([
          "code": .string("AI_PROVIDER_REQUIRED"),
          "message": .string(
            "Choose a tested AI provider in Settings → AI Providers before sharing data."),
        ]).data())
    }
    try Task.checkCancellation()
    guard self.scope == scope, epoch == generation, request == nil else {
      throw CancellationError()
    }
    let id = UUID()
    let host = provider["baseURL"]?.string.flatMap(URL.init(string:))?.host() ?? ""
    let destination =
      "\(provider["label"]?.string ?? "AI") (\(provider["provider"]?.string ?? "")\(host.isEmpty ? "" : " · " + host))"
    let allowed = await withTaskCancellationHandler {
      await withCheckedContinuation { continuation in
        self.continuation = continuation
        request = .init(
          id: id, server: origin, provider: destination, operation: path,
          scheduled: path == "/career/schedules")
      }
    } onCancel: {
      Task { @MainActor in if self.request?.id == id { self.resolve(false) } }
    }
    try Task.checkCancellation()
    guard allowed, self.scope == scope, epoch == generation else { throw Self.cancelled() }
    return Permit(scope: scope, epoch: generation)
  }
  public func check(permit: Permit) throws {
    guard self.scope == permit.scope, self.epoch == permit.epoch else { throw Self.cancelled() }
  }
  private nonisolated static func cancelled() -> APIError {
    APIError.response(
      status: 400,
      body: Data(
        #"{"code":"AI_CONSENT_CANCELLED","message":"Data sharing cancelled. No new AI request was sent."}"#
          .utf8))
  }
}
public enum AISafetyError: Error { case providerRequired, staleProposal }

@MainActor public enum SharedAuthorBlock {
  private static func key(_ scope: String) -> String {
    "me.rxresu.blocked-authors."
      + SHA256.hash(data: Data(scope.utf8)).map { String(format: "%02x", $0) }.joined()
  }
  public static func authors(scope: String) -> [String] {
    UserDefaults.standard.stringArray(forKey: key(scope)) ?? []
  }
  public static func set(_ username: String, blocked: Bool, scope: String) {
    var all = Set(authors(scope: scope))
    if blocked { all.insert(username.lowercased()) } else { all.remove(username.lowercased()) }
    UserDefaults.standard.set(all.sorted(), forKey: key(scope))
  }
  public static func contains(_ username: String, scope: String) -> Bool {
    authors(scope: scope).contains(username.lowercased())
  }
}
