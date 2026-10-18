import ReactiveResumeKit
import SwiftUI

/// Improve chooses an exact paragraph/bullet; suggestions never replace an asynchronously changed field.
struct ImproveSheet: View {
  let field: WriteBinding
  let renderer: DocumentRenderer
  @Environment(\.dismiss) private var dismiss
  @State private var blocks: [JSONValue] = []
  @State private var selected = 0
  @State private var request = ""
  @State private var result: JSONValue?
  @State private var source = ""
  @State private var busy = false
  @State private var error: String?
  var body: some View {
    NavigationStack {
      Form {
        Section("Passage") {
          Picker("Paragraph or Bullet", selection: $selected) {
            ForEach(Array(blocks.enumerated()), id: \.offset) { index, block in
              Text(block["text"]?.string ?? "").tag(index)
            }
          }
          if blocks.indices.contains(selected) {
            Text(blocks[selected]["text"]?.string ?? "")
          }
        }
        Section {
          Button("Stronger Verb") { run("verb") }
          Button("Add a Result") { run("result") }
          Button("Make It Shorter") { run("shorter") }
          TextField("Your Request", text: $request, axis: .vertical)
          Button("Improve with Request") { run("custom") }.disabled(request.isEmpty)
        }.disabled(blocks.isEmpty || busy)
        if let result {
          Section("Suggestion") {
            AIResultView(value: result)
            if result["addsFacts"]?.bool == true {
              Text("Check that every fact is accurate before accepting.")
                .foregroundStyle(.orange)
            }
            Button("Replace Passage") { replace() }.disabled(
              busy || field.draft.isLocked)
            Button("Keep Mine") { dismiss() }
            AIReportButton(
              source: field.draft.kind == .letter ? "letter" : "writing",
              content: result["text"]?.string ?? "AI suggestion")
          }
        }
        if busy { ProgressView() }
        if let error {
          Text(error).foregroundStyle(.red)
          AIProviderLink()
        }
      }
      .navigationTitle("Improve")
      .toolbar {
        ToolbarItem(placement: .cancellationAction) {
          Button("Close") { dismiss() }.disabled(busy)
        }
      }
      .task {
        source = field.value?.string ?? ""
        do {
          blocks =
            try await renderer.core(
              "proposals.splitBlocks", .object(["html": .string(source)])
            )
            .array ?? []
        } catch { self.error = AIErrorText.describe(error) }
      }
    }.interactiveDismissDisabled(busy)
  }
  private func run(_ action: String) {
    guard blocks.indices.contains(selected) else { return }
    busy = true
    result = nil
    error = nil
    Task {
      defer { busy = false }
      do {
        result = try await renderer.api.json(
          "POST", "/ai/improvements",
          body: .object([
            "line": blocks[selected]["text"] ?? .string(""),
            "action": .string(action),
            "request": .string(request),
            "where": .string(field.path.joined(separator: ".")),
            "context": .string(String(source.prefix(10000))),
          ]))
      } catch { self.error = AIErrorText.describe(error) }
    }
  }
  private func replace() {
    guard field.value?.string == source, blocks.indices.contains(selected),
      let new = result?["text"]?.string, let before = blocks[selected]["html"]?.string
    else {
      error = String(localized: "This passage changed. Ask for a fresh suggestion.")
      return
    }
    busy = true
    Task {
      defer { busy = false }
      do {
        let after = try await renderer.core(
          "proposals.replaceBlockText",
          .object(["block": .string(before), "text": .string(new)]))
        let response = try await renderer.core(
          "proposals.applyTo",
          .object([
            "value": .string(source),
            "proposal": .object(["before": .string(before), "after": after]),
          ]))
        guard let next = response["value"], next != .null, field.value?.string == source,
          !field.draft.isLocked, field.draft.conflict == nil
        else { throw AISafetyError.staleProposal }
        field.set(next, structural: true)
        dismiss()
      } catch { self.error = AIErrorText.describe(error) }
    }
  }

}

