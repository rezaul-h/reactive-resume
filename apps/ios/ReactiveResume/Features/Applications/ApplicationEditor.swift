import ReactiveResumeKit
import SwiftUI

struct ApplicationEditor: View {
  let store: ApplicationsStore
  let application: ApplicationRecord?
  let saved: (String) -> Void
  @Environment(\.dismiss) private var dismiss
  @State private var value: JSONValue
  @State private var stage: ApplicationStage
  @State private var reason: String
  @State private var stageDate = Date.now
  @State private var changeStageDate = false
  @State private var followUp = false
  @State private var followUpAt = Date.now
  @State private var tags = ""
  @State private var postingInput = ""
  @State private var disclose = false
  @State private var suggestion: JSONValue?
  @State private var parsing = false
  @State private var localError: String?
  @State private var uncertainCreate = false

  init(store: ApplicationsStore, application: ApplicationRecord?, saved: @escaping (String) -> Void)
  {
    self.store = store
    self.application = application
    self.saved = saved
    _value = State(initialValue: application?.data ?? .object([:]))
    _stage = State(initialValue: application?.stage ?? .saved)
    _reason = State(initialValue: application?.text("closedReason").nilIfEmpty ?? "not-selected")
    _followUp = State(initialValue: application?.date("followUpAt") != nil)
    _followUpAt = State(initialValue: application?.date("followUpAt") ?? .now)
    _tags = State(initialValue: application?.tags.joined(separator: ", ") ?? "")
  }
  var body: some View {
    NavigationStack {
      Form {
        Section("Job") {
          TextField("Company", text: binding("company"))
          TextField("Role", text: binding("role"))
          TextField("Location", text: binding("location"))
          TextField("Salary", text: binding("salary"))
          TextField("Source", text: binding("source"))
          TextField("Posting URL", text: binding("sourceUrl")).textInputAutocapitalization(.never)
            .keyboardType(.URL)
          TextField("Tags (comma-separated)", text: $tags)
        }
        Section("Stage") {
          Picker("Stage", selection: $stage) {
            ForEach(ApplicationStage.allCases) { Text($0.title).tag($0) }
          }
          if stage == .closed {
            Picker("Closed Reason", selection: $reason) {
              ForEach(ApplicationStage.closedReasons, id: \.self) {
                Text($0.replacingOccurrences(of: "-", with: " ").capitalized).tag($0)
              }
            }
          }
          if let application, stage != application.stage {
            Toggle("Set Stage Date", isOn: $changeStageDate)
          }
          if application == nil || (changeStageDate && stage != application?.stage) {
            DatePicker("Stage Date", selection: $stageDate, displayedComponents: .date)
          }
        }
        Section("Follow-Up / Deadline") {
          Toggle("Schedule Follow-Up", isOn: $followUp)
          if followUp { DatePicker("Date", selection: $followUpAt, displayedComponents: .date) }
          TextField("Follow-Up Note", text: binding("followUpNote"), axis: .vertical)
        }
        Section("Posting") {
          TextField("Job Description", text: binding("jobDescription"), axis: .vertical).lineLimit(
            5...12)
          TextField("Paste Posting or URL for Autofill", text: $postingInput, axis: .vertical)
            .lineLimit(3...8)
          Text(
            "Your server and configured AI/web provider receive this input. Review suggestions before saving."
          ).font(.footnote).foregroundStyle(.secondary)
          Button(
            parsing ? "Reading Posting…" : "Read Posting and Suggest Fields",
            systemImage: "sparkles"
          ) { disclose = true }
          .disabled(
            parsing || postingInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
              || postingInput.utf16.count > 100_000)
        }
        if let suggestion {
          Section("Review Suggestions") {
            ForEach(
              ["company", "role", "location", "salary", "sourceUrl", "jobDescription"], id: \.self
            ) { key in
              if let text = suggestion[key]?.string { LabeledContent(key.capitalized, value: text) }
            }
            Text("Applying suggestions replaces these fields. Review and edit them before Save.")
              .font(.footnote)
            Button("Apply Suggestions") {
              for key in [
                "company", "role", "location", "salary", "sourceUrl", "jobDescription",
                "requirements", "postingSource",
              ] {
                if let field = suggestion[key] { value[key] = field }
              }
              self.suggestion = nil
            }
            Button("Discard Suggestions", role: .cancel) { self.suggestion = nil }
          }
        }
        Section("Notes") {
          TextField("Notes", text: binding("notes"), axis: .vertical).lineLimit(5...15)
        }
        if let error = localError ?? store.error?.message {
          Section { Text(error).foregroundStyle(.red) }
        }
        if uncertainCreate {
          Text(
            "Creation may have completed. Close and refresh the tracker before creating another application."
          ).font(.footnote)
        }
      }
      .navigationTitle(application == nil ? "New Application" : "Edit Application")
      .toolbar {
        ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
        ToolbarItem(placement: .confirmationAction) {
          Button("Save") { save() }.keyboardShortcut("s").disabled(
            store.busy || parsing || uncertainCreate
              || text("company").trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
              || text("role").trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
              || text("jobDescription").utf16.count > 20_000)
        }
      }
      .confirmationDialog(
        "Send Posting for Autofill?", isPresented: $disclose, titleVisibility: .visible
      ) {
        Button("Send and Review") {
          parsing = true
          Task {
            defer { parsing = false }
            do {
              suggestion = try await store.api.posting(postingInput)
              localError = nil
            } catch { localError = APIError(error).message }
          }
        }
      } message: {
        Text(
          "Input is sent to your server and configured AI/web provider. Nothing is saved until you review and save."
        )
      }
    }.interactiveDismissDisabled(store.busy || parsing)
  }
  private func text(_ key: String) -> String { value[key]?.string ?? "" }
  private func binding(_ key: String) -> Binding<String> {
    Binding(get: { text(key) }, set: { value[key] = .string($0) })
  }
  private func save() {
    let editable = [
      "company", "role", "location", "salary", "source", "sourceUrl", "jobDescription", "notes",
      "followUpNote",
    ]
    var payload: [String: JSONValue] = [:]
    for key in editable {
      let text = text(key).trimmingCharacters(in: .whitespacesAndNewlines)
      payload[key] = text.isEmpty && key != "company" && key != "role" ? .null : .string(text)
    }
    payload["status"] = .string(stage.rawValue)
    payload["closedReason"] = stage == .closed ? .string(reason) : .null
    payload["tags"] = .array(ApplicationIO.tags(tags).map(JSONValue.string))
    payload["followUpAt"] =
      followUp ? .string(ApplicationDates.localDay(followUpAt) + "T00:00:00Z") : .null
    if application == nil || (changeStageDate && stage != application?.stage) {
      payload["stageEnteredAt"] = .string(ApplicationDates.localDay(stageDate))
    }
    for key in ["postingSource", "requirements"] {
      if let field = value[key] { payload[key] = field }
    }
    let body = JSONValue.object(payload)
    Task {
      let success = await store.perform {
        if let application {
          _ = try await store.api.update(id: application.id, value: body)
          saved(application.id)
        } else {
          let id = try await store.api.create(body)
          saved(id)
        }
      }
      if success {
        dismiss()
      } else if application == nil {
        uncertainCreate = store.error?.applicationWriteUncertain == true
      }
    }
  }
}
extension String { fileprivate var nilIfEmpty: String? { isEmpty ? nil : self } }
