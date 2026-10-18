import ReactiveResumeKit
import SwiftUI

/// Native forms use the same structured generation and optimistic-workspace contract as web.
struct ApplicationAIView: View {
  let application: ApplicationRecord
  let tab: String
  var initialQuestion = ""
  var initialStory = ""
  var initialInterview = ""
  var initiallySpoken = false
  @Environment(SessionModel.self) private var session
  @State private var workspace: JSONValue = .object([:])
  @State private var saved: [JSONValue] = []
  @State private var result: JSONValue?
  @State private var spoken = false
  @State private var voiceWorking = false
  @State private var transcriptID: String?
  @State private var question = ""
  @State private var answer = ""
  @State private var countCharacters = false
  @State private var answerExpected: JSONValue?
  @State private var answerID: String?
  @State private var answerFacts: [JSONValue] = []
  @State private var message = ""
  @State private var interview = ""
  @State private var story = ""
  @State private var stories: [JSONValue] = []
  @State private var facts: [JSONValue] = []
  @State private var landed = "mixed"
  @State private var origin = "simulated"
  @State private var busy = false
  @State private var loaded = false
  @State private var error: String?
  @State private var selectedChanges: [String: Set<Int>] = [:]
  @State private var deletion: JSONValue?
  @State private var submit = false
  @State private var filter = "all"
  private var root: String { "/career/workspace/" + DocumentAPI.component(application.id) }
  private var interviews: [ApplicationEntry] {
    application.activity.filter { $0.type == "interview" }
  }
  private var kind: String {
    [
      "Fit": "fit", "Apply": "answers", "Prepare": "briefing", "Practise": "practice",
      "Debrief": "debrief", "Messages": "reply",
    ][tab] ?? ""
  }
  private var shown: [JSONValue] {
    saved.filter {
      tab == "Saved"
        ? filter == "all" || $0["data"]?["kind"]?.string == filter
        : $0["data"]?["kind"]?.string == kind
    }
  }
  var body: some View {
    Form {
      if !loaded { ProgressView() }
      if let error {
        Section {
          Text(error).foregroundStyle(.red)
          Button("Reload") { Task { await load() } }
          AIProviderLink()
        }
      }
      Section {
        NavigationLink("Ask Coach About This Application") {
          AgentThreadsView(applicationID: application.id)
        }
      }
      switch tab {
      case "Fit":
        Section {
          Text(
            "Check your experience against this posting. Review evidence and gaps before applying.")
          generateButton("Check Fit", task: .object(["task": .string("fit")]))
        }
      case "Apply": applyFields
      case "Prepare":
        Section {
          interviewPicker
          if interviews.isEmpty { Text("Schedule an interview from the Interviews tab to prepare for it.") }
          generateButton(
            "Generate Briefing",
            task: .object(["task": .string("briefing"), "interviewId": .string(interview)])
          ).disabled(interview.isEmpty)
          if let selected = interviews.first(where: { $0.id == interview }) {
            ApplicationParticipants(interview: selected)
          }
        }
        Section("Questions to Ask") {
          TextField("Question", text: $question, axis: .vertical)
          Text("Up to 20 questions, 400 characters each.").font(.caption).foregroundStyle(.secondary)
          Button("Save Question") {
            Task {
              var rows = workspace["questions"]?.array ?? []
              rows.append(.object([
                "text": .string(question.trimmingCharacters(in: .whitespacesAndNewlines)),
                "origin": .string("manual"),
              ]))
              if await save(["questions": .array(rows)]) { question = "" }
            }
          }.disabled(question.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ||
            question.utf16.count > 400 || (workspace["questions"]?.array?.count ?? 0) >= 20)
          ForEach(Array((workspace["questions"]?.array ?? []).enumerated()), id: \.offset) { index, row in
            VStack(alignment: .leading) {
              Text(row["text"]?.string ?? "")
              ShareLink("Copy or Share Question", item: row["text"]?.string ?? "")
              Button("Remove Question", role: .destructive) {
                Task {
                  var rows = workspace["questions"]?.array ?? []
                  rows.remove(at: index)
                  await save(["questions": .array(rows)])
                }
              }
            }
          }
        }
      case "Practise", "Debrief": practiceFields
      case "Messages":
        Section("Message Received") {
          TextField("Paste a recruiter message or offer", text: $message, axis: .vertical)
            .lineLimit(5...14)
          Button("Save Message") { Task { await save(["message": .string(message)]) } }
          generateButton(
            "Draft Reply", task: .object(["task": .string("reply"), "message": .string(message)])
          ).disabled(message.isEmpty)
        }
      default:
        Picker("Saved Kind", selection: $filter) {
          ForEach(
            ["all", "fit", "briefing", "practice", "debrief", "answers", "reply", "offer"],
            id: \.self
          ) { Text(ApplicationAIResult.kindLabel($0)).tag($0) }
        }
      }
      if let result {
        Section("Latest Result") {
          ApplicationAIResult(data: result["item"]?["data"] ?? result)
          if let item = result["item"] {
            workActions(item)
            if let reply = item["data"]?["reply"]?.string {
              ApplicationReplyEditor(reply: reply).id(item["id"]?.string ?? "latest")
            }
          }
          if tab == "Apply", let generated = result["answer"]?["text"]?.string {
            Button("Use Suggested Answer") {
              answer = generated
              answerFacts = result["answer"]?["factIds"]?.array ?? []
            }
          }
          AIReportButton(source: "career", content: report(result))
        }
      }
      Section(tab == "Saved" ? "Saved Work" : "Previous Results") {
        if shown.isEmpty { Text("Nothing saved yet.").foregroundStyle(.secondary) }
        ForEach(Array(shown.enumerated()), id: \.offset) { _, item in
          savedCard(item)
        }
      }
    }.disabled(busy)
      .task(id: tab) { await load() }
      .refreshable { await load() }
      .confirmationDialog(
        "Delete saved work?",
        isPresented: Binding(get: { deletion != nil }, set: { if !$0 { deletion = nil } })
      ) {
        Button("Delete", role: .destructive) {
          if let item = deletion {
            deletion = nil
            Task {
              await perform {
                _ = try await session.aiAPI?.json(
                  "DELETE", "/career/saved/" + DocumentAPI.component(item["id"]?.string ?? ""))
              }
            }
          }
        }
      }
      .confirmationDialog("Mark this application as submitted?", isPresented: $submit) {
        Button("Mark Submitted") {
          Task {
            await perform {
              _ = try await session.aiAPI?.json(
                "POST", root + "/submit",
                body: .object([
                  "answers": workspace["answers"] ?? .array([]),
                  "expectedAnswers": workspace["answers"] ?? .array([]),
                ]))
              await session.applications?.refresh()
            }
          }
        }
      } message: {
        Text(
          "This records your current documents and answers as submitted. It does not send them to an employer."
        )
      }
  }
  private func savedCard(_ item: JSONValue) -> some View {
    let data = item["data"] ?? .null
    let title =
      item["title"]?.string ?? data["title"]?.string ?? ApplicationAIResult.kindLabel(data["kind"]?.string ?? "")
    return DisclosureGroup(title) {
      ApplicationAIResult(data: data)
      workActions(item)
      if data["kind"]?.string == "reply", data["applied"] == .null { replyChanges(item) }
      if let reply = data["reply"]?.string {
        ApplicationReplyEditor(reply: reply).id(item["id"]?.string ?? "")
      } else {
        ShareLink(item: report(data)) { Label("Copy or Share", systemImage: "square.and.arrow.up") }
      }
      AIReportButton(source: "career", content: report(data))
      Button("Delete Saved Item", role: .destructive) { deletion = item }
    }
  }

