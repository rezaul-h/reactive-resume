import ReactiveResumeKit
import SwiftUI
import UniformTypeIdentifiers

struct ApplicationContactInput: Identifiable {
  let id = UUID()
  var index: Int?
  var value: JSONValue
}
struct ApplicationContactEditor: View {
  let store: ApplicationsStore
  let application: ApplicationRecord
  let input: ApplicationContactInput
  @Environment(\.dismiss) private var dismiss
  @State private var value: JSONValue
  @State private var confirmDelete = false
  init(store: ApplicationsStore, application: ApplicationRecord, input: ApplicationContactInput) {
    self.store = store
    self.application = application
    self.input = input
    _value = State(initialValue: input.value)
  }
  var body: some View {
    NavigationStack {
      Form {
        ForEach(["name", "role", "type", "email", "phone"], id: \.self) { key in
          TextField(
            key.capitalized,
            text: Binding(get: { value[key]?.string ?? "" }, set: { value[key] = .string($0) })
          )
          .textInputAutocapitalization(key == "email" ? .never : .words)
          .keyboardType(key == "email" ? .emailAddress : key == "phone" ? .phonePad : .default)
        }
        if let error = store.error { Text(error.message).foregroundStyle(.red) }
        if input.index != nil {
          Button("Remove Contact", role: .destructive) { confirmDelete = true }
        }
      }.navigationTitle(input.index == nil ? "Add Contact" : "Edit Contact")
        .toolbar {
          ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
          ToolbarItem(placement: .confirmationAction) {
            Button("Save") { save(remove: false) }.disabled(
              store.busy
                || (value["name"]?.string ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                  .isEmpty
            )
          }
        }
        .confirmationDialog(
          "Remove Contact?", isPresented: $confirmDelete, titleVisibility: .visible
        ) { Button("Remove", role: .destructive) { save(remove: true) } }
    }
  }
  private func save(remove: Bool) {
    var contacts = application.data["contacts"]?.array ?? []
    if let index = input.index, contacts.indices.contains(index) {
      if remove { contacts.remove(at: index) } else { contacts[index] = value }
    } else if !remove {
      contacts.append(value)
    }
    let payload = JSONValue.object(["contacts": .array(contacts)])
    Task {
      if await store.perform({ _ = try await store.api.update(id: application.id, value: payload) })
      {
        dismiss()
      }
    }
  }
}

struct ApplicationDocumentsView: View {
  let store: ApplicationsStore
  let application: ApplicationRecord
  @Environment(SessionModel.self) private var session
  @Environment(Router.self) private var router
  @State private var uploadKind = "resume"
  @State private var importing = false
  @State private var error: String?
  @State private var detachKind: String?
  private var documents: [DocumentSummary] { session.library?.documents ?? [] }
  var body: some View {
    List {
      ForEach(["resume", "letter"], id: \.self) { kind in
        let key = kind == "resume" ? "resumeId" : "coverLetterId"
        let linked = application.text(key)
        Section(kind == "resume" ? "Saved Resume" : "Saved Cover Letter") {
          if !linked.isEmpty {
            let document = documents.first { $0.documentID == linked }
            Button(document?.name ?? "Open Linked Document", systemImage: "doc.text") {
              router.applications.append(
                .document(
                  kind: kind == "resume" ? .resume : .letter, id: linked,
                  name: document?.name ?? application.role))
            }
            Button("Unlink", role: .destructive) { update(key: key, value: .null) }
          }
          Menu("Link \(kind == "resume" ? "Resume" : "Cover Letter")") {
            ForEach(documents.filter { $0.kind == (kind == "resume" ? .resume : .letter) }) {
              document in
              Button(document.name) { update(key: key, value: .string(document.documentID)) }
            }
          }
        }
      }
      ForEach(["resume", "cover-letter"], id: \.self) { kind in
        let prefix = kind == "resume" ? "resumeFile" : "coverLetter"
        Section(kind == "resume" ? "Sent Resume PDF" : "Sent Cover Letter PDF") {
          if !application.text(prefix + "Url").isEmpty {
            Text(application.text(prefix + "Name"))
            Button("Remove PDF", role: .destructive) { detachKind = kind }
          }
          Button("Attach PDF", systemImage: "paperclip") {
            uploadKind = kind
            importing = true
          }
        }
      }
      if let error { Text(error).foregroundStyle(.red) }
      Text("PDF attachments: up to 10 MiB. Saved documents open in the native builder.").font(
        .footnote
      ).foregroundStyle(.secondary)
    }
    .disabled(store.busy)
    .task { await session.library?.refresh() }
    .fileImporter(isPresented: $importing, allowedContentTypes: [.pdf]) { result in
      let kind = uploadKind
      Task {
        do {
          let url = try result.get()
          let data = try await ApplicationIO.read(url, maximum: 10 * 1024 * 1024)
          await store.perform {
            _ = try await store.api.attach(
              id: application.id, kind: kind, data: data, filename: url.lastPathComponent)
          }
        } catch { self.error = APIError(error).message }
      }
    }
    .confirmationDialog(
      "Remove Attached PDF?",
      isPresented: Binding(get: { detachKind != nil }, set: { if !$0 { detachKind = nil } }),
      titleVisibility: .visible
    ) {
      if let kind = detachKind {
        Button("Remove", role: .destructive) {
          Task {
            await store.perform { _ = try await store.api.detach(id: application.id, kind: kind) }
            detachKind = nil
          }
        }
      }
    }
  }
  private func update(key: String, value: JSONValue) {
    Task {
      await store.perform {
        _ = try await store.api.update(id: application.id, value: .object([key: value]))
      }
      await session.library?.refresh()
    }
  }
}
