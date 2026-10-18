import CryptoKit
import Foundation

/// Search caches titles only; the selected thread always loads by its exact ID.
public actor SearchThreadIndex {
  public static let shared = SearchThreadIndex()
  private var generations: [String: Int] = [:]
  private func file(_ scope: String) throws -> URL {
    let directory = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0]
      .appending(path: "ThreadSearch")
    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    let key = SHA256.hash(data: Data(scope.utf8)).map { String(format: "%02x", $0) }.joined()
    return directory.appending(path: key + ".json")
  }
  public func cached(scope: String) -> [JSONValue] {
    (try? JSONValue(data: Data(contentsOf: file(scope))).array) ?? []
  }
  public func refresh(api: DocumentAPI, scope: String) async throws -> [JSONValue] {
    let generation = generations[scope, default: 0]
    let values = try await api.json("GET", "/agent/threads").array ?? []
    guard !Task.isCancelled, generations[scope, default: 0] == generation else {
      throw CancellationError()
    }
    let titles = values.filter { $0["deletedAt"] == .null && $0["archivedAt"] == .null }.map {
      value in
      JSONValue.object([
        "id": value["id"] ?? .null, "title": value["title"] ?? .string(""),
        "scope": value["scope"] ?? .string("career"), "updatedAt": value["updatedAt"] ?? .null,
      ])
    }
    try JSONValue.array(titles).data().write(to: file(scope), options: .atomic)
    return titles
  }
  public func remove(scope: String) {
    generations[scope, default: 0] += 1
    if let file = try? file(scope) { try? FileManager.default.removeItem(at: file) }
  }
}