  private func workActions(_ item: JSONValue) -> some View {
    ApplicationAIWorkActions(
      data: item["data"] ?? .null, itemID: item["id"]?.string ?? "",
      application: application, interviewID: item["interviewId"]?.string ?? "", stories: stories, workspace: workspace,
      facts: facts, save: save, rememberEvidence: rememberEvidence
    ) { text in
      await perform {
        _ = try await session.aiAPI?.json(
          "POST", "/career/facts",
          body: .object([
            "applicationId": .string(application.id), "text": .string(text),
            "category": .string("experience"),
            "source": .object([
              "kind": .string("debrief"), "id": item["id"] ?? .string(""), "quote": .string(text),
            ]),
          ]))
      }
    }
  }
  private func rememberEvidence(_ text: String) async -> String? {
    var id: String?
    await perform {
      let fact = try await session.aiAPI?.json(
        "POST", "/career/facts",
        body: .object([
          "applicationId": .null, "category": .string("experience"), "text": .string(text),
          "source": .object([
            "kind": .string("manual"), "id": .string(UUID().uuidString), "quote": .string(text),
          ]),
        ]))
      id = fact?["id"]?.string
    }
    return id
  }
  private var interviewPicker: some View {
    Picker("Interview", selection: $interview) {
      Text("None").tag("")
      ForEach(interviews) { Text($0.title + " · " + $0.at.formatted()).tag($0.id) }
    }
  }
  private var practiceFields: some View {
    Section {
      interviewPicker
      TextField("Interview Question", text: $question, axis: .vertical).disabled(voiceWorking)
      if tab == "Practise" {
        CareerVoiceControls(
          applicationID: application.id, question: question, answer: $answer, spoken: $spoken,
          transcriptID: $transcriptID, working: $voiceWorking)
      }
      TextField("Your Answer", text: $answer, axis: .vertical).lineLimit(5...14).disabled(
        voiceWorking)
      if tab == "Practise" {
        Picker("Origin", selection: $origin) {
          Text("Simulated").tag("simulated")
          Text("Recalled").tag("recalled")
        }
        Picker("Story", selection: $story) {
          Text("None").tag("")
          ForEach(Array(stories.enumerated()), id: \.offset) { _, s in
            Text(s["title"]?.string ?? "Story").tag(s["id"]?.string ?? "")
          }
        }
      } else {
        Picker("How It Landed", selection: $landed) {
          Text("Well").tag("well")
          Text("Mixed").tag("mixed")
          Text("Not Well").tag("not")
        }
      }
      generateButton(
        tab == "Practise" ? "Get Practice Feedback" : "Reflect on Answer", task: practiceTask
      ).disabled(voiceWorking || question.isEmpty || answer.utf16.count < (tab == "Practise" ? 10 : 1))
    }
  }
  private var practiceTask: JSONValue {
    var task = JSONValue.object([
      "task": .string(tab == "Practise" ? "practice" : "debrief"),
      "interviewId": interview.isEmpty ? .null : .string(interview), "question": .string(question),
      "answer": .string(answer),
    ])
    if tab == "Practise" {
      task["origin"] = .string(origin)
      task["mode"] = .string(spoken && transcriptID != nil ? "spoken" : "typed")
      if !story.isEmpty { task["storyId"] = .string(story) }
    } else {
      task["landed"] = .string(landed)
    }
    return task
  }
  private var applyFields: some View {
    Group {
      Section("Application Answers") {
        Text("Keep up to 30 application questions. Use up to 2,000 characters per question and 6,000 per answer.")
          .font(.caption).foregroundStyle(.secondary)
        Toggle("Count Characters Instead of Words", isOn: $countCharacters)
        if (workspace["answers"]?.array ?? []).isEmpty,
          let sent = saved.first(where: { $0["data"]?["kind"]?.string == "answers" }),
          let rows = sent["data"]?["answers"]?.array, !rows.isEmpty {
          Text("Previously sent answers. Reuse creates editable drafts; sent versions stay unchanged.")
          ForEach(Array(rows.enumerated()), id: \.offset) { _, row in
            VStack(alignment: .leading) {
              Text(row["question"]?.string ?? "").font(.headline)
              Text(row["answer"]?.string ?? "")
            }
          }
          Button("Reuse Sent Answers") {
            Task {
              await save(["answers": .array(rows.map { row in
                .object([
                  "id": .string(UUID().uuidString), "question": row["question"] ?? .string(""),
                  "answer": row["answer"] ?? .string(""), "factIds": .array([]),
                ])
              })])
            }
          }.disabled(rows.count > 30)
        }
        ForEach(Array((workspace["answers"]?.array ?? []).enumerated()), id: \.offset) {
          _, row in
          VStack(alignment: .leading) {
            Text(row["question"]?.string ?? "Question").font(.headline)
            Text(row["answer"]?.string ?? "")
            Text(answerCount(row["answer"]?.string ?? "")).font(.caption).foregroundStyle(.secondary)
            Button("Edit Answer") {
              answerExpected = workspace["answers"] ?? .array([])
              answerID = row["id"]?.string
              question = row["question"]?.string ?? ""
              answer = row["answer"]?.string ?? ""
              answerFacts = row["factIds"]?.array ?? []
            }
            Button("Remove Answer", role: .destructive) {
              Task {
                var rows = workspace["answers"]?.array ?? []
                rows.removeAll { $0["id"] == row["id"] }
                await save(["answers": .array(rows)])
              }
            }
          }
        }
        TextField("Question", text: $question, axis: .vertical)
        TextField("Your Answer", text: $answer, axis: .vertical).lineLimit(3...10)
        Text(answerCount(answer)).font(.caption).foregroundStyle(.secondary)
        if question.utf16.count > 2000 || answer.utf16.count > 6000 {
          Text("Shorten the question to 2,000 characters and the answer to 6,000 before saving.").foregroundStyle(.red)
        }
        Button(answerID == nil ? "Save Answer" : "Update Answer") {
          Task {
            var rows = answerExpected?.array ?? workspace["answers"]?.array ?? []
            let row = JSONValue.object([
              "id": .string(answerID ?? UUID().uuidString), "question": .string(question),
              "answer": .string(answer), "factIds": .array(answerFacts),
            ])
            if let answerID {
              guard let index = rows.firstIndex(where: { $0["id"]?.string == answerID }) else {
                error = "This answer was removed. Reload before saving."
                return
              }
              rows[index] = row
            } else {
              rows.append(row)
            }
            if await saveAnswers(rows, expected: answerExpected ?? workspace["answers"] ?? .array([])) {
              answerExpected = nil
              question = ""
              answer = ""
              answerID = nil
              answerFacts = []
            }
          }
        }.disabled(question.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ||
          question.utf16.count > 2000 || answer.utf16.count > 6000 ||
          (answerID == nil && (workspace["answers"]?.array?.count ?? 0) >= 30))
        if answerID == nil && (workspace["answers"]?.array?.count ?? 0) >= 30 {
          Text("You can keep up to 30 application questions.").foregroundStyle(.secondary)
        }
        if answerID != nil {
          Button("Cancel Editing Answer") {
            answerExpected = nil
            answerID = nil
            question = ""
            answer = ""
            answerFacts = []
          }
        }
        generateButton(
          "Improve Answer",
          task: .object([
            "task": .string("answer"), "question": .string(question), "answer": .string(answer),
          ])
        ).disabled(question.isEmpty)
      }
      Section("Submission Checklist") {
        ForEach(
          Array(
            [
              "Review the selected resume and cover letter in their editors.",
              "Check every claim, date and result against your experience.",
              "Review required form answers and remove unsupported claims.",
              "Submit through the employer's application page yourself.",
              "Mark the application as applied to keep the versions you sent.",
            ].enumerated()), id: \.offset
        ) { index, title in
          Toggle(
            title,
            isOn: Binding(
              get: { workspace["checklist"]?.array?.contains(.number(Double(index))) == true },
              set: { checked in
                Task {
                  var ticks = workspace["checklist"]?.array ?? []
                  ticks.removeAll { $0 == .number(Double(index)) }
                  if checked { ticks.append(.number(Double(index))) }
                  await save(["checklist": .array(ticks)])
                }
              }))
        }
        if answerID != nil || !question.isEmpty || !answer.isEmpty {
          Text("Save or cancel your answer draft before recording a snapshot or submission.")
            .font(.caption).foregroundStyle(.secondary)
        }
        Button("Save Answers Snapshot") {
          Task { await perform { _ = try await session.aiAPI?.json("POST", root + "/answers") } }
        }.disabled(answerID != nil || !question.isEmpty || !answer.isEmpty)
        Button("Mark Submitted") { submit = true }
          .disabled(answerID != nil || !question.isEmpty || !answer.isEmpty)
      }
    }
  }
  private func saveAnswers(_ rows: [JSONValue], expected: JSONValue) async -> Bool {
    await perform {
      _ = try await session.aiAPI?.json("PATCH", root, body: .object([
        "answers": .array(rows), "expected": .object(["answers": expected]),
      ]))
    }
  }
  private func answerCount(_ text: String) -> String {
    countCharacters ? "\(text.unicodeScalars.count) characters" :
      "\(text.split(whereSeparator: { $0.isWhitespace }).count) words"
  }
  private func replyChanges(_ item: JSONValue) -> some View {
    VStack(alignment: .leading) {
      ForEach(Array((item["data"]?["changes"]?.array ?? []).enumerated()), id: \.offset) {
        index, change in
        Toggle(
          isOn: Binding(
            get: { selectedChanges[item["id"]?.string ?? ""]?.contains(index) == true },
            set: {
              if $0 {
                selectedChanges[item["id"]?.string ?? "", default: []].insert(index)
              } else {
                selectedChanges[item["id"]?.string ?? "", default: []].remove(index)
              }
            })
        ) { ApplicationReplyChange(change: change) }
      }
      Button("Apply Selected Changes") {
        Task {
          await perform {
            _ = try await session.aiAPI?.json(
              "POST", "/career/saved/\(DocumentAPI.component(item["id"]?.string ?? ""))/apply",
              body: .object([
                "changes": .array(
                  (selectedChanges[item["id"]?.string ?? ""] ?? []).sorted().map {
                    .number(Double($0))
                  })
              ]))
            selectedChanges[item["id"]?.string ?? ""] = []
            await session.applications?.refresh()
          }
        }
      }.disabled(selectedChanges[item["id"]?.string ?? ""]?.isEmpty != false)
    }
  }
  private func generateButton(_ title: String, task: JSONValue) -> some View {
    Button(title, systemImage: "sparkles") {
      Task {
        await perform {
          if tab == "Practise", let transcriptID {
            _ = try await session.aiAPI?.json(
              "PUT", "/career/voice/transcripts/" + DocumentAPI.component(transcriptID),
              body: .object([
                "text": .string(answer.trimmingCharacters(in: .whitespacesAndNewlines))
              ]))
          }
          result = try await session.aiAPI?.json(
            "POST", "/career/generate",
            body: .object([
              "applicationId": .string(application.id),
              "locale": .string(Locale.current.identifier.replacingOccurrences(of: "_", with: "-")),
              "task": task,
            ]))
        }
      }
    }
  }
  private func report(_ value: JSONValue) -> String {
    String(data: (try? value.data()) ?? Data(), encoding: .utf8) ?? "AI result"
  }
  private func load() async {
    guard let api = session.aiAPI else { return }
    defer { loaded = true }
    do {
      if !loaded {
        question = initialQuestion
        story = initialStory
        interview = initialInterview
        spoken = initiallySpoken
      }
      if tab == "Prepare", interview.isEmpty {
        interview = interviews.filter { $0.end >= .now }.sorted { $0.at < $1.at }.first?.id ?? ""
      }
      workspace = try await api.json("GET", root)
      saved =
        try await api.json(
          "GET", "/career/saved?applicationId=" + DocumentAPI.component(application.id)
        ).array ?? []
      if tab == "Practise", question.isEmpty {
        let briefing = saved.first {
          $0["data"]?["kind"]?.string == "briefing"
            && $0["interviewId"]?.string == (interview.isEmpty ? nil : interview)
        }
        question =
          briefing?["data"]?["practiceQuestions"]?.array?.first?.string
          ?? String(
            localized:
              "Tell me about a piece of work you're proud of. What was your part in it, and how did you measure success?"
          )
      }
      stories =
        try await api.json(
          "GET", "/career/stories?applicationId=" + DocumentAPI.component(application.id)
        ).array ?? []
      facts =
        try await api.json(
          "GET", "/career/facts?applicationId=" + DocumentAPI.component(application.id)
        ).array ?? []
      if message.isEmpty { message = workspace["message"]?.string ?? "" }
      error = nil
    } catch { self.error = AIErrorText.describe(error) }
  }
  @discardableResult private func save(_ values: [String: JSONValue]) async -> Bool {
    var body = values
    body["expected"] = .object(
      Dictionary(uniqueKeysWithValues: values.keys.map { ($0, workspace[$0] ?? .null) }))
    return await perform { _ = try await session.aiAPI?.json("PATCH", root, body: .object(body)) }
  }
  @discardableResult private func perform(_ operation: () async throws -> Void) async -> Bool {
    guard !busy else { return false }
    busy = true
    error = nil
    defer { busy = false }
    do {
      try await operation()
      await load()
      return true
    } catch {
      self.error = AIErrorText.describe(error)
      return false
    }
  }
}

