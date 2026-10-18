import CryptoKit
import Foundation
import SwiftData

@Model final class ApplicationsSnapshot {
  @Attribute(.unique) var key: String
  var payload: Data
  init(key: String, payload: Data) {
    self.key = key
    self.payload = payload
  }
}

/// Separate account-owned store: no changes to the document/draft store schemas.
@ModelActor public actor ApplicationsCache {
  public static func open(scope: String) throws -> ApplicationsCache {
    try FileManager.default.createDirectory(
      at: LibraryCache.directory, withIntermediateDirectories: true)
    return ApplicationsCache(
      modelContainer: try ModelContainer(
        for: ApplicationsSnapshot.self,
        configurations: ModelConfiguration(url: storeURL(scope: scope))))
  }
  private static func storeURL(scope: String) -> URL {
    let hash = SHA256.hash(data: Data(scope.utf8)).prefix(16).map { String(format: "%02x", $0) }
      .joined()
    return LibraryCache.directory.appending(path: "applications-\(hash).store")
  }
  public static func remove(scope: String) {
    for suffix in ["", "-shm", "-wal"] {
      try? FileManager.default.removeItem(
        at: URL(filePath: storeURL(scope: scope).path(percentEncoded: false) + suffix))
    }
  }
  func load<T: Decodable & Sendable>(_ key: String, as type: T.Type) throws -> T? {
    guard let data = try read(key) else { return nil }
    return try JSONDecoder().decode(type, from: data)
  }
  func save<T: Encodable & Sendable>(_ key: String, value: T?) throws {
    try write(key, data: value.map { try JSONEncoder().encode($0) })
  }
  private func read(_ key: String) throws -> Data? {
    try modelContext.fetch(FetchDescriptor<ApplicationsSnapshot>()).first { $0.key == key }?.payload
  }
  private func write(_ key: String, data: Data?) throws {
    let existing = try modelContext.fetch(FetchDescriptor<ApplicationsSnapshot>()).first {
      $0.key == key
    }
    if let data {
      if let existing {
        existing.payload = data
      } else {
        modelContext.insert(ApplicationsSnapshot(key: key, payload: data))
      }
    } else if let existing {
      modelContext.delete(existing)
    }
    try modelContext.save()
  }
}
