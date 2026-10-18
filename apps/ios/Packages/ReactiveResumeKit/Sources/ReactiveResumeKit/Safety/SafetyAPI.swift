import Foundation

public struct SafetyAPI: Sendable {
  public let api: DocumentAPI
  public init(api: DocumentAPI) { self.api = api }
  public func report(source: String, reason: String, content: String, note: String) async throws
    -> JSONValue
  {
    try await api.json(
      "POST", "/ai/content-reports",
      body: .object([
        "source": .string(source), "reason": .string(reason), "content": .string(content),
        "note": .string(note),
      ]))
  }
}