private struct ApplicationAIWorkActions: View {
  let data: JSONValue
  let itemID: String
  let application: ApplicationRecord
  let interviewID: String
  let stories: [JSONValue]
  let workspace: JSONValue
  let facts: [JSONValue]
  let save: ([String: JSONValue]) async -> Bool
  let rememberEvidence: (String) async -> String?
  let remember: (String) async -> Bool
  @State private var remembered = false
  var body: some View {
    switch data["kind"]?.string {
    case "fit":
      ApplicationFitActions(
        data: data, workspace: workspace, facts: facts, save: save, remember: rememberEvidence)
    case "briefing":
      ApplicationPreparationActions(
        application: application, interviewID: interviewID, data: data, itemID: itemID,
        stories: stories, workspace: workspace, save: save)
    case "debrief":
      if let text = data["remember"]?.string {
        Button(remembered ? "Saved to Career Knowledge" : "Remember for This Application") {
          Task { remembered = await remember(text) }
        }.disabled(remembered)
      }
    default: EmptyView()
    }
  }
}

/// Local review draft. Sharing never sends a reply or applies proposed application changes.
private struct ApplicationReplyEditor: View {
  let reply: String
  @State private var draft: String?
  var body: some View {
    TextField("Review Proposed Reply", text: Binding(
      get: { draft ?? reply }, set: { draft = $0 }), axis: .vertical).lineLimit(5...16)
    Text("Edit before copying or sharing. Send it yourself after reviewing every detail.")
      .font(.caption).foregroundStyle(.secondary)
    ShareLink(item: draft ?? reply) { Label("Copy or Share Reviewed Reply", systemImage: "square.and.arrow.up") }
      .disabled((draft ?? reply).trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
  }
}
