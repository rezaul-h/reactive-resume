import ReactiveResumeKit
import SwiftUI

struct ApplicationParticipants: View {
  let interview: ApplicationEntry
  var body: some View {
    LabeledContent("Scheduled", value: interview.at.formatted())
    Text(interview.text("location"))
    if let url = URL(string: interview.text("location")), ["https", "http"].contains(url.scheme) {
      Link("Join Interview", destination: url)
    }
    ForEach(Array((interview.data["participants"]?.array ?? []).enumerated()), id: \.offset) { _, person in
      VStack(alignment: .leading) {
        Text(person["name"]?.string ?? "Participant").font(.headline)
        Text(person["role"]?.string ?? "")
        if let url = URL(string: person["profileUrl"]?.string ?? ""), ["https", "http"].contains(url.scheme) {
          Link("Open Participant Profile", destination: url)
        }
      }
    }
  }
}

struct ApplicationPreparationActions: View {
  let application: ApplicationRecord
  let interviewID: String
  let data: JSONValue
  let itemID: String
  let stories: [JSONValue]
  let workspace: JSONValue
  let save: ([String: JSONValue]) async -> Bool

  private var key: String { "plan:" + itemID }
  var body: some View {
    ForEach(Array((data["plan"]?.array ?? []).enumerated()), id: \.offset) { index, row in
      VStack(alignment: .leading, spacing: 8) {
        Toggle(
          (row["title"]?.string ?? "Preparation") + " · " + String(Int(row["minutes"]?.number ?? 0)) + " min",
          isOn: Binding(
            get: { workspace["ticks"]?[key]?.array?.contains(.string(String(index))) == true },
            set: { on in
              Task {
                var ticks = workspace["ticks"] ?? .object([:])
                var values = ticks[key]?.array ?? []
                values.removeAll { $0 == .string(String(index)) }
                if on { values.append(.string(String(index))) }
                ticks[key] = .array(values)
                _ = await save(["ticks": ticks])
              }
            }))
        Text(row["detail"]?.string ?? "").foregroundStyle(.secondary)
        switch row["action"]?.string {
        case "practise":
          NavigationLink("Practise This Answer") {
            ApplicationAIView(application: application, tab: "Practise", initialInterview: interviewID, initiallySpoken: true)
          }
        case "story":
          if let story = stories.first(where: { $0["id"] == row["storyId"] }) {
            NavigationLink("Open Story") { KnowledgeEditor(input: .init(kind: "story", value: story), reload: {}) }
          } else {
            Text("This story is unavailable. Review it in Career Knowledge.").foregroundStyle(.secondary)
          }
        case "draft-story":
          NavigationLink("Draft Story") { KnowledgeEditor(input: .init(kind: "story", value: nil), reload: {}) }
        case "questions":
          Text("Review the questions below and your saved questions above.").font(.caption)
        default: EmptyView()
        }
      }
    }
    ForEach(Array((data["questions"]?.array ?? []).enumerated()), id: \.offset) { _, question in
      VStack(alignment: .leading) {
        Text(question["text"]?.string ?? "")
        Text(question["origin"]?.string ?? "").font(.caption).foregroundStyle(.secondary)
        ShareLink("Copy or Share Question", item: question["text"]?.string ?? "")
        Button("Save to Questions") {
          Task {
            var questions = workspace["questions"]?.array ?? []
            questions.append(question)
            _ = await save(["questions": .array(questions)])
          }
        }.disabled((workspace["questions"]?.array?.count ?? 0) >= 20 ||
          workspace["questions"]?.array?.contains { $0["text"] == question["text"] } == true)
      }
    }
    ForEach(["focus", "opening", "honesty"], id: \.self) { field in
      if let text = data[field]?.string, !text.isEmpty {
        LabeledContent(field.capitalized, value: text)
      }
    }
    ShareLink("Copy or Share Briefing", item: ["focus", "opening", "honesty"].compactMap { data[$0]?.string }.joined(separator: "\n\n"))
  }
}
