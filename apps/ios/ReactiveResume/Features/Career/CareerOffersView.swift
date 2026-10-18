import ReactiveResumeKit
import SwiftUI
import UIKit

struct CareerOffersView: View {
  @Environment(SessionModel.self) private var session
  @State private var offers: [JSONValue] = []
  @State private var profile: JSONValue = .null
  @State private var a = ""
  @State private var b = ""
  @State private var error: String?
  var body: some View {
    List {
      if let error {
        Text(error).foregroundStyle(.red)
        Button("Try Again") { Task { await load() } }
      }
      if offers.isEmpty {
        ContentUnavailableView(
          "No Offers Yet", systemImage: "doc.text.magnifyingglass",
          description: Text("Paste an offer into an application's Messages tab."))
      } else {
        picker("First Offer", selection: $a)
        picker("Second Offer", selection: $b)
        let pair = [
          offers.first { $0["id"]?.string == a },
          b == a ? nil : offers.first { $0["id"]?.string == b },
        ]
        .compactMap { $0 }
        Button("Swap") {
          let old = a
          a = b
          b = old
        }.disabled(pair.count != 2 || a == b)
        ForEach(Array(pair.enumerated()), id: \.offset) { index, offer in
          Section(company(offer)) {
            Text(offer["application"]?["role"]?.string ?? "")
            Text(
              (offer["data"]?["version"]?.string == "verbal" ? "Verbal Offer" : "Written Offer")
                + " · " + (offer["createdAt"]?.string ?? "")
            ).font(.caption)
            offerRows(
              offer["data"] ?? .null,
              other: pair.count == 2 && a != b ? pair[1 - index]["data"] : nil)
          }
        }
        Section("Questions to Ask") {
          let questions = questionsFor(pair)
          ForEach(questions, id: \.self) { Text($0).textSelection(.enabled) }
          if questions.isEmpty { Text("Offers cover all terms compared here.") }
          if let priorities = profile["priorities"]?.string, !priorities.isEmpty {
            Text("You said: \(priorities)")
          }
          Button("Copy Questions") {
            UIPasteboard.general.string = questions.joined(separator: "\n")
          }
          .disabled(questions.isEmpty)
          NavigationLink("Plan What to Ask") {
            AgentThreadsView(offerIDs: pair.compactMap { $0["id"]?.string })
          }
        }
        Text(
          "Totals are not added up. Bonus and equity depend on conditions; equity value is uncertain. Read the original offers."
        )
        .font(.footnote).foregroundStyle(.secondary)

      }
    }.task { await load() }.refreshable { await load() }
  }
  private func money(_ terms: JSONValue, _ amount: Double) -> String {
    amount.formatted(.currency(code: terms["currency"]?.string ?? "USD"))
      + " / " + (terms["period"]?.string ?? "Unknown")
  }
  @ViewBuilder private func offerRows(_ terms: JSONValue, other: JSONValue?) -> some View {
    ForEach(["base", "variable", "learning"], id: \.self) { key in
      LabeledContent(
        key == "base" ? "Base Salary" : key == "variable" ? "Bonus" : "Learning Budget",
        value: terms[key]?.number.map { money(terms, $0) } ?? "Unknown")
      if let other, let delta = CareerParity.difference(terms, other, key: key), delta > 0 {
        Text("\(money(terms, delta)) more").font(.caption)
      } else if let other, terms[key]?.number != nil, other[key]?.number != nil,
        !CareerParity.sameTerms(terms, other)
      {
        Text("Different currency or pay period; not compared.").font(.caption)
      }
      if key == "variable", let conditions = terms["variableConditions"]?.string,
        !conditions.isEmpty
      {
        Text(conditions).font(.footnote)
      }
    }
    LabeledContent("Equity", value: terms["equity"]?.string?.nonempty ?? "Unknown")
    if terms["equity"]?.string?.nonempty != nil {
      Text("Value, valuation and dilution uncertain.").font(.caption)
    }
    LabeledContent("Where You Work", value: terms["location"]?.string?.nonempty ?? "Unknown")
    LabeledContent(
      "Office Days per Week",
      value: terms["officeDays"]?.number.map { String(Int($0)) } ?? "Unknown")
    ForEach(["leave", "other", "respondBy"], id: \.self) { key in
      LabeledContent(
        key == "leave" ? "Leave" : key == "other" ? "Other Benefits" : "Respond By",
        value: key == "respondBy"
          ? ApplicationDates.parse(terms[key]?.string ?? "")?.formatted() ?? "Unknown"
          : terms[key]?.string?.nonempty ?? "Unknown")
    }
    if let deadline = ApplicationDates.parse(terms["respondBy"]?.string ?? ""),
      deadline.timeIntervalSinceNow < 48 * 3600
    {
      Label(
        deadline < .now ? "Response Overdue" : "Response Due Within 48 Hours", systemImage: "clock"
      )
      .foregroundStyle(.orange)
    }
    if let minimum = profile["minBase"], let amount = minimum["amount"]?.number {
      if CareerParity.sameTerms(terms, minimum), let base = terms["base"]?.number {
        Label(
          base >= amount ? "Meets Minimum Base Pay" : "Below Minimum Base Pay",
          systemImage: base >= amount ? "checkmark.circle" : "exclamationmark.circle")
      } else {
        Text("Minimum base pay cannot be checked: unknown pay or different terms.")
      }
    }
    if let max = profile["maxOfficeDays"]?.number, let days = terms["officeDays"]?.number {
      Label(
        days <= max ? "Within Office Day Limit" : "Over Office Day Limit",
        systemImage: days <= max ? "checkmark.circle" : "exclamationmark.circle")
    }
    if let place = terms["location"]?.string?.nonempty,
      let places = profile["locations"]?.array?.compactMap(\.string), !places.isEmpty
    {
      let matched = places.contains {
        place.localizedLowercase.contains($0.localizedLowercase)
          || $0.localizedLowercase.contains(place.localizedLowercase)
      }
      Label(
        matched ? "Preferred Location" : "Not One of Your Preferred Locations",
        systemImage: matched ? "checkmark.circle" : "questionmark.circle")
    }
  }
  private func questionsFor(_ pair: [JSONValue]) -> [String] {
    let checks: [(String, (JSONValue) -> Bool)] = [
      ("What is the base salary, and is it negotiable?", { $0["base"]?.number == nil }),
      ("Is there a bonus, and what does it depend on?", { $0["variable"]?.number == nil }),
      (
        "How is the bonus decided, and how much was paid last year?",
        { $0["variable"]?.number != nil && $0["variableConditions"]?.string?.nonempty != nil }
      ),
      ("Is equity part of the offer?", { $0["equity"]?.string?.nonempty == nil }),
      (
        "What is the equity worth: strike price, valuation, vesting and exercise window?",
        { $0["equity"]?.string?.nonempty != nil }
      ),
      ("How many days per week are expected in the office?", { $0["officeDays"]?.number == nil }),
      ("How many days of leave come with it?", { $0["leave"]?.string?.nonempty == nil }),
      ("Is there a learning budget?", { $0["learning"]?.number == nil }),
      ("Which other benefits come with it?", { $0["other"]?.string?.nonempty == nil }),
      ("When do they need your answer?", { $0["respondBy"]?.string?.nonempty == nil }),
    ]
    return checks.compactMap { question, missing in
      let who = pair.filter { missing($0["data"] ?? .null) }
      guard !who.isEmpty else { return nil }
      return question + " · Ask " + who.map(company).joined(separator: ", ")
    }
  }
  private func company(_ value: JSONValue) -> String {
    value["application"]?["company"]?.string ?? "Deleted Application"
  }
  private func picker(_ title: String, selection: Binding<String>) -> some View {
    Picker(LocalizedStringKey(title), selection: selection) {
      Text("None").tag("")
      ForEach(Array(offers.enumerated()), id: \.offset) { _, offer in
        Text(
          company(offer) + " · " + (offer["data"]?["version"]?.string ?? "") + " · "
            + (offer["createdAt"]?.string ?? "")
        )
        .tag(offer["id"]?.string ?? "")
        .disabled(offer["id"]?.string == (title == "First Offer" ? b : a))
      }
    }
  }
  private func load() async {
    guard let api = session.aiAPI else { return }
    let cache = session.careerCache
    if offers.isEmpty, let snapshot = await cache?.read("offers") {
      offers = snapshot["offers"]?.array ?? []
      profile = snapshot["profile"] ?? .null
    }
    do {
      offers = try await api.json("GET", "/career/saved?kind=offer").array ?? []
      profile = try await api.json("GET", "/career/profile")
      if a.isEmpty { a = offers.first?["id"]?.string ?? "" }
      if b.isEmpty {
        b =
          offers.first { $0["applicationId"] != offers.first?["applicationId"] }?["id"]?
          .string
          ?? ""
      }
      try? await cache?.write(
        .object(["offers": .array(offers), "profile": profile]), key: "offers")
      error = nil
    } catch { self.error = AIErrorText.describe(error) }
  }
}

extension String {
  fileprivate var nonempty: String? {
    trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : self
  }
}
