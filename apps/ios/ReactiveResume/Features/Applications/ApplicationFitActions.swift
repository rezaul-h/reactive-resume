import ReactiveResumeKit
import SwiftUI

struct ApplicationFitActions: View {
  let data: JSONValue
  let workspace: JSONValue
  let facts: [JSONValue]
  let save: ([String: JSONValue]) async -> Bool
  let remember: (String) async -> String?

  var body: some View {
    ForEach(Array((data["requirements"]?.array ?? []).enumerated()), id: \.offset) { _, requirement in
      let text = requirement["text"]?.string ?? "Requirement"
      let fact = facts.first { $0["id"] == workspace["evidence"]?[text] }
      ApplicationEvidenceRow(
        requirement: requirement, fact: fact,
        save: { id in
          var evidence = workspace["evidence"] ?? .object([:])
          evidence[text] = .string(id)
          return await save(["evidence": evidence])
        }, remember: remember
      ).id(text)
    }
    ForEach(Array((data["checks"]?.array ?? []).enumerated()), id: \.offset) { _, check in
      VStack(alignment: .leading, spacing: 6) {
        Label(
          check["label"]?.string ?? "Requirement Check",
          systemImage: check["met"] == .bool(true) ? "checkmark.circle" :
            check["met"] == .bool(false) ? "xmark.circle" : "questionmark.circle")
        Text(check["text"]?.string ?? "")
        Text(LocalizedStringKey(check["met"] == .bool(true) ? "Met" : check["met"] == .bool(false) ? "Not Met" : "Unknown"))
          .font(.caption).foregroundStyle(.secondary)
      }
    }
    if let ask = data["ask"]?["text"]?.string {
      LabeledContent("Question", value: ask)
      if let person = data["ask"]?["person"]?.string, !person.isEmpty { Text(person).font(.caption) }
      Button("Save Suggested Question") {
        Task {
          var questions = workspace["questions"]?.array ?? []
          questions.append(.object(["text": .string(ask), "origin": .string("From Fit")]))
          _ = await save(["questions": .array(questions)])
        }
      }.disabled(
        (workspace["questions"]?.array?.count ?? 0) >= 20 ||
        workspace["questions"]?.array?.contains { $0["text"]?.string == ask } == true)
    }
  }
}

private struct ApplicationEvidenceRow: View {
  let requirement: JSONValue
  let fact: JSONValue?
  let save: (String) async -> Bool
  let remember: (String) async -> String?
  @State private var editing = false
  @State private var text = ""
  // Keep a successfully created fact if linking fails, so Retry never creates duplicate Knowledge.
  @State private var pendingFactID: String?

  var body: some View {
    VStack(alignment: .leading, spacing: 8) {
      Text(requirement["text"]?.string ?? "Requirement").font(.headline)
      Text(fact != nil ? String(localized: "Added Evidence") : ApplicationAIResult.evidenceStatus(requirement["status"]?.string ?? "missing"))
        .font(.caption)
      Text(LocalizedStringKey(requirement["origin"]?.string == "posting" ? "From Posting" : "Inferred"))
        .font(.caption).foregroundStyle(.secondary)
      Text(fact?["text"]?.string ?? requirement["evidence"]?.string ?? "")
      if editing {
        TextField("What You Did", text: $text, axis: .vertical).disabled(pendingFactID != nil)
        Text("Review your experience before saving it as a shared fact in Career Knowledge.")
          .font(.caption).foregroundStyle(.secondary)
        Button(pendingFactID == nil ? "Save to Knowledge" : "Retry Linking Saved Fact") {
          Task {
            if pendingFactID == nil {
              pendingFactID = await remember(text.trimmingCharacters(in: .whitespacesAndNewlines))
            }
            if let id = pendingFactID, await save(id) {
              pendingFactID = nil
              text = ""
              editing = false
            }
          }
        }.disabled(text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || text.utf16.count > 2000)
        if text.utf16.count > 2000 { Text("Use up to 2,000 characters.").foregroundStyle(.red) }
        Button("Cancel") { editing = false }
      } else if fact == nil && ["missing", "partial"].contains(requirement["status"]?.string ?? "") {
        Button(requirement["status"]?.string == "missing" ? "Add Evidence" : "Clarify Evidence") {
          editing = true
        }
      }
    }
  }
}
