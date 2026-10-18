import Foundation
import Observation

public enum CareerParity {
  public static func sameTerms(_ a: JSONValue, _ b: JSONValue) -> Bool {
    guard let currency = a["currency"]?.string, !currency.isEmpty,
      let period = a["period"]?.string, ["hour", "month", "year"].contains(period)
    else { return false }
    return currency == b["currency"]?.string && period == b["period"]?.string
  }
  public static func difference(_ a: JSONValue, _ b: JSONValue, key: String) -> Double? {
    guard sameTerms(a, b), let x = a[key]?.number, let y = b[key]?.number else { return nil }
    return x - y
  }
  public static func eligibleFact(_ fact: JSONValue) -> Bool {
    fact["applicationId"]?.string == nil && fact["status"]?.string == "active"
  }
  public static func evidenceChanged(_ story: JSONValue, facts: [JSONValue]) -> Bool {
    guard let updated = ApplicationDates.parse(story["updatedAt"]?.string ?? "") else {
      return false
    }
    let ids = story["data"]?["factIds"]?.array?.compactMap(\.string) ?? []
    return facts.contains { fact in
      guard ids.contains(fact["id"]?.string ?? ""),
        let at = ApplicationDates.parse(fact["revisions"]?.array?.last?["at"]?.string ?? "")
      else { return false }
      return at > updated
    }
  }
  /// Preserve local wall-clock time across daylight-saving changes.
  public static func rollForward(_ at: Date, days: Int, zone: TimeZone, now: Date = .now) -> Date {
    guard at <= now, days > 0 else { return at }
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = zone
    let elapsed = calendar.dateComponents([.day], from: at, to: now).day ?? 0
    var steps = max(1, elapsed / days)
    var next = calendar.date(byAdding: .day, value: steps * days, to: at) ?? at
    while next <= now {
      steps += 1
      guard let candidate = calendar.date(byAdding: .day, value: steps * days, to: at),
        candidate > next
      else { return at }
      next = candidate
    }
    return next
  }
}

/// Pending rows stay hidden until their exact mutation finishes. Undo cancels only before commit.
@MainActor @Observable public final class CareerDeferredActions {
  public private(set) var pending: [String: String] = [:]
  public private(set) var committing: Set<String> = []
  public private(set) var failure: (any Error)?
  private var tasks: [String: Task<Void, Never>] = [:]
  public init() {}
  public func schedule(
    id: String, label: String, delay: Duration = .seconds(5),
    commit: @escaping @MainActor () async throws -> Void
  ) {
    guard pending[id] == nil else { return }
    failure = nil
    pending[id] = label
    tasks[id] = Task {
      do { try await Task.sleep(for: delay) } catch { return }
      guard !Task.isCancelled else { return }
      committing.insert(id)
      do { try await commit() } catch { failure = error }
      pending[id] = nil
      committing.remove(id)
      tasks[id] = nil
    }
  }
  public func undo(_ id: String) {
    guard !committing.contains(id) else { return }
    tasks.removeValue(forKey: id)?.cancel()
    pending[id] = nil
  }
  public func cancelPending() {
    for id in Array(pending.keys) { undo(id) }
  }
}
