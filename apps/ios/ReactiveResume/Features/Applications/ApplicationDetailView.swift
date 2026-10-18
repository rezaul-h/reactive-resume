import ReactiveResumeKit
import SwiftUI
import UniformTypeIdentifiers

struct ApplicationDetailView: View {
  let store: ApplicationsStore
  let id: String
  var initialTab = "Overview"
  @State private var openedInitialTab = false
  @State private var tab = "Overview"
  @State private var edit = false
  @State private var editor: ApplicationEntryEditorInput?
  @State private var contactEditor: ApplicationContactInput?
  @State private var notes = ""
  @State private var baseline = ""
  @State private var noteLoaded = false
  @State private var localError: String?
  @State private var denied = false
  @State private var deleteEntry: ApplicationEntry?
  private var application: ApplicationRecord? { store.applications.first { $0.id == id } }
  private let tabs = [
    "Overview", "Timeline", "Interviews", "Contacts", "Notes", "Documents", "Fit", "Apply",
    "Prepare", "Practise", "Debrief", "Messages", "Saved",
  ]
  var body: some View {
    Group {
      if let app = application {
        VStack(spacing: 0) {
          Picker("Application Section", selection: $tab) {
            ForEach(tabs, id: \.self) { Text(LocalizedStringKey($0)) }
          }
          .pickerStyle(.menu).padding(.horizontal)
          if let message = localError ?? store.error?.message {
            Text(message).font(.footnote).foregroundStyle(.red).padding()
          }
          switch tab {
          case "Overview": overview(app)
          case "Timeline": timeline(app, interviewsOnly: false)
          case "Interviews": timeline(app, interviewsOnly: true)
          case "Contacts": contacts(app)
          case "Notes": notesView(app)
          case "Documents": ApplicationDocumentsView(store: store, application: app)
          default:
            ApplicationAIView(application: app, tab: tab).id(id + tab)
          }
        }
        .navigationTitle(app.company)
        .navigationBarTitleDisplayMode(.inline)
        .navigationSubtitle(app.role)
        .toolbar {
          ToolbarItem(placement: .primaryAction) {
            Button("Edit", systemImage: "pencil") { edit = true }
          }
        }
        .sheet(isPresented: $edit) {
          ApplicationEditor(store: store, application: app) { _ in }
        }
        .sheet(item: $editor) {
          ApplicationEntryEditor(store: store, applicationID: id, input: $0)
        }
        .sheet(item: $contactEditor) {
          ApplicationContactEditor(store: store, application: app, input: $0)
        }
        .refreshable { await store.refresh() }
      } else {
        ContentUnavailableView(
          "Application Unavailable", systemImage: "briefcase",
          description: Text("It may have been deleted. Refresh the tracker."))
      }
    }
    .task {
      if !openedInitialTab {
        tab = tabs.contains(initialTab) ? initialTab : "Overview"
        openedInitialTab = true
      }
      await store.start()
    }
    .confirmationDialog(
      "Delete Timeline Entry?",
      isPresented: Binding(get: { deleteEntry != nil }, set: { if !$0 { deleteEntry = nil } }),
      titleVisibility: .visible
    ) {
      if let entry = deleteEntry {
        Button("Delete", role: .destructive) {
          Task {
            await store.perform {
              _ = try await store.api.deleteEntry(id: id, entryID: entry.id)
            }
            deleteEntry = nil
          }
        }
      }
    }
  }
  private func overview(_ app: ApplicationRecord) -> some View {
    Form {
      Section("Next Step") {
        Text(app.nextStep().title)
        if let date = app.nextStep().date {
          Text(date, format: .dateTime.weekday().month().day().hour().minute())
        }
      }
      Section("Stage") {
        LabeledContent("Current", value: app.stage.title)
        if app.stage == .closed { LabeledContent("Reason", value: app.text("closedReason").replacingOccurrences(of: "-", with: " ").capitalized) }
        Menu("Change Stage") {
          stageActions { stage, reason in
            Task {
              await store.perform {
                _ = try await store.api.update(
                  id: id,
                  value: .object([
                    "status": .string(stage.rawValue),
                    "closedReason": reason.map(
                      JSONValue.string) ?? .null,
                  ]))
              }
            }
          }
        }.disabled(store.busy)
      }
      Section("Job Details") {
        ForEach(["location", "salary", "source"], id: \.self) { key in
          if !app.text(key).isEmpty {
            LabeledContent(key.capitalized, value: app.text(key))
          }
        }
        if let url = URL(string: app.text("sourceUrl")),
          ["https", "http"].contains(url.scheme ?? "")
        {
          Link("Open Posting", destination: url)
        }
        if !app.tags.isEmpty { Text(app.tags.joined(separator: " · ")) }
        if !app.text("jobDescription").isEmpty {
          Text(app.text("jobDescription")).textSelection(.enabled)
        }
      }
      Section("Local Reminders") {
        Toggle(
          "Remind Me 15 Minutes Before",
          isOn: Binding(
            get: { store.reminderIDs.contains(id) },
            set: { enabled in
              Task {
                do {
                  denied =
                    !(try await store.setReminder(
                      id: id, enabled: enabled))
                } catch {
                  localError = APIError(error).message
                }
              }
            })
        ).disabled(store.busy || app.stage == .closed)
        Text(
          "On this device only, using the last synced interview and follow-up schedule. Open Applications to refresh changes. Up to 60 upcoming reminders."
        ).font(.footnote)
        if denied {
          Text(
            "Notifications are disabled. Enable them in iOS Settings, or export the calendar."
          )
          .foregroundStyle(.secondary)
          if let url = URL(string: UIApplication.openNotificationSettingsURLString) {
            Link("Notification Settings", destination: url)
          }
        }
      }
    }
  }
  private func timeline(_ app: ApplicationRecord, interviewsOnly: Bool) -> some View {
    List {
      Section {
        Button(interviewsOnly ? "Schedule Interview" : "Add Note", systemImage: "plus") {
          editor = ApplicationEntryEditorInput(
            kind: interviewsOnly ? "interview" : "note", entry: nil)
        }.disabled(store.busy)
      }
      let entries = app.activity.filter { !interviewsOnly || $0.type == "interview" }.sorted {
        $0.at > $1.at
      }
      if entries.isEmpty {
        Text(interviewsOnly ? "No Interviews Scheduled" : "No Timeline Entries")
          .foregroundStyle(
            .secondary)
      }
      ForEach(entries) { entry in
        VStack(alignment: .leading, spacing: 4) {
          Text(entry.title).font(.headline)
          Text(
            entry.at,
            format: entry.type == "interview"
              ? .dateTime.month().day().hour().minute()
              : .dateTime.month().day().year()
          ).foregroundStyle(.secondary)
          if entry.type == "interview" {
            Text(
              "\(Int(entry.data["durationMinutes"]?.number ?? 60)) minutes · \(entry.text("timezone"))"
            ).font(.caption)
            if !entry.text("location").isEmpty { Text(entry.text("location")) }
            if !entry.text("notes").isEmpty { Text(entry.text("notes")) }
          }
          HStack {
            Button("Edit") {
              editor = ApplicationEntryEditorInput(
                kind: entry.type, entry: entry)
            }
            if entry.id != app.currentStageEntryID {
              Button("Delete", role: .destructive) { deleteEntry = entry }
            } else {
              Text("Current stage").font(.caption).foregroundStyle(.secondary)
            }
          }.buttonStyle(.borderless).disabled(store.busy)
        }.accessibilityElement(children: .contain)
      }
    }
  }
  private func contacts(_ app: ApplicationRecord) -> some View {
    List {
      Button("Add Contact", systemImage: "person.badge.plus") {
        contactEditor = ApplicationContactInput(index: nil, value: .object([:]))
      }
      ForEach(Array((app.data["contacts"]?.array ?? []).enumerated()), id: \.offset) {
        index, contact in
        Button {
          contactEditor = ApplicationContactInput(index: index, value: contact)
        } label: {
          VStack(alignment: .leading) {
            Text(contact["name"]?.string ?? "").font(.headline)
            ForEach(["role", "type", "email", "phone"], id: \.self) { key in
              if let text = contact[key]?.string, !text.isEmpty {
                Text(text).foregroundStyle(.secondary)
              }
            }
          }
        }.buttonStyle(.plain)
      }
    }
  }
  private func notesView(_ app: ApplicationRecord) -> some View {
    Form {
      Section {
        if noteLoaded && baseline != app.text("notes") {
          Text(
            "Server notes changed since this draft began. Review both before replacing."
          )
          .foregroundStyle(.orange)
          Text(app.text("notes"))
          Button("Use Server Notes") {
            notes = app.text("notes")
            baseline = notes
          }
        }
        TextField("Application Notes", text: $notes, axis: .vertical).lineLimit(10...30)
        Text("Draft saved on this device. Save sends notes to your server.").font(.footnote)
        Button("Save Notes") {
          Task {
            if await store.perform({
              _ = try await store.api.update(
                id: id,
                value: .object([
                  "notes": notes.isEmpty ? .null : .string(notes)
                ]))
            }) {
              baseline = notes
              do { try await store.saveDraft(id: id, draft: nil) } catch {
                localError = APIError(error).message
              }
            }
          }
        }.disabled(store.busy || !noteLoaded)
      }
    }
    .task {
      guard !noteLoaded else { return }
      do {
        let draft = try await store.draft(id: id)
        notes = draft?.text ?? app.text("notes")
        baseline = draft?.baseline ?? app.text("notes")
        noteLoaded = true
      } catch { localError = APIError(error).message }
    }
    .task(id: notes) {
      guard noteLoaded else { return }
      do { try await store.saveDraft(id: id, draft: .init(text: notes, baseline: baseline)) } catch {
        localError = APIError(error).message
      }
    }
  }
}

