import Foundation

public enum ApplicationCSV {
  public static let fields = [
    "company", "role", "status", "stageEnteredAt", "location", "salary", "source", "sourceUrl",
    "jobDescription", "postingSource", "notes", "tags", "contactName", "contactRole", "contactType",
    "contactEmail", "contactPhone", "archived",
  ]
  public static func parse(_ input: String) -> [[String]] {
    let chars = Array(input.hasPrefix("\u{feff}") ? String(input.dropFirst()) : input)
    var rows: [[String]] = []
    var row: [String] = []
    var cell = ""
    var quoted = false
    var i = 0
    while i < chars.count {
      let c = chars[i]
      if quoted {
        if c == "\"" {
          if i + 1 < chars.count && chars[i + 1] == "\"" {
            cell.append(c)
            i += 1
          } else {
            quoted = false
          }
        } else {
          cell.append(c)
        }
      } else if c == "\"" {
        quoted = true
      } else if c == "," {
        row.append(cell)
        cell = ""
      } else if c == "\n" || c == "\r" || c == "\r\n" {
        if c == "\r" && i + 1 < chars.count && chars[i + 1] == "\n" { i += 1 }
        row.append(cell)
        rows.append(row)
        row = []
        cell = ""
      } else {
        cell.append(c)
      }
      i += 1
    }
    if !cell.isEmpty || !row.isEmpty {
      row.append(cell)
      rows.append(row)
    }
    return rows.filter {
      $0.contains { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
    }
  }
  public static func autoMap(_ headers: [String]) -> [String] {
    let aliases = [
      "employer": "company", "organization": "company", "title": "role", "position": "role",
      "job title": "role", "stage": "status", "applied date": "stageEnteredAt",
      "stage date": "stageEnteredAt", "stage entered at": "stageEnteredAt",
      "salary range": "salary", "compensation": "salary", "note": "notes", "url": "sourceUrl",
      "link": "sourceUrl", "job url": "sourceUrl", "job posting": "sourceUrl",
      "job description": "jobDescription", "posting source": "postingSource",
      "contact name": "contactName", "contact role": "contactRole", "contact type": "contactType",
      "contact email": "contactEmail", "contact phone": "contactPhone",
    ]
    return headers.map {
      let name = $0.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
      return aliases[name] ?? fields.first { $0.lowercased() == name } ?? ""
    }
  }
  public struct Review: Sendable {
    public var rows: [JSONValue] = []
    public var skippedRows: [[String]] = []
    public var invalid: [String] = []
    public var contactsSkipped = 0
  }
  public static func map(_ table: [[String]], mapping: [String]? = nil) -> Review {
    guard let headers = table.first else { return Review() }
    let mapping = mapping ?? autoMap(headers)
    let ownExport = ["Stage History", "Timeline", "Created At", "Updated At"].allSatisfy(
      headers.contains)
    var result = Review()
    for (index, row) in table.dropFirst().enumerated() {
      var record: [String: JSONValue] = [:]
      for (column, field) in mapping.enumerated() where !field.isEmpty && column < row.count {
        var value = row[column]
        if ownExport && value.hasPrefix("\u{27}") && formula(String(value.dropFirst())) {
          value.removeFirst()
        }
        value = value.trimmingCharacters(in: .whitespacesAndNewlines)
        if !value.isEmpty { record[field] = .string(value) }
      }
      guard record["company"] != nil && record["role"] != nil else {
        result.skippedRows.append(row)
        continue
      }
      var errors: [String] = []
      if let status = record["status"]?.string {
        let stage = status.lowercased() == "rejected" ? "closed" : status.lowercased()
        if ApplicationStage(rawValue: stage) == nil { errors.append("stage") }
        record["status"] = .string(stage)
      }
      if let date = record["stageEnteredAt"]?.string {
        if date.count != 10 || ApplicationDates.parse(date).map(ApplicationDates.day) != date {
          errors.append("stage date")
        }
      }
      if let text = record["postingSource"]?.string {
        if let value = try? JSONValue(data: Data(text.utf8)), validPostingSource(value) {
          record["postingSource"] = value
        } else {
          errors.append("posting source")
        }
      }
      if !errors.isEmpty {
        result.invalid.append("Row \(index + 2): invalid \(errors.joined(separator: ", "))")
        continue
      }
      if let tags = record["tags"]?.string {
        if let parsed = try? JSONDecoder().decode([String].self, from: Data(tags.utf8)) {
          record["tags"] = .array(
            parsed.map { .string($0.trimmingCharacters(in: .whitespacesAndNewlines)) }.filter {
              $0.string != ""
            })
        } else {
          record["tags"] = .array(
            tags.components(separatedBy: CharacterSet(charactersIn: ";,|"))
              .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
              .map(JSONValue.string))
        }
      }
      if let posting = record["jobDescription"]?.string {
        record["jobDescription"] = .string(String(posting.prefix(20_000)))
      }
      let contactFields = ["Name", "Role", "Type", "Email", "Phone"]
      var contact: [String: JSONValue] = [:]
      for key in contactFields {
        contact[key.lowercased()] = record.removeValue(forKey: "contact" + key) ?? .string("")
      }
      if contact.values.contains(where: { $0.string != "" }) {
        let email = contact["email"]?.string ?? ""
        if contact["name"]?.string != ""
          && (email.isEmpty
            || email.range(of: "^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$", options: .regularExpression) != nil)
        {
          record["contacts"] = .array([.object(contact)])
        } else {
          result.contactsSkipped += 1
        }
      }
      if record.removeValue(forKey: "archived")?.string?.lowercased() == "true" {
        record["status"] = .string("closed")
      }
      result.rows.append(.object(record))
    }
    return result
  }
  private static func validPostingSource(_ value: JSONValue) -> Bool {
    guard
      ["paste", "builtin", "firecrawl", "tavily", "exa"].contains(value["method"]?.string ?? ""),
      ["text", "markdown"].contains(value["format"]?.string ?? ""), value["truncated"]?.bool != nil,
      ["unknown", "incomplete"].contains(value["completeness"]?.string ?? "")
    else { return false }
    for key in ["requestedUrl", "resolvedUrl"] {
      if let text = value[key]?.string,
        !["http", "https"].contains(URL(string: text)?.scheme ?? "")
      {
        return false
      }
    }
    for key in ["retrievedAt", "providerFetchedAt"] {
      if let text = value[key]?.string, ApplicationDates.parse(text) == nil { return false }
    }
    if let reason = value["fallbackReason"]?.string,
      ![
        "unsafe-url", "unreachable", "not-a-page", "too-large", "auth", "quota", "malformed",
        "empty", "challenge", "timeout", "unavailable", "rate-limit",
      ].contains(reason)
    {
      return false
    }
    return true
  }
  private static func formula(_ text: String) -> Bool {
    if text.hasPrefix("\t") || text.hasPrefix("\r") || text.hasPrefix("\n") { return true }
    let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines.union(.controlCharacters))
    return trimmed.first.map { "=+-@＝＋－＠".contains($0) } ?? false
  }
  public static func rows(_ rows: [[String]], guardFormulas: Bool = true) -> String {
    rows.map {
      $0.map { cell in
        let safe = guardFormulas && formula(cell) ? "\u{27}" + cell : cell
        return "\"" + safe.replacingOccurrences(of: "\"", with: "\"\"") + "\""
      }.joined(separator: ",")
    }.joined(separator: "\r\n") + "\r\n"
  }
  public static func export(_ apps: [ApplicationRecord]) -> String {
    let headers = [
      "Company", "Role", "Stage", "Stage Date", "Application Date", "Location", "Salary", "Source",
      "URL", "Job Description", "Posting Source", "Tags", "Contacts", "Notes", "Closed Reason",
      "Stage History", "Timeline", "Created At", "Updated At",
    ]
    let data = apps.map { app -> [String] in
      let timeline = app.activity.sorted { $0.at < $1.at }
      let history = timeline.filter { $0.type == "stage" }
      let posting =
        app.data["postingSource"].flatMap { $0 == .null ? nil : $0 }.flatMap { try? $0.data() }
        .flatMap {
          String(data: $0, encoding: .utf8)
        } ?? ""
      let tags =
        (try? JSONEncoder().encode(app.tags)).flatMap { String(data: $0, encoding: .utf8) } ?? ""
      let contacts =
        app.data["contacts"]?.array?.map { contact in
          ["name", "role", "type"].compactMap { contact[$0]?.string }.filter { !$0.isEmpty }.joined(
            separator: ", ")
        }.joined(separator: "\n") ?? ""
      return [
        app.company, app.role, app.stage.rawValue, ApplicationDates.day(app.stageSince),
        app.date("appliedAt").map(ApplicationDates.day) ?? "", app.text("location"),
        app.text("salary"), app.text("source"), app.text("sourceUrl"), app.text("jobDescription"),
        posting, tags, contacts, app.text("notes"), app.text("closedReason"),
        history.map { "\($0.title) (\(ApplicationDates.day($0.at)))" }.joined(separator: " → "),
        timeline.map { "\(ApplicationDates.day($0.at)): \($0.title)" }.joined(separator: "\n"),
        app.text("createdAt"), app.text("updatedAt"),
      ]
    }
    return "\u{feff}" + rows([headers] + data)
  }
}