@Observable final class WritingReviewState {
  var result: JSONValue?
  var proposals: [JSONValue] = []
  var notes: JSONValue = .null
  var busy = false
  var error: String?
}

struct WritingReviewSection: View {
  let draft: DraftSession
  let renderer: DocumentRenderer
  @Bindable var state: WritingReviewState
  var body: some View {
    Section("Writing Review") {
      Text(
        "AI reviews clarity and phrasing. It is not part of the readability score. Check every suggestion against your experience before accepting."
      )
      Button("Review Writing", systemImage: "sparkles") { Task { await review() } }.disabled(
        state.busy)
      if state.busy { ProgressView() }
      if let result = state.result {
        AIResultView(value: result["summary"] ?? .null)
        AIResultView(value: result["strengths"] ?? .null)
        ForEach(Array(state.proposals.enumerated()), id: \.offset) { index, proposal in
          WritingProposalCard(draft: draft, renderer: renderer, proposal: proposal) {
            accepted in
            if accepted {
              accept(index)
            } else {
              state.proposals[index]["status"] = .string("rejected")
            }
          }
        }
        AIResultView(value: state.notes)
        AIReportButton(
          source: "writing",
          content: String(data: (try? result.data()) ?? Data(), encoding: .utf8)
            ?? "Writing review"
        )
      }
      if let error = state.error {
        Text(error).foregroundStyle(.red)
        AIProviderLink()
      }
    }
  }
  private func accept(_ index: Int) {
    state.busy = true
    Task {
      defer { state.busy = false }
      do {
        try await draft.acceptProposal(state.proposals[index], renderer: renderer)
        state.proposals[index]["status"] = .string("accepted")
      } catch { self.state.error = AIErrorText.describe(error) }
    }
  }
  private func review() async {
    guard let content = draft.content else { return }
    state.busy = true
    state.error = nil
    defer { state.busy = false }
    do {
      let passages = Array(
        (try await renderer.core(
          "proposals.passages",
          .object([
            "data": content, "summary": .string(String(localized: "Summary")),
            "bullet": .string(String(localized: "bullet {n}")),
            "paragraph": .string(String(localized: "paragraph {n}")),
          ])
        ).array ?? []).prefix(120))
      let markdown =
        try await renderer.core("resume.markdown", .object(["data": content])).string ?? ""
      let sent = passages.map { passage in
        JSONValue.object([
          "id": passage["id"] ?? .string(""),
          "where": .string(String((passage["location"]?.string ?? "").prefix(200))),
          "text": .string(String((passage["text"]?.string ?? "").prefix(1000))),
        ])
      }
      let response = try await renderer.api.json(
        "POST", "/ai/ats-reviews",
        body: .object([
          "extractedText": .string(String(markdown.prefix(50000))),
          "findings": .array([]),
          "passages": .array(sent),
        ]))
      let mapped = try await renderer.core(
        "proposals.fromReview",
        .object([
          "passages": .array(passages),
          "suggestions": response["suggestions"] ?? .array([]),
        ]))
      state.result = response
      state.proposals = mapped["proposals"]?.array ?? []
      state.notes = mapped["notes"] ?? .null
    } catch { self.state.error = AIErrorText.describe(error) }
  }
}

private struct WritingProposalCard: View {
  let draft: DraftSession
  let renderer: DocumentRenderer
  let proposal: JSONValue
  let decide: (Bool) -> Void
  @State private var status = "pending"
  var body: some View {
    VStack(alignment: .leading, spacing: 8) {
      Text(proposal["location"]?.string ?? "Suggested Edit").font(.headline)
      ProposalPassageView(html: proposal["before"]?.string ?? "").font(.footnote).foregroundStyle(
        .secondary)
      ProposalPassageView(html: proposal["after"]?.string ?? "")
      Text(proposal["why"]?.string ?? "").font(.footnote)
      Text(status.capitalized).font(.caption)
      HStack {
        Button("Accept") { decide(true) }
        Button("Reject", role: .destructive) { decide(false) }
      }
      .disabled(status != "pending" || draft.isLocked || draft.conflict != nil)
    }
    .task(id: "\(draft.changes):\(proposal.hashValue)") {
      if let data = draft.content {
        status =
          (try? await renderer.core(
            "proposals.state",
            .object(["data": data, "proposals": .array([proposal])])
          ).array?.first?.string) ?? "stale"
      }
    }
  }
}

