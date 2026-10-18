import ReactiveResumeKit
import SwiftUI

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
          offers.first { $0["id"]?.string == a }, offers.first { $0["id"]?.string == b },
        ]
        .compactMap { $0 }
        ForEach(Array(pair.enumerated()), id: \.offset) { _, offer in
          Section(company(offer)) { AIResultView(value: offer["data"] ?? .null) }
        }
        if pair.count == 2, a != b {
          Section("Comparison") {
            if let x = pair[0]["data"], let y = pair[1]["data"],
              x["currency"] == y["currency"],
              x["period"] == y["period"], let baseX = x["base"]?.number,
              let baseY = y["base"]?.number
            {
              LabeledContent(
                "Base Pay Difference",
                value: (baseX - baseY).formatted(
                  .currency(code: x["currency"]?.string ?? "USD"))
              )
            } else {
              Text(
                "Different currencies, pay periods or unknown pay cannot be compared without guessing."
              )
            }
            AIResultView(value: profile)
            NavigationLink("Plan What to Ask") {
              AgentThreadsView(offerIDs: [a, b])
            }
          }
        }
      }
    }.task { await load() }.refreshable { await load() }
  }
  private func company(_ value: JSONValue) -> String {
    value["application"]?["company"]?.string ?? "Deleted Application"
  }
  private func picker(_ title: String, selection: Binding<String>) -> some View {
    Picker(LocalizedStringKey(title), selection: selection) {
      Text("None").tag("")
      ForEach(Array(offers.enumerated()), id: \.offset) { _, offer in
        Text(company(offer)).tag(offer["id"]?.string ?? "")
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
