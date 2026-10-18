import CryptoKit
import Foundation

/// Only context-chip choices, never conversation content. Isolated by account, server and exact thread ID.
@MainActor public enum AgentContextPreferences {
  private static func key(scope: String, threadID: String) -> String {
    "me.rxresu.agent-context."
      + SHA256.hash(data: Data((scope + "\u{0}" + threadID).utf8)).map {
        String(format: "%02x", $0)
      }.joined()
  }
  public static func read(scope: String, threadID: String) -> JSONValue? {
    UserDefaults.standard.data(forKey: key(scope: scope, threadID: threadID)).flatMap {
      try? JSONValue(data: $0)
    }
  }
  public static func write(_ context: JSONValue, scope: String, threadID: String) {
    guard let data = try? context.data() else { return }
    UserDefaults.standard.set(data, forKey: key(scope: scope, threadID: threadID))
  }
}
