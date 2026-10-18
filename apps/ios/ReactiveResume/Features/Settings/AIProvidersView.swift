import ReactiveResumeKit
import SwiftUI

struct AIProvidersView: View {
  @State private var context: SettingsContext
  init(context: SettingsContext = SettingsContext()) { _context = State(initialValue: context) }
  @State private var adding = false
  var body: some View {
    SettingsPage<[SettingsProvider], _>(title: "AI Providers", resource: .providers) {
      providers, api, reload in
      Section {
        Text(
          "Writing help, tailored suggestions and the assistant. The default provider is used wherever you don't pick a different one."
        )
        Text(
          "The key is encrypted on the server and never shown again. Saving tests the connection."
        ).foregroundStyle(.secondary)
      }
      if providers.isEmpty {
        Section {
          ContentUnavailableView(
            "No AI Providers", systemImage: "sparkles",
            description: Text(
              "Add a provider to use writing help and the assistant."))
        }
      }
      ForEach(providers) { provider in ProviderRow(provider: provider, api: api, reload: reload) }
      if !providers.contains(where: \.managed) {
        Section { Button("Add AI Provider", systemImage: "plus") { adding = true } }
          .sheet(isPresented: $adding) {
            NavigationStack {
              ProviderEditor(api: api, existing: nil, reload: reload)
            }
          }
      }
    }.environment(context)
  }
}
private struct ProviderRow: View {
  let provider: SettingsProvider
  let api: SettingsAPI
  let reload: () async -> Void
  @State private var busy = false
  @State private var message: String?
  @State private var editing = false
  @State private var deleting = false
  var body: some View {
    Section {
      LabeledContent(
        provider.label,
        value: provider.managed ? "Managed by Server" : provider.isDefault ? "Default" : "")
      LabeledContent("Model", value: provider.model)
      LabeledContent(
        "Status",
        value: provider.testStatus == "failure"
          ? "Needs Attention" : provider.enabled ? "Ready" : "Off")
      if !provider.apiKeyPreview.isEmpty { LabeledContent("Key", value: provider.apiKeyPreview) }
      if let error = provider.testError { Text(error).foregroundStyle(.secondary) }
      if let message { Text(message).foregroundStyle(.secondary) }
      if !provider.managed {
        Button("Test Connection") { run("/tests") }
        if provider.enabled && provider.testStatus == "success" && !provider.isDefault {
          Button("Make Default") { run("/default") }
        }
        Button("Edit") { editing = true }
        Button("Delete Provider", role: .destructive) { deleting = true }
      }
      if busy { ProgressView() }
    }.disabled(busy)
      .sheet(isPresented: $editing) {
        NavigationStack { ProviderEditor(api: api, existing: provider, reload: reload) }
      }
      .confirmationDialog(
        "Delete this provider? Its saved key is deleted. Conversations using it need another provider.",
        isPresented: $deleting, titleVisibility: .visible
      ) {
        Button("Delete Provider", role: .destructive) { run("", method: "DELETE") }
      }
  }
  private func run(_ suffix: String, method: String = "POST") {
    Task {
      busy = true
      message = nil
      defer { busy = false }
      do {
        if method == "DELETE" {
          try await api.deleteProvider(id: provider.id)
        } else if suffix == "/default" {
          try await api.defaultProvider(id: provider.id)
        } else {
          _ = try await api.testProvider(id: provider.id)
        }
        await reload()
      } catch {
        message = APIError(error).message
        await reload()
      }
    }
  }
}
private struct ProviderEditor: View {
  let api: SettingsAPI
  let existing: SettingsProvider?
  let reload: () async -> Void
  @Environment(\.dismiss) private var dismiss
  @State private var label = ""
  @State private var provider = "openai"
  @State private var model = ""
  @State private var baseURL = ""
  @State private var key = ""
  @State private var savedID: String?
  @State private var creationUncertain = false
  @State private var busy = false
  @State private var message: String?
  private let options = [
    "openai", "anthropic", "gemini", "vercel-ai-gateway", "openrouter", "mistral", "cohere", "xai",
    "groq", "deepseek", "togetherai", "fireworks", "cerebras", "perplexity", "ollama",
    "openai-compatible",
  ]
  var body: some View {
    Form {
      Section {
        if existing == nil {
          Picker("Provider", selection: $provider) {
            ForEach(options, id: \.self) { Text($0).tag($0) }
          }
        }
        TextField("Name", text: $label)
        TextField("Model ID", text: $model).textInputAutocapitalization(.never)
          .autocorrectionDisabled()
        NavigationLink("Model Suggestions") {
          ModelSuggestions(provider: provider, selection: $model)
        }
        TextField("Base URL", text: $baseURL).keyboardType(.URL).textInputAutocapitalization(
          .never
        )
        .autocorrectionDisabled()
        SecureField(existing == nil ? "API Key" : "New API Key (optional)", text: $key)
          .textInputAutocapitalization(.never).autocorrectionDisabled()
      } footer: {
        Text(
          "The key is encrypted on the server and never shown again. Saving tests the connection. Your chosen provider receives the content you ask AI to work with."
        )
      }
      if let existing {
        Section {
          Toggle(
            "Use This Provider",
            isOn: Binding(
              get: { existing.enabled },
              set: { enabled in
                Task {
                  busy = true
                  defer { busy = false }
                  do {
                    try await api.enableProvider(
                      id: existing.id,
                      enabled: enabled)
                    await reload()
                    dismiss()
                  } catch { message = APIError(error).message }
                }
              })
          ).disabled(existing.testStatus != "success")
        } footer: {
          Text("Only providers that pass their test can be turned on.")
        }
      }
      SettingsActionError(message: message)
      Section {
        Button("Save and Test") { Task { await save() } }.disabled(
          model.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            || (existing == nil && provider != "ollama" && key.isEmpty))
        if busy { ProgressView() }
      }
    }.disabled(busy)
      .navigationTitle(existing == nil ? "Add AI Provider" : "Edit AI Provider")
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItem(placement: .cancellationAction) {
          Button("Close") { dismiss() }.disabled(busy)
        }
      }
      .interactiveDismissDisabled(busy)
      .task {
        if let existing {
          label = existing.label
          provider = existing.provider
          model = existing.model
          baseURL = existing.baseURL ?? ""
        }
      }
      .onDisappear { key = "" }
  }
  private func save() async {
    busy = true
    message = nil
    defer { busy = false }
    do {
      let id = try await api.saveProvider(
        id: existing?.id ?? savedID, label: label.isEmpty ? provider : label,
        provider: provider,
        model: model.trimmingCharacters(in: .whitespacesAndNewlines),
        baseURL: baseURL.trimmingCharacters(in: .whitespacesAndNewlines),
        apiKey: (existing == nil && savedID == nil) || !key.isEmpty
          ? key.trimmingCharacters(in: .whitespacesAndNewlines) : nil)
      savedID = id
      key = ""
      let tested = try await api.testProvider(id: id)
      await reload()
      if tested.testStatus == "success" {
        dismiss()
      } else {
        message =
          tested.testError
          ?? "The provider did not answer. Check the model, key and base URL."
      }
    } catch {
      if existing == nil && savedID == nil && APIError(error) == .network {
        creationUncertain = true
        message =
          "The connection was interrupted. This provider may have been saved. Close this editor and refresh providers before trying again."
      } else {
        message = APIError(error).message
      }
      await reload()
    }
  }
}
