import Foundation
import Observation
import UserNotifications

public struct ApplicationNoteDraft: Codable, Sendable {
  public var text: String
  public var baseline: String
  public init(text: String, baseline: String) {
    self.text = text
    self.baseline = baseline
  }
}

@MainActor @Observable public final class ApplicationsStore {
  public private(set) var applications: [ApplicationRecord] = []
  public private(set) var loading = false
  public private(set) var busy = false
  public private(set) var error: APIError?
  public private(set) var reminderIDs: Set<String> = []
  public let api: ApplicationsAPI
  public let scope: String
  private let cacheTask: Task<ApplicationsCache, any Error>
  private var active = true
  private var refreshRevision = 0
  private var reminderTask: Task<Void, any Error>?
  private var started = false
  public init(origin: String, scope: String, credential: APICredential) throws {
    self.scope = scope
    api = try ApplicationsAPI(origin: origin, credential: credential, accountScope: scope)
    cacheTask = Task.detached { try ApplicationsCache.open(scope: scope) }
  }
  public func start() async {
    guard !started else { return }
    started = true
    loading = true
    defer { loading = false }
    do {
      let cache = try await cacheTask.value
      guard active else { return }
      applications = try await cache.load("snapshot", as: [ApplicationRecord].self) ?? []
      reminderIDs = try await cache.load("reminders", as: Set<String>.self) ?? []
    } catch { self.error = APIError(error) }
    await refresh()
  }
  public func refresh() async {
    guard active else { return }
    refreshRevision += 1
    let revision = refreshRevision
    do {
      let rows = try await api.list()
      guard active, revision == refreshRevision else { return }
      let cache = try await cacheTask.value
      applications = rows
      try await cache.save("snapshot", value: rows)
      error = nil
      try await reschedule()
    } catch { if active && revision == refreshRevision { self.error = APIError(error) } }
  }
  /// Mutations are serialized, never silently retried after an uncertain response.
  @discardableResult public func perform(_ action: () async throws -> Void) async -> Bool {
    guard active, !busy else { return false }
    busy = true
    defer { busy = false }
    do {
      try await action()
      await refresh()
      return true
    } catch {
      self.error = APIError(error)
      return false
    }
  }
  public func draft(id: String) async throws -> ApplicationNoteDraft? {
    let cache = try await cacheTask.value
    guard active else { throw APIError.sessionExpired }
    return try await cache.load("note-" + id, as: ApplicationNoteDraft.self)
  }
  public func saveDraft(id: String, draft: ApplicationNoteDraft?) async throws {
    let cache = try await cacheTask.value
    guard active else { throw APIError.sessionExpired }
    try await cache.save("note-" + id, value: draft)
  }
  public func setReminder(id: String, enabled: Bool) async throws -> Bool {
    if enabled {
      let center = UNUserNotificationCenter.current()
      let settings = await center.notificationSettings()
      if settings.authorizationStatus == .notDetermined {
        guard try await center.requestAuthorization(options: [.alert, .sound, .badge]) else {
          return false
        }
      } else if settings.authorizationStatus != .authorized
        && settings.authorizationStatus != .provisional
      {
        return false
      }
      reminderIDs.insert(id)
    } else {
      reminderIDs.remove(id)
    }
    let cache = try await cacheTask.value
    guard active else { throw APIError.sessionExpired }
    try await cache.save("reminders", value: reminderIDs)
    try await reschedule()
    return true
  }
  private func reschedule() async throws {
    guard active else { return }
    let previous = reminderTask
    let next = Task {
      _ = try? await previous?.value
      try await self.scheduleNow()
    }
    reminderTask = next
    try await next.value
  }
  private func scheduleNow() async throws {
    await Self.cancelReminders(scope: scope)
    guard active else { return }
    let center = UNUserNotificationCenter.current()
    let settings = await center.notificationSettings()
    guard
      settings.authorizationStatus == .authorized || settings.authorizationStatus == .provisional
    else { return }
    // iOS keeps at most 64 pending notifications. Reserve space for other local features.
    let events = ApplicationEvent.events(
      applications.filter { reminderIDs.contains($0.id) && $0.stage != .closed }
    )
    .filter { $0.start.addingTimeInterval(-900) > .now }.prefix(60)
    for event in events {
      let content = UNMutableNotificationContent()
      content.title = event.title
      content.body = event.notes.isEmpty ? "Upcoming application event in 15 minutes" : event.notes
      content.sound = .default
      let seconds = event.start.addingTimeInterval(-900).timeIntervalSinceNow
      guard active else { return }
      guard seconds > 0 else { continue }
      try await center.add(
        UNNotificationRequest(
          identifier: scope + ":application:" + event.id, content: content,
          trigger: UNTimeIntervalNotificationTrigger(timeInterval: max(1, seconds), repeats: false))
      )
    }
  }
  public func deactivate() async {
    active = false
    _ = try? await cacheTask.value
    _ = try? await reminderTask?.value
    await Self.cancelReminders(scope: scope)
  }
  public static func cancelReminders(scope: String) async {
    let center = UNUserNotificationCenter.current()
    let prefix = scope + ":application:"
    let requests = await center.pendingNotificationRequests()
    center.removePendingNotificationRequests(
      withIdentifiers: requests.filter { $0.identifier.hasPrefix(prefix) }.map(\.identifier))
    let delivered = await center.deliveredNotifications()
    center.removeDeliveredNotifications(
      withIdentifiers: delivered.filter { $0.request.identifier.hasPrefix(prefix) }.map {
        $0.request.identifier
      })
  }
}