struct ApplicationEntryEditorInput: Identifiable {
  let id = UUID()
  var kind: String
  var entry: ApplicationEntry?
}
struct ApplicationEntryEditor: View {
  let store: ApplicationsStore
  let applicationID: String
  let input: ApplicationEntryEditorInput
  @Environment(\.dismiss) private var dismiss
  @State private var value: JSONValue
  @State private var date: Date
  @State private var participants: [JSONValue]
  @State private var error: String?
  @State private var uncertain = false
  init(store: ApplicationsStore, applicationID: String, input: ApplicationEntryEditorInput) {
    self.store = store
    self.applicationID = applicationID
    self.input = input
    _value = State(
      initialValue: input.entry?.data
        ?? .object([
          "kind": .string("screening"), "durationMinutes": .number(60),
          "timezone": .string(TimeZone.current.identifier), "audience": .string("other"),
        ]))
    _date = State(initialValue: input.entry?.at ?? .now)
    _participants = State(initialValue: input.entry?.data["participants"]?.array ?? [])
  }
  var body: some View {
    NavigationStack {
      Form {
        DatePicker(
          input.kind == "interview" ? "Scheduled Start" : "Date", selection: $date,
          displayedComponents: input.kind == "interview"
            ? [.date, .hourAndMinute] : [.date])
        if input.kind == "interview" {
          Picker("Kind", selection: binding("kind")) {
            ForEach(
              ["screening", "technical", "behavioral", "onsite", "other"],
              id: \.self
            ) {
              Text($0.capitalized).tag($0)
            }
          }
          Stepper(
            "\(Int(value["durationMinutes"]?.number ?? 60)) Minutes",
            value: Binding(
              get: { Int(value["durationMinutes"]?.number ?? 60) },
              set: { value["durationMinutes"] = .number(Double($0)) }),
            in: 5...1440, step: 5)
          TextField("Location / Meeting Link", text: binding("location"))
          TextField("Notes", text: binding("notes"), axis: .vertical)
          Picker("Timezone", selection: binding("timezone")) {
            ForEach(TimeZone.knownTimeZoneIdentifiers, id: \.self) {
              Text(LocalizedStringKey($0)).tag($0)
            }
          }
          Text(
            "Start time uses this device’s timezone; selected timezone describes the interview context."
          ).font(.footnote)
          Picker("Audience", selection: binding("audience")) {
            ForEach(
              [
                "recruiter", "hiring-manager", "practitioner", "panel",
                "other",
              ], id: \.self
            ) {
              Text($0.capitalized).tag($0)
            }
          }
          Section("Participants") {
            ForEach(participants.indices, id: \.self) { index in
              TextField("Name", text: participant(index, "name"))
              TextField("Role", text: participant(index, "role"))
              TextField(
                "Public HTTPS Profile URL",
                text: participant(index, "profileUrl")
              )
              .textInputAutocapitalization(.never).keyboardType(.URL)
              Button("Remove Participant", role: .destructive) {
                participants.remove(at: index)
              }
            }
            if participants.count < 20 {
              Button("Add Participant") { participants.append(.object([:])) }
            }
          }
        } else if input.kind == "note" {
          TextField("Note", text: binding("text"), axis: .vertical).lineLimit(4...12)
        }
        if let error = error ?? store.error?.message { Text(error).foregroundStyle(.red) }
        if uncertain {
          Text(
            "This entry may have been saved. Close and refresh the timeline before adding another."
          )
        }
      }.navigationTitle(
        input.entry == nil ? "Add \(input.kind.capitalized)" : "Edit \(input.kind.capitalized)"
      )
      .toolbar {
        ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
        ToolbarItem(placement: .confirmationAction) {
          Button("Save") { save() }.disabled(
            store.busy || uncertain
              || (input.kind == "note"
                && (value["text"]?.string ?? "").trimmingCharacters(
                  in: .whitespacesAndNewlines
                )
                .isEmpty)
          )
        }
      }
    }.interactiveDismissDisabled(store.busy)
  }
  private func binding(_ key: String) -> Binding<String> {
    Binding(get: { value[key]?.string ?? "" }, set: { value[key] = .string($0) })
  }
  private func participant(_ index: Int, _ key: String) -> Binding<String> {
    Binding(
      get: { participants[index][key]?.string ?? "" },
      set: { participants[index][key] = .string($0) })
  }
  private func save() {
    var body: JSONValue
    if input.kind == "interview" {
      body = value
      body["at"] = .string(date.ISO8601Format())
      body["participants"] = .array(
        participants.map { participant in
          var result = participant
          if result["profileUrl"]?.string == "" { result["profileUrl"] = nil }
          return result
        })
      body["id"] = nil
      body["type"] = nil
    } else {
      body = .object(["date": .string(ApplicationDates.localDay(date))])
      if input.kind == "note" { body["text"] = value["text"] }
    }
    let payload = body
    Task {
      let success = await store.perform {
        if input.kind == "interview" {
          _ = try await store.api.interview(
            id: applicationID, entryID: input.entry?.id, value: payload)
        } else if let entry = input.entry {
          _ = try await store.api.timeline(
            id: applicationID, entryID: entry.id, value: payload)
        } else {
          _ = try await store.api.note(id: applicationID, value: payload)
        }
      }
      if success {
        dismiss()
      } else if input.entry == nil {
        uncertain = store.error?.applicationWriteUncertain == true
      }
    }
  }
}
