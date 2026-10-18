import Foundation

/// Only known in-app notice destinations. Never substitute another application or schedule.
public enum CareerNoticeDestination: Equatable, Sendable {
  case opportunities
  case application(id: String, tab: String)
  case schedule(id: String)
  case today

  public static func resolve(_ notice: JSONValue) -> Self? {
    if notice["notice"]?["type"]?.string == "opportunities" { return .opportunities }
    guard let raw = notice["url"]?.string, raw.hasPrefix("/"), !raw.hasPrefix("//"),
      let url = URLComponents(string: raw), url.host == nil, url.scheme == nil
    else { return nil }
    let parts = url.path.split(separator: "/").map(String.init)
    if parts == ["dashboard", "career"] {
      if let id = url.queryItems?.first(where: { $0.name == "schedule" })?.value, !id.isEmpty {
        return .schedule(id: id)
      }
      return .today
    }
    if parts.count == 3 || parts.count == 4, parts.prefix(2) == ["dashboard", "applications"],
      !parts[2].isEmpty
    {
      let tabs = [
        "fit": "Fit", "apply": "Apply", "prepare": "Prepare", "practise": "Practise",
        "debrief": "Debrief", "messages": "Messages", "saved": "Saved",
      ]
      if parts.count == 3 { return .application(id: parts[2], tab: "Overview") }
      if let tab = tabs[parts[3]] { return .application(id: parts[2], tab: tab) }
    }
    return nil
  }
}
