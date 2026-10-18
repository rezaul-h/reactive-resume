import ReactiveResumeKit
import SwiftUI

/// Explicit projections of career.savedItemDataSchema. IDs and transport envelopes stay out of the UI.
struct ApplicationAIResult: View {
  let data: JSONValue

  var body: some View {
    field(nil, data["headline"] ?? data["title"])
    field("Summary", data["summary"])
    switch data["kind"]?.string {
    case "fit":
      // Requirements, preference checks and the suggested question include review actions below.
      EmptyView()
    case "briefing":
      field("Your focus", data["focus"])
      field("Opening", data["opening"])
      texts("Stories", data["stories"])
      field("Keep it honest", data["honesty"])
      field("Missing Story", data["missingStory"])
      texts("Interview Question", data["practiceQuestions"])
      // Preparation actions below already render the timed plan and its story links.
    case "practice":
      field("Question", data["question"])
      field("Your Answer", data["answer"])
      field("What Works", data["works"])
      field("Strengthen", data["strengthen"])
      field("Opening", data["opening"])
      field("Note", data["note"])
    case "debrief":
      field("Round", data["round"])
      field("Question", data["question"])
      field("Your Answer", data["answer"])
      ForEach(Array((data["verdicts"]?.array ?? []).enumerated()), id: \.offset) { _, row in
        field(row["tag"]?.string == "supported" ? "Supported" : "Observation", row["text"])
      }
      field("Next Round", data["nextRound"])
      field("Practice priority:", data["priority"])
      field("Remember", data["remember"])
      ForEach(Array((data["plan"]?.array ?? []).enumerated()), id: \.offset) { _, row in
        VStack(alignment: .leading) {
          Text(Self.weekday(row["day"]?.string ?? "" )).font(.headline)
          Text("\(Int(row["minutes"]?.number ?? 0)) Minutes").font(.caption)
          field(nil, row["task"])
        }
      }
    case "answers":
      ForEach(Array((data["answers"]?.array ?? []).enumerated()), id: \.offset) { _, row in
        field("Question", row["question"])
        field("Your Answer", row["answer"])
      }
    case "reply":
      field("Message Received", data["message"])
      texts("Requests", data["asks"])
      texts("Unconfirmed", data["unconfirmed"])
      if let offer = data["offer"], offer != .null { offerTerms(offer) }
      // The editable reply and individually selectable changes render below.
    case "offer": offerTerms(data)
    default:
      // Apply returns an answer rather than a saved item.
      field("Your Answer", data["answer"]?["text"])
    }
  }

  @ViewBuilder private func field(_ label: LocalizedStringKey?, _ value: JSONValue?) -> some View {
    if let text = value?.string, !text.isEmpty {
      VStack(alignment: .leading, spacing: 4) {
        if let label { Text(label).font(.headline) }
        AgentMarkdown(text: text)
      }
    }
  }

  @ViewBuilder private func texts(_ label: LocalizedStringKey, _ value: JSONValue?, key: String? = nil) -> some View {
    if let rows = value?.array, !rows.isEmpty {
      Text(label).font(.headline)
      ForEach(Array(rows.enumerated()), id: \.offset) { _, row in
        field(nil, key.map { row[$0] } ?? row)
      }
    }
  }

  private func offerTerms(_ terms: JSONValue) -> some View {
    Group {
      Text(LocalizedStringKey(terms["version"]?.string == "verbal" ? "Verbal Offer" : "Written Offer")).font(.headline)
      ForEach(["base", "variable", "learning"], id: \.self) { key in
        if let amount = terms[key]?.number {
          LabeledContent(LocalizedStringKey(key == "base" ? "Base Salary" : key == "variable" ? "Bonus" : "Learning Budget")) {
            Text(amount.formatted(.currency(code: terms["currency"]?.string ?? "USD")))
          }
        }
      }
      LabeledContent("Pay Period", value: Self.period(terms["period"]?.string ?? ""))
      field("Bonus Conditions", terms["variableConditions"])
      field("Equity", terms["equity"])
      field("Location", terms["location"])
      if let days = terms["officeDays"]?.number { LabeledContent("Office Days", value: Int(days).formatted()) }
      field("Leave", terms["leave"])
      field("Other Terms", terms["other"])
      if let date = terms["respondBy"]?.string.flatMap(ApplicationDates.parse) {
        LabeledContent("Respond By", value: date.formatted(date: .abbreviated, time: .shortened))
      }
    }
  }

  static func kindLabel(_ kind: String) -> String {
    switch kind {
    case "all": String(localized: "All")
    case "fit": String(localized: "Fit")
    case "briefing": String(localized: "Prepare")
    case "practice": String(localized: "Practise")
    case "debrief": String(localized: "Debrief")
    case "answers": String(localized: "Apply")
    case "reply": String(localized: "Messages")
    case "offer": String(localized: "Offer")
    default: String(localized: "Saved Work")
    }
  }

  static func evidenceStatus(_ status: String) -> String {
    switch status {
    case "supported": String(localized: "Supported")
    case "partial": String(localized: "Partly supported")
    default: String(localized: "No evidence yet")
    }
  }

  private static func period(_ period: String) -> String {
    switch period {
    case "year": String(localized: "Yearly")
    case "month": String(localized: "Monthly")
    case "hour": String(localized: "Hourly")
    default: String(localized: "Unknown")
    }
  }

  private static func weekday(_ day: String) -> String {
    let index = ["sun", "mon", "tue", "wed", "thu", "fri", "sat"].firstIndex(of: day) ?? 0
    return DateFormatter().weekdaySymbols[index]
  }
}

struct ApplicationReplyChange: View {
  let change: JSONValue
  var body: some View {
    switch change["type"]?.string {
    case "stage":
      LabeledContent("Stage", value: ApplicationStage(rawValue: change["stage"]?.string ?? "")?.title ?? "")
    case "follow-up":
      VStack(alignment: .leading) {
        Text("Follow Up").font(.headline)
        if let date = change["at"]?.string.flatMap(ApplicationDates.parse) {
          Text(date, format: .dateTime.month().day().hour().minute())
        } else { Text("None") }
        Text(change["note"]?.string ?? "")
      }
    case "offer": Text("Offer")
    default: EmptyView()
    }
  }
}
