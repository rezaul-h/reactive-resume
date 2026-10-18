import ReactiveResumeKit
import SwiftUI

struct CareerScheduleSheet: View {
  let existing: JSONValue?
  let reload: () async -> Void
  @Environment(SessionModel.self) private var session
  @Environment(\.dismiss) private var dismiss
  @State private var kind = "discovery"
  @State private var query = ""
  @State private var applicationID = ""
  @State private var interviewID = ""
  @State private var providerID = ""
  @State private var providers: [JSONValue] = []
  @State private var at = Date.now.addingTimeInterval(3600)
  @State private var zone = TimeZone.current.identifier
  @State private var lead = "24h"
  @State private var repeatDays = 0
  @State private var enabled = true
  @State private var email = false
  @State private var busy = false
  @State private var deleting = false
  @State private var error: String?
  private var applications: [ApplicationRecord] {
    session.applications?.applications.filter { $0.stage != .closed } ?? []
  }
  private var interviews: [ApplicationEntry] {
    applications.first { $0.id == applicationID }?.activity.filter {
      $0.type == "interview" && $0.end > .now
    } ?? []
  }
  var body: some View {
    NavigationStack {
      Form {
        Picker("Kind", selection: $kind) {
          Text("Opportunity Discovery").tag("discovery")
          Text("Interview Preparation").tag("prepare")
          Text("Follow-up").tag("follow-up")
        }
        if kind == "discovery" { TextField("Search Query", text: $query, axis: .vertical) }
        Picker("Application", selection: $applicationID) {
          Text("None").tag("")
          ForEach(applications) { Text($0.company + " · " + $0.role).tag($0.id) }
        }
        if kind == "prepare" {
          Picker("Interview", selection: $interviewID) {
            Text("Choose Interview").tag("")
            ForEach(interviews) { Text($0.title + " · " + $0.at.formatted()).tag($0.id) }
          }
          Picker("Lead Time", selection: $lead) {
            Text("24 Hours Before").tag("24h")
            Text("2 Hours Before").tag("2h")
            Text("Morning Of").tag("morning")
          }
        }
        DatePicker("Run At", selection: $at, in: Date.now...).environment(
          \.timeZone, TimeZone(identifier: zone) ?? .current)
        Picker("Timezone", selection: $zone) {
          ForEach(TimeZone.knownTimeZoneIdentifiers, id: \.self) { Text($0) }
        }
        if kind == "discovery" {
          Stepper(
            repeatDays == 0 ? "Once" : "Every \(repeatDays) Days", value: $repeatDays, in: 0...30)
        }
        Picker("AI Provider", selection: $providerID) {
          Text("Server Default").tag("")
          ForEach(Array(providers.enumerated()), id: \.offset) { _, p in
            Text(p["label"]?.string ?? "Provider").tag(p["id"]?.string ?? "")
          }
        }
        AIProviderLink()
        Toggle("Enabled", isOn: $enabled)
        Toggle("Email Results", isOn: $email)
        Text(
          "Schedules run on your server and can share data repeatedly while enabled. This does not enable push notifications or device reminders."
        ).font(.footnote).foregroundStyle(.secondary)
        if let error { Text(error).foregroundStyle(.red) }
        Button("Save Schedule") { Task { await save() } }.disabled(
          kind == "discovery"
            ? query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            : applicationID.isEmpty || kind == "prepare" && interviewID.isEmpty)
        if existing != nil { Button("Delete Schedule", role: .destructive) { deleting = true } }
      }.disabled(busy)
        .navigationTitle("Schedule")
        .toolbar {
          ToolbarItem(placement: .cancellationAction) {
            Button("Close") { dismiss() }.disabled(busy)
          }
        }
        .confirmationDialog("Delete this schedule?", isPresented: $deleting) {
          Button("Delete", role: .destructive) { Task { await remove() } }
        }
        .task {
          await session.applications?.start()
          if let existing {
            kind = existing["kind"]?.string ?? kind
            query = existing["query"]?.string ?? ""
            applicationID = existing["applicationId"]?.string ?? ""
            interviewID = existing["interviewId"]?.string ?? ""
            lead = existing["lead"]?.string ?? "24h"
            providerID = existing["aiProviderId"]?.string ?? ""
            enabled = existing["enabled"]?.bool ?? true
            email = existing["email"]?.bool ?? false
            repeatDays = Int(existing["intervalDays"]?.number ?? 0)
            zone = existing["timezone"]?.string ?? zone
            at = ApplicationDates.parse(existing["nextRunAt"]?.string ?? "") ?? at
          }
          do {
            providers =
              try await session.aiAPI?.json("GET", "/ai-providers").array?.filter {
                $0["enabled"]?.bool == true && $0["testStatus"]?.string == "success"
              } ?? []
          } catch { self.error = AIErrorText.describe(error) }
        }
    }.interactiveDismissDisabled(busy)
  }
  private func save() async {
    busy = true
    defer { busy = false }
    var body: JSONValue = .object([
      "kind": .string(kind), "query": .string(query),
      "applicationId": applicationID.isEmpty ? .null : .string(applicationID),
      "interviewId": kind == "prepare" ? .string(interviewID) : .null,
      "lead": kind == "prepare" ? .string(lead) : .null, "nextRunAt": .string(at.ISO8601Format()),
      "timezone": .string(zone),
      "intervalDays": repeatDays == 0 ? .null : .number(Double(repeatDays)),
      "enabled": .bool(enabled), "email": .bool(email),
      "aiProviderId": providerID.isEmpty ? .null : .string(providerID),
      "locale": .string(Locale.current.identifier.replacingOccurrences(of: "_", with: "-")),
    ])
    if let id = existing?["id"] { body["id"] = id }
    do {
      _ = try await session.aiAPI?.json("POST", "/career/schedules", body: body)
      await reload()
      dismiss()
    } catch { self.error = AIErrorText.describe(error) }
  }
  private func remove() async {
    busy = true
    defer { busy = false }
    do {
      _ = try await session.aiAPI?.json(
        "DELETE", "/career/schedules/" + DocumentAPI.component(existing?["id"]?.string ?? ""))
      await reload()
      dismiss()
    } catch { self.error = AIErrorText.describe(error) }
  }
}