public struct ApplicationEvent: Identifiable, Sendable {
  public var id: String
  public var applicationID: String
  public var title: String
  public var start: Date
  public var end: Date
  public var location: String
  public var notes: String
  public static func events(_ apps: [ApplicationRecord]) -> [Self] {
    apps.flatMap { app -> [Self] in
      var events = app.activity.filter { $0.type == "interview" }.map {
        Self(
          id: app.id + "-" + $0.id, applicationID: app.id,
          title: "\(app.company) · \(app.role) · \($0.title)", start: $0.at, end: $0.end,
          location: $0.text("location"), notes: $0.text("notes"))
      }
      if let date = app.date("followUpAt") {
        events.append(
          Self(
            id: app.id + "-followup", applicationID: app.id, title: "\(app.company) · Follow up",
            start: date, end: date.addingTimeInterval(1800), location: "",
            notes: app.text("followUpNote")))
      }
      return events
    }.sorted { $0.start < $1.start }
  }
  public static func ics(_ events: [Self], now: Date = .now) -> String {
    func stamp(_ date: Date) -> String {
      date.ISO8601Format().replacingOccurrences(of: "-", with: "").replacingOccurrences(
        of: ":", with: "")
    }
    func escape(_ value: String) -> String {
      value.replacingOccurrences(of: "\\", with: "\\\\").replacingOccurrences(of: ";", with: "\\;")
        .replacingOccurrences(of: ",", with: "\\,").replacingOccurrences(of: "\r\n", with: "\n")
        .replacingOccurrences(of: "\n", with: "\\n")
    }
    var lines = [
      "BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//Reactive Resume//Applications//EN",
      "CALSCALE:GREGORIAN",
    ]
    for event in events {
      lines += [
        "BEGIN:VEVENT", "UID:\(event.id)@reactive-resume", "DTSTAMP:\(stamp(now))",
        "DTSTART:\(stamp(event.start))", "DTEND:\(stamp(event.end))",
        "SUMMARY:\(escape(event.title))", "LOCATION:\(escape(event.location))",
        "DESCRIPTION:\(escape(event.notes))", "END:VEVENT",
      ]
    }
    lines.append("END:VCALENDAR")
    return lines.map { line in
      var result = ""
      var count = 0
      for character in line {
        let bytes = String(character).utf8.count
        if count + bytes > 75 {
          result += "\r\n "
          count = 1
        }
        result.append(character)
        count += bytes
      }
      return result
    }.joined(separator: "\r\n") + "\r\n"
  }
}
