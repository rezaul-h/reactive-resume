import Foundation

public enum DocumentInputValidation {
  /// Server/JavaScript limits count UTF-16 code units. Never truncate user input.
  public static func validName(_ name: String) -> Bool {
    (1...100).contains(name.trimmingCharacters(in: .whitespacesAndNewlines).utf16.count)
  }

  public static func validTags(_ tags: [String]) -> Bool {
    tags.count <= 20 && tags.allSatisfy { $0.utf16.count <= 40 }
  }

  public static func replacingSharedTags(_ current: [String], shared: [String], next: [String]) -> [String] {
    let removed = Set(shared).subtracting(next)
    let added = next.filter { !shared.contains($0) }
    return current.filter { !removed.contains($0) } + added.filter { !current.contains($0) }
  }
}