struct LetterDraftSection: View {
  let draft: DraftSession
  let renderer: DocumentRenderer
  @State private var generated = ""
  @State private var source = ""
  @State private var busy = false
  @State private var error: String?
  @State private var task: Task<Void, Never>?
  var body: some View {
    Section("Draft with AI") {
      Text(
        "Drafts use the linked resume and application posting. Review all facts before keeping text."
      )
      Button("Draft Letter", systemImage: "sparkles") { generate("draft") }.disabled(
        busy || draft.isLocked)
      if busy {
        ProgressView("Drafting…")
        Button("Cancel") { task?.cancel() }
      }
      if !generated.isEmpty {
        AgentMarkdown(text: generated)
        HStack {
          Button("Shorter") { generate("shorter") }
          Button("More Personal") { generate("personal") }
        }.disabled(busy)
        Button("Keep Draft") {
          guard draft.content?["content"]?.string == source else {
            error = String(
              localized:
                "Your letter changed. Keep your edits or generate a fresh draft."
            )
            return
          }
          draft.update(newStep: true) {
            $0["content"] = .string(AIHTML.paragraphs(generated))
          }
          generated = ""
        }.disabled(busy || draft.isLocked)
        Button("Discard", role: .destructive) { generated = "" }.disabled(busy)
        AIReportButton(source: "letter", content: generated)
      }
      if let error {
        Text(error).foregroundStyle(.red)
        AIProviderLink()
      }
    }.onDisappear { task?.cancel() }
  }
  private func generate(_ variant: String) {
    let previous = generated
    if variant == "draft" { source = draft.content?["content"]?.string ?? "" }
    busy = true
    error = nil
    task = Task {
      var output = ""
      do {
        // Draft endpoint reads saved linked context. Save current edits before requesting it.
        await draft.flush()
        guard !draft.hasUnsavedChanges, draft.conflict == nil else { throw APIError.network }
        try await renderer.api.stream(
          "POST", "/cover-letters/\(DocumentAPI.component(draft.id))/drafts",
          body: .object(["variant": .string(variant), "previous": .string(previous)]),
          letter: true
        ) { part in
          await append(part["delta"]?.string ?? "")
        }
        output = generated
      } catch { self.error = AIErrorText.describe(error) }
      if output.isEmpty, generated.isEmpty { generated = previous }
      busy = false
    }
    generated = ""
  }
  @MainActor private func append(_ text: String) { generated += text }
}

enum AIHTML {
  static func escape(_ text: String) -> String {
    text.replacingOccurrences(of: "&", with: "&amp;").replacingOccurrences(of: "<", with: "&lt;")
      .replacingOccurrences(of: ">", with: "&gt;")
  }
  static func paragraphs(_ text: String) -> String {
    text.components(separatedBy: "\n\n").filter { !$0.isEmpty }.map {
      "<p>" + escape($0).replacingOccurrences(of: "\n", with: "<br>") + "</p>"
    }.joined()
  }
}

struct ProposalPassageView: View {
  let html: String
  @State private var text = AttributedString()
  var body: some View {
    Text(text).textSelection(.enabled).task(id: html) {
      let source = html
      let loaded = try? await Task.detached { try RichTextHTML.load(source).text }.value
      if !Task.isCancelled { text = loaded ?? AttributedString(source) }
    }
  }
}
