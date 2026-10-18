import CryptoKit
import Foundation

/// One account's read snapshots and unsent form drafts. No automatic server writes.
/// Disk IO is actor-isolated; a retired instance rejects late network/form writes after sign-out.
public actor CareerCache {
  private let directory: URL
  private var active = true
  private var draftTokens: [String: UUID] = [:]
  public init(scope: String, root: URL? = nil) {
    let hash = SHA256.hash(data: Data(scope.utf8)).map { String(format: "%02x", $0) }.joined()
    directory = (root ?? URL.applicationSupportDirectory).appending(
      path: "Career/" + hash, directoryHint: .isDirectory)
  }
  private func file(_ key: String) -> URL {
    let hash = SHA256.hash(data: Data(key.utf8)).map { String(format: "%02x", $0) }.joined()
    return directory.appending(path: hash + ".json")
  }
  public func read(_ key: String) -> JSONValue? {
    guard active, let bytes = try? Data(contentsOf: file(key)) else { return nil }
    return try? JSONValue(data: bytes)
  }
  public func write(_ value: JSONValue, key: String) throws {
    guard active else { return }
    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    try value.data().write(
      to: file(key), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
  }
  public func beginDraft(_ key: String) -> UUID {
    let token = UUID()
    draftTokens[key] = token
    return token
  }
  public func writeDraft(_ value: JSONValue, key: String, token: UUID) throws {
    guard draftTokens[key] == token else { return }
    try write(value, key: key)
  }
  public func discardDraft(_ key: String, token: UUID) throws {
    guard draftTokens[key] == token else { return }
    draftTokens[key] = nil
    try remove(key)
  }
  public func remove(_ key: String) throws {
    guard active else { return }
    let url = file(key)
    if FileManager.default.fileExists(atPath: url.path) {
      try FileManager.default.removeItem(at: url)
    }
  }
  public func deactivate(remove: Bool = false) throws {
    active = false
    if remove, FileManager.default.fileExists(atPath: directory.path) {
      try FileManager.default.removeItem(at: directory)
    }
  }
}
