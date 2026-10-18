import ReactiveResumeKit
import SwiftUI

struct CareerKnowledgeView: View {
  @Environment(SessionModel.self) private var session
  @State private var facts: [JSONValue] = []
  @State private var stories: [JSONValue] = []
  @State private var profile: JSONValue = .object([:])
  @State private var editor: KnowledgeInput?
  @State private var deferred = CareerDeferredActions()
  @State private var error: String?
  @State private var loaded = false
  var body: some View {
    List {
      CareerUndoRows(actions: deferred)
      if !loaded { ProgressView() }
      if let error = error ?? deferred.failure.map(AIErrorText.describe) {
        Text(error).foregroundStyle(.red)
        Button("Try Again") { Task { await load() } }
      }
      Section("Facts") {
        if facts.isEmpty {
          Text("Save accomplishments, experience and skills for your coach.")
            .foregroundStyle(
              .secondary)
        }
        ForEach(
          Array(
            facts.filter { deferred.pending["facts/" + ($0["id"]?.string ?? "")] == nil }
              .enumerated()), id: \.offset
        ) { _, fact in
          VStack(alignment: .leading) {
            Button {
              editor = .init(kind: "fact", value: fact)
            } label: {
              Text(fact["text"]?.string ?? "Fact")
            }
            Text(fact["category"]?.string ?? "").font(.caption).foregroundStyle(
              .secondary)
            DisclosureGroup("Source and Revisions") {
              Text(fact["source"]?["kind"]?.string ?? "Unknown Source")
              Text(fact["source"]?["quote"]?.string ?? "")
              Text(
                fact["applicationId"]?.string == nil
                  ? "Shared Across Applications" : "Application-specific Fact")
              Text(fact["createdAt"]?.string ?? "").font(.caption)
              ForEach(Array((fact["revisions"]?.array ?? []).enumerated()), id: \.offset) {
                _, revision in
                Text(revision["text"]?.string ?? "")
                Text(revision["at"]?.string ?? "").font(.caption)
              }
            }
            HStack {
              Button(
                fact["status"]?.string == "excluded"
                  ? "Include" : "Exclude"
              ) {
                patchFact(
                  fact,
                  body: .object([
                    "status": .string(
                      fact["status"]?.string
                        == "excluded"
                        ? "active" : "excluded")
                  ]))
              }
              if fact["applicationId"]?.string != nil {
                Button("Share Across Applications") {
                  patchFact(
                    fact,
                    body: .object(["share": .bool(true)]))
                }
              }
            }
          }.contextMenu {
            Button("Forget", role: .destructive) {
              remove("facts", value: fact)
            }
          }
        }
        Button("Add Fact", systemImage: "plus") { editor = .init(kind: "fact", value: nil) }
      }
      Section("Stories") {
        ForEach(
          Array(
            stories.filter { deferred.pending["stories/" + ($0["id"]?.string ?? "")] == nil }
              .enumerated()), id: \.offset
        ) { _, story in
          Button {
            editor = .init(kind: "story", value: story)
          } label: {
            VStack(alignment: .leading) {
              Text(story["data"]?["title"]?.string ?? "Story")
              if CareerParity.evidenceChanged(story, facts: facts) {
                Label("Supporting Facts Changed", systemImage: "exclamationmark.triangle")
                  .foregroundStyle(.orange)
              }
              Text(story["data"]?["situation"]?.string ?? "").font(.caption).lineLimit(
                2)
            }
          }
          .contextMenu {
            Button("Delete", role: .destructive) {
              remove("stories", value: story)
            }
          }
          NavigationLink("Practise Story Aloud") { CareerSpokenPracticeEntry(story: story) }
        }
        Button("Add Story", systemImage: "plus") { editor = .init(kind: "story", value: nil) }
      }
      Section("Preferences") {
        AIResultView(value: profile)
        Button("Edit Preferences") { editor = .init(kind: "profile", value: profile) }
      }
    }
    .task { await load() }.refreshable { await load() }
    .sheet(item: $editor) { input in KnowledgeEditor(input: input) { await load() } }
    .onChange(of: session.accountScope) { _, _ in deferred.cancelPending() }
  }
  private func remove(_ collection: String, value: JSONValue) {
    guard let api = session.aiAPI, let id = value["id"]?.string, !id.isEmpty else { return }
    let scope = session.accountScope
    let cache = session.careerCache
    let key = collection + "/" + id
    deferred.schedule(id: key, label: collection == "facts" ? "Fact Forgotten" : "Story Deleted") {
      guard session.accountScope == scope else { return }
      _ = try await api.json("DELETE", "/career/" + collection + "/" + DocumentAPI.component(id))
      if collection == "facts" {
        facts.removeAll { $0["id"]?.string == id }
      } else {
        stories.removeAll { $0["id"]?.string == id }
      }
      guard session.accountScope == scope else { return }
      try? await cache?.remove("knowledge")
      await load()
    }
  }
  private func load() async {
    guard let api = session.aiAPI else { return }
    let cache = session.careerCache
    if !loaded, let snapshot = await cache?.read("knowledge") {
      facts = snapshot["facts"]?.array ?? []
      stories = snapshot["stories"]?.array ?? []
      profile = snapshot["profile"] ?? .null
      loaded = true
    }
    defer { loaded = true }
    do {
      async let f = api.json("GET", "/career/facts?all=true")
      async let s = api.json("GET", "/career/stories")
      async let p = api.json("GET", "/career/profile")
      (facts, stories, profile) = try await (f.array ?? [], s.array ?? [], p)
      try? await cache?.write(
        .object(["facts": .array(facts), "stories": .array(stories), "profile": profile]),
        key: "knowledge")
      error = nil
    } catch { self.error = AIErrorText.describe(error) }
  }
  private func patchFact(_ fact: JSONValue, body: JSONValue) {
    Task {
      do {
        _ = try await session.aiAPI?.json(
          "PATCH", "/career/facts/" + DocumentAPI.component(fact["id"]?.string ?? ""),
          body: body)
        await load()
      } catch { self.error = AIErrorText.describe(error) }
    }
  }
}
struct KnowledgeInput: Identifiable {
  let id = UUID()
  let kind: String
  let value: JSONValue?
}
struct KnowledgeEditor: View {
  let input: KnowledgeInput
  let reload: () async -> Void
  @Environment(SessionModel.self) private var session
  @Environment(\.dismiss) private var dismiss
  @State private var data: JSONValue = .object([:])
  @State private var supportingFacts: [JSONValue] = []
  @State private var factsLoaded = false
  @State private var tags = ""
  @State private var roles = ""
  @State private var locations = ""
  @State private var category = "accomplishment"
  @State private var memoryMode = "ask"
  @State private var currency = "USD"
  @State private var period = "year"
  @State private var amount = ""
  @State private var office = ""
  @State private var notice = ""
  @State private var restoredConflict = false
  @State private var initialized = false
  @State private var draftCache: CareerCache?
  @State private var draftToken = UUID()
  @State private var persistenceError: String?
  @State private var busy = false
  @State private var error: String?
  private var draftKey: String {
    "form.knowledge." + input.kind + "." + (input.value?["id"]?.string ?? "new")
  }
  private var formSnapshot: JSONValue {
    .object([
      "baseline": input.value ?? .null,
      "data": data, "tags": .string(tags), "roles": .string(roles), "locations": .string(locations),
      "category": .string(category), "memoryMode": .string(memoryMode),
      "currency": .string(currency),
      "period": .string(period), "amount": .string(amount), "office": .string(office),
      "notice": .string(notice),
    ])
  }
  private var fields: [String] {
    input.kind == "fact"
      ? ["text"]
      : input.kind == "story"
        ? ["title", "situation", "task", "action", "result", "reflection"] : ["priorities"]
  }
  var body: some View {
    NavigationStack {
      Form {
        ForEach(fields, id: \.self) { key in
          TextField(
            LocalizedStringKey(key.capitalized), text: binding(key), axis: .vertical
          ).lineLimit(2...12)
        }
        if input.kind == "fact" {
          Picker("Category", selection: $category) {
            ForEach(
              ["accomplishment", "experience", "skill", "preference"],
              id: \.self
            ) {
              Text(LocalizedStringKey($0.capitalized))
            }
          }.disabled(input.value != nil)
        }
        if input.kind == "story" { TextField("Tags (comma separated)", text: $tags) }
        if input.kind == "story" {
          Section("Supporting Shared Facts") {
            if let story = input.value, CareerParity.evidenceChanged(story, facts: supportingFacts)
            {
              Label("Supporting Facts Changed", systemImage: "exclamationmark.triangle")
                .foregroundStyle(.orange)
            }
            if !factsLoaded { Text("Facts could not be loaded. Reopen to try again.") }
            ForEach(
              Array(supportingFacts.filter { $0["applicationId"]?.string == nil }.enumerated()),
              id: \.offset
            ) { _, fact in
              let id = fact["id"]?.string ?? ""
              Toggle(
                fact["text"]?.string ?? "Fact",
                isOn: Binding(
                  get: {
                    CareerParity.eligibleFact(fact)
                      && (data["factIds"]?.array ?? []).contains(.string(id))
                  },
                  set: { checked in
                    var ids = data["factIds"]?.array ?? []
                    ids.removeAll { $0 == .string(id) }
                    if checked { ids.append(.string(id)) }
                    data["factIds"] = .array(ids)
                  }
                )
              ).disabled(!CareerParity.eligibleFact(fact))
              if !CareerParity.eligibleFact(fact) {
                Text("Not used in coaching, so it cannot back a story.").font(.caption)
                  .foregroundStyle(.secondary)
              }
            }
          }
        }
        if input.kind == "profile" {
          TextField("Target Roles (comma separated)", text: $roles)
          TextField("Locations (comma separated)", text: $locations)
          TextField("Minimum Base Pay (optional)", text: $amount).keyboardType(
            .decimalPad)
          TextField("Currency", text: $currency).textInputAutocapitalization(.characters)
          Picker("Pay Period", selection: $period) {
            ForEach(["hour", "month", "year"], id: \.self) {
              Text(LocalizedStringKey($0.capitalized))
            }
          }
          TextField("Maximum Office Days (0–5, optional)", text: $office).keyboardType(
            .numberPad)
          TextField("Notice Weeks (0–52, optional)", text: $notice).keyboardType(
            .numberPad)
          Picker("Career Memory", selection: $memoryMode) {
            Text("Ask Before Saving").tag("ask")
            Text("Save Automatically").tag("auto")
            Text("Off").tag("off")
          }
        }
        if let error { Text(error).foregroundStyle(.red) }
        if restoredConflict {
          Text(
            "This item changed on the server since this draft was started. Review your local values before replacing it, or discard the draft and reopen."
          ).foregroundStyle(.orange)
          Button("Keep Local Draft") { restoredConflict = false }
        }
        if let persistenceError { Text(verbatim: persistenceError).foregroundStyle(.red) }
        Text("Unsent changes stay on this device until saved or discarded.").font(.footnote)
          .foregroundStyle(.secondary)
        Button("Discard Draft", role: .destructive) {
          Task {
            try? await draftCache?.discardDraft(draftKey, token: draftToken)
            dismiss()
          }
        }
        Button("Save") { Task { await save() } }.disabled(
          restoredConflict || (input.kind == "story" && !factsLoaded))
      }.disabled(busy || !initialized)
        .onChange(of: formSnapshot) { _, value in
          guard initialized else { return }
          Task {
            do {
              try await draftCache?.writeDraft(
                value, key: draftKey, token: draftToken)
            } catch {
              persistenceError = String(
                localized: "Changes could not be saved on this device.")
            }
          }
        }
        .navigationTitle(
          input.kind == "profile"
            ? "Career Preferences" : input.kind == "story" ? "Story" : "Fact"
        )
        .toolbar {
          ToolbarItem(placement: .cancellationAction) {
            Button("Cancel") { dismiss() }.disabled(busy)
          }
        }
        .task {
          guard !initialized else { return }
          draftCache = session.careerCache
          if let token = await draftCache?.beginDraft(draftKey) { draftToken = token }
          data =
            input.kind == "story"
            ? input.value?["data"] ?? .object([:]) : input.value ?? .object([:])
          if input.kind == "story" {
            data["id"] = input.value?["id"]
            data["applicationId"] = input.value?["applicationId"]
            do {
              supportingFacts =
                try await session.aiAPI?.json("GET", "/career/facts?all=true").array ?? []
              factsLoaded = true
            } catch { self.error = AIErrorText.describe(error) }
          }
          category = data["category"]?.string ?? "accomplishment"
          tags = strings("tags")
          roles = strings("targetRoles")
          locations = strings("locations")
          memoryMode = data["memoryMode"]?.string ?? "ask"
          currency = data["minBase"]?["currency"]?.string ?? "USD"
          period = data["minBase"]?["period"]?.string ?? "year"
          amount = data["minBase"]?["amount"]?.number.map { String($0) } ?? ""
          office = data["maxOfficeDays"]?.number.map { String(Int($0)) } ?? ""
          notice = data["noticeWeeks"]?.number.map { String(Int($0)) } ?? ""
          if let local = await draftCache?.read(draftKey) {
            restoredConflict = local["baseline"] != (input.value ?? .null)
            data = local["data"] ?? data
            tags = local["tags"]?.string ?? tags
            roles = local["roles"]?.string ?? roles
            locations = local["locations"]?.string ?? locations
            category = local["category"]?.string ?? category
            memoryMode = local["memoryMode"]?.string ?? memoryMode
            currency = local["currency"]?.string ?? currency
            period = local["period"]?.string ?? period
            amount = local["amount"]?.string ?? amount
            office = local["office"]?.string ?? office
            notice = local["notice"]?.string ?? notice
          }
          initialized = true
        }
    }.interactiveDismissDisabled(busy)
  }
  private func strings(_ key: String) -> String {
    (data[key]?.array ?? []).compactMap(\.string).joined(separator: ", ")
  }
  private func binding(_ key: String) -> Binding<String> {
    Binding(get: { data[key]?.string ?? "" }, set: { data[key] = .string($0) })
  }
  private func list(_ text: String) -> JSONValue {
    .array(
      text.split(separator: ",").map { .string($0.trimmingCharacters(in: .whitespacesAndNewlines)) }
        .filter { $0 != .string("") })
  }
  private func save() async {
    guard let api = session.aiAPI else { return }
    if input.kind == "profile",
      [amount, office, notice].contains(where: { !$0.isEmpty && (Double($0)?.isFinite != true) })
    {
      error = "Enter valid numbers or leave optional fields empty."
      return
    }
    busy = true
    defer { busy = false }
    var body = JSONValue.object(
      Dictionary(uniqueKeysWithValues: fields.map { ($0, data[$0] ?? .string("")) }))
    var path =
      "/career/" + (input.kind == "fact" ? "facts" : input.kind == "story" ? "stories" : "profile")
    var method = input.kind == "profile" ? "PUT" : "POST"
    if input.kind == "fact" {
      if let id = input.value?["id"]?.string {
        path += "/" + DocumentAPI.component(id)
        method = "PATCH"
      } else {
        body["category"] = .string(category)
        body["source"] = .object([
          "kind": .string("manual"), "id": .string(""), "quote": .string(""),
        ])
      }
    } else if input.kind == "story" {
      body["tags"] = list(tags)
      let usable = Set(
        supportingFacts.filter(CareerParity.eligibleFact).compactMap { $0["id"]?.string })
      body["factIds"] = .array(
        (data["factIds"]?.array ?? []).filter { usable.contains($0.string ?? "") })
      body["applicationId"] = data["applicationId"] ?? .null
      if let id = data["id"] { body["id"] = id }
    } else {
      body["targetRoles"] = list(roles)
      body["locations"] = list(locations)
      body["memoryMode"] = .string(memoryMode)
      body["minBase"] = .object([
        "amount": Double(amount).map(JSONValue.number) ?? .null,
        "currency": .string(currency.uppercased()), "period": .string(period),
      ])
      body["maxOfficeDays"] = Double(office).map(JSONValue.number) ?? .null
      body["noticeWeeks"] = Double(notice).map(JSONValue.number) ?? .null
    }
    do {
      _ = try await api.json(method, path, body: body)
      initialized = false
      try? await draftCache?.discardDraft(draftKey, token: draftToken)
      await reload()
      dismiss()
    } catch { self.error = AIErrorText.describe(error) }
  }
}
