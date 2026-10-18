import Foundation

/// Lossless snapshot; API writes decode into the generated request types at the boundary.
public struct ApplicationRecord: Identifiable, Hashable, Codable, Sendable {
  public var data: JSONValue
  public init(_ data: JSONValue) { self.data = data }
  public var id: String { text("id") }
  public func text(_ key: String) -> String { data[key]?.string ?? "" }
  public var company: String { text("company") }
  public var role: String { text("role") }
  public var stage: ApplicationStage { ApplicationStage(rawValue: text("status")) ?? .saved }
  public var tags: [String] { data["tags"]?.array?.compactMap(\.string) ?? [] }
  public var activity: [ApplicationEntry] {
    data["activity"]?.array?.map(ApplicationEntry.init) ?? []
  }
  public func date(_ key: String) -> Date? { ApplicationDates.parse(text(key)) }
  public var stageSince: Date {
    activity.filter { $0.type == "stage" && $0.text("stage") == stage.rawValue }.map(\.at).max()
      ?? date("appliedAt") ?? .distantPast
  }
  public var furthestStage: Int {
    let names = [stage.rawValue] + activity.filter { $0.type == "stage" }.map { $0.text("stage") }
    return names.map { name in ApplicationStage.pipeline.firstIndex { $0.rawValue == name } ?? -1 }
      .max() ?? -1
  }
  public var sentAt: Date {
    activity.filter {
      $0.type == "stage"
        && ["applied", "screening", "interview", "offer"].contains($0.text("stage"))
    }
    .map(\.at).min() ?? date("appliedAt") ?? .distantPast
  }
  public var replyAt: Date? {
    activity.filter {
      $0.type == "stage" && $0.at >= sentAt
        && (["screening", "interview", "offer"].contains($0.text("stage"))
          || ($0.text("stage") == "closed" && text("closedReason") == "not-selected"))
    }.map(\.at).min()
  }
  public func nextStep(now: Date = .now) -> ApplicationNextStep {
    if stage == .closed { return .closed }
    if let interview = activity.filter({ $0.type == "interview" && $0.end >= now }).sorted(by: {
      $0.at < $1.at
    }).first {
      return .interview(interview)
    }
    if let at = date("followUpAt") { return .followUp(at, text("followUpNote"), at < now) }
    if stage == .saved { return .notApplied }
    let days = max(0, Int(now.timeIntervalSince(stageSince) / 86400))
    return stage == .applied && days >= 10 ? .noReply(days) : .waiting(days)
  }
  public var currentStageEntryID: String? {
    activity.filter { $0.type == "stage" && $0.text("stage") == stage.rawValue }.max {
      $0.at < $1.at
    }?.id
  }
}

public struct ApplicationEntry: Identifiable, Hashable, Sendable {
  public var data: JSONValue
  public init(_ data: JSONValue) { self.data = data }
  public var id: String { text("id") }
  public var type: String { text("type") }
  public func text(_ key: String) -> String { data[key]?.string ?? "" }
  public var at: Date { ApplicationDates.parse(text("at")) ?? .distantPast }
  public var end: Date { at.addingTimeInterval((data["durationMinutes"]?.number ?? 60) * 60) }
  public var title: String {
    switch type {
    case "stage": ApplicationStage(rawValue: text("stage"))?.title ?? text("stage")
    case "interview": text("kind").capitalized + " interview"
    default: text("text")
    }
  }
}
public enum ApplicationStage: String, CaseIterable, Identifiable, Codable, Sendable {
  case saved, applied, screening, interview, offer, closed
  public var id: String { rawValue }
  public var title: String {
    switch self {
    case .saved: String(localized: "Saved")
    case .applied: String(localized: "Applied")
    case .screening: String(localized: "Screening")
    case .interview: String(localized: "Interview")
    case .offer: String(localized: "Offer")
    case .closed: String(localized: "Closed")
    }
  }
  public static func closedReasonTitle(_ reason: String) -> String {
    switch reason {
    case "accepted": String(localized: "Accepted offer")
    case "not-selected": String(localized: "Not selected")
    case "withdrew": String(localized: "I withdrew")
    case "accepted-other": String(localized: "Accepted another offer")
    case "no-response": String(localized: "No response")
    default: String(localized: "Unknown")
    }
  }
  public static let pipeline: [Self] = [.saved, .applied, .screening, .interview, .offer]
  public static let listOrder: [Self] = [.interview, .offer, .screening, .applied, .saved, .closed]
  public static let closedReasons = [
    "accepted", "not-selected", "withdrew", "accepted-other", "no-response",
  ]
  public var next: Self? {
    guard let index = Self.pipeline.firstIndex(of: self), index + 1 < Self.pipeline.count else {
      return nil
    }
    return Self.pipeline[index + 1]
  }
}
public enum ApplicationNextStep: Hashable, Sendable {
  case interview(ApplicationEntry)
  case followUp(Date, String, Bool)
  case noReply(Int)
  case waiting(Int)
  case notApplied, closed
  public var date: Date? {
    switch self {
    case .interview(let entry): entry.at
    case .followUp(let date, _, _): date
    default: nil
    }
  }
  public var title: String {
    switch self {
    case .interview(let entry): entry.title
    case .followUp(_, let note, let overdue):
      (overdue ? "Overdue: " : "") + (note.isEmpty ? "Follow up" : note)
    case .noReply(let days): "No reply in \(days) days · Follow up"
    case .waiting(let days): "Waiting · \(days) days in stage"
    case .notApplied: "Not applied yet"
    case .closed: "Closed"
    }
  }
}
public enum ApplicationDates {
  public static func parse(_ value: String) -> Date? {
    (try? Date(value, strategy: .iso8601))
      ?? (try? Date(value, strategy: .iso8601.year().month().day().dateSeparator(.dash)))
  }
  public static func localDay(_ value: Date) -> String {
    let parts = Calendar.current.dateComponents([.year, .month, .day], from: value)
    return String(format: "%04d-%02d-%02d", parts.year ?? 1970, parts.month ?? 1, parts.day ?? 1)
  }
  public static func day(_ value: Date) -> String { String(value.ISO8601Format().prefix(10)) }
}
