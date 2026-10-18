import ReactiveResumeKit
import SwiftUI

/// Optional public catalog. No server credentials or user content leave the app.
struct ModelSuggestions: View {
  let provider: String
  @Binding var selection: String
  @Environment(\.dismiss) private var dismiss
  @State private var models: [Model] = []
  @State private var search = ""
  @State private var loading = true
  @State private var failed = false
  private struct Model: Identifiable, Sendable {
    let id: String
    let name: String
    let release: String
  }
  private var catalogID: String? {
    if provider == "openai-compatible" { return nil }
    return [
      "gemini": "google", "vercel-ai-gateway": "vercel", "fireworks": "fireworks-ai",
      "ollama": "ollama-cloud",
    ][provider] ?? provider
  }
  var body: some View {
    List {
      if loading { ProgressView("Loading Model Suggestions…") }
      if failed { Text("Model suggestions are unavailable. You can still enter any model ID.") }
      if !loading && !failed && models.isEmpty {
        Text("No suggestions for this provider. Enter any model ID.")
      }
      ForEach(
        models.filter {
          search.isEmpty || ($0.name + " " + $0.id).localizedCaseInsensitiveContains(search)
        }
      ) { model in
        Button {
          selection = model.id
          dismiss()
        } label: {
          VStack(alignment: .leading) {
            Text(verbatim: model.name).foregroundStyle(.primary)
            Text(verbatim: model.id).font(.caption).foregroundStyle(.secondary)
          }
        }
      }
      Section {
        Link("models.dev", destination: URL(string: "https://models.dev/")!)
      } footer: {
        Text("Optional suggestions from the public models.dev catalog. Model IDs stay unchanged.")
      }
    }
    .navigationTitle("Model Suggestions")
    .searchable(text: $search, prompt: "Search Models")
    .task(id: provider) {
      guard let catalogID else {
        loading = false
        return
      }
      loading = true
      failed = false
      defer { loading = false }
      do {
        models = try await Self.load(catalogID)
      } catch { if !Task.isCancelled { failed = true } }
    }
  }
  @concurrent private static func load(_ provider: String) async throws -> [Model] {
    var request = URLRequest(url: URL(string: "https://models.dev/api.json")!)
    request.timeoutInterval = 10
    let session = URLSession(configuration: .ephemeral)
    defer { session.invalidateAndCancel() }
    let (bytes, response) = try await session.data(for: request)
    guard (response as? HTTPURLResponse)?.statusCode == 200, bytes.count <= 20 * 1024 * 1024,
      case .object(let catalog) = try JSONValue(data: bytes),
      case .object(let models) = catalog[provider]?["models"]
    else { throw APIError.invalidResponse }
    return models.values.compactMap { model in
      guard let id = model["id"]?.string, !id.isEmpty, let name = model["name"]?.string,
        model["status"]?.string != "deprecated",
        model["modalities"]?["input"]?.array?.contains(.string("text")) == true,
        model["modalities"]?["output"]?.array?.contains(.string("text")) == true
      else { return nil }
      return Model(id: id, name: name, release: model["release_date"]?.string ?? "")
    }.sorted { $0.release == $1.release ? $0.name < $1.name : $0.release > $1.release }
  }
}
