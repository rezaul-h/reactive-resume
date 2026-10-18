import ReactiveResumeKit
import SwiftUI

struct SearchView: View {
  @Environment(SessionModel.self) private var session
  @Environment(Router.self) private var router
  @State private var query = ""
  @State private var scope = Scope.all
  @State private var threads: [JSONValue] = []
  @State private var threadError: String?
  @State private var newDocument = false
  @State private var recent: [String] = []
  enum Scope: String, CaseIterable {
    case all = "All"
    case documents = "Documents"
    case applications = "Applications"
    case threads = "Threads"
    case actions = "Actions"
  }
  struct Result: Identifiable {
    let id: String
    let title: String
    let detail: String
    let symbol: String
    let scope: Scope
    let route: Route?
    let action: String?
    let updated: Date
  }
  private var all: [Result] {
    var rows = (session.library?.documents ?? []).map { document in
      Result(
        id: document.id, title: document.name,
        detail: document.tags.joined(separator: " ") + " " + document.meta,
        symbol: document.kind == .resume ? "doc.text" : "envelope", scope: .documents,
        route: .document(kind: document.kind, id: document.documentID, name: document.name),
        action: nil, updated: document.updatedAt)
    }
    rows += (session.applications?.applications ?? []).map { app in
      Result(
        id: "app:" + app.id, title: app.company + " · " + app.role,
        detail: app.tags.joined(separator: " ") + " " + app.stage.rawValue, symbol: "briefcase",
        scope: .applications, route: .application(id: app.id), action: nil,
        updated: app.date("updatedAt") ?? .distantPast)
    }
    rows += threads.compactMap { thread in
      guard let id = thread["id"]?.string else { return nil }
      return Result(
        id: "thread:" + id, title: thread["title"]?.string ?? "",
        detail: thread["scope"]?.string ?? "", symbol: "bubble.left.and.bubble.right",
        scope: .threads, route: .agentThread(id: id), action: nil,
        updated: ApplicationDates.parse(thread["updatedAt"]?.string ?? "") ?? .distantPast)
    }
    let actions: [(String, String, String, Route?, String?)] = [
      ("Documents", "Resumes Cover letters", "doc.text", nil, "documents"),
      ("New Resume", "New document Create Import PDF Word", "plus", nil, "new"),
      ("Import Resume…", "PDF Word JSON LinkedIn", "square.and.arrow.down", nil, "new"),
      ("Trash", "Deleted Restore", "trash", .trash, nil),
      ("ATS Checker", "Check a PDF Readability", "checkmark.seal", .atsChecker, nil),
      ("Templates", "Gallery Design", "square.grid.2x2", .templates, nil),
      ("Applications", "Jobs", "briefcase", nil, "applications"),
      ("Career", "Coach Knowledge Offers", "sparkles", nil, "career"),
      ("Settings", "Account", "gear", nil, "settings"),
      ("Profile", "Name Username", "person", .profile, nil),
      ("Preferences", "Theme Language Appearance", "slider.horizontal.3", .preferences, nil),
      ("AI Providers", "AI developer Models", "sparkles", .aiProviders, nil),
      ("API Keys", "Developer", "key", .apiKeys, nil),
      ("Account Data", "Export Delete", "archivebox", .accountData, nil),
      ("Web Access", "Integrations", "globe", .webAccess, nil),
      ("Connected Apps & MCP", "Developer Integrations", "link", .connectedApps, nil),
    ]
    rows += actions.map {
      Result(
        id: "action:" + $0.0, title: $0.0, detail: $0.1, symbol: $0.2, scope: .actions, route: $0.3,
        action: $0.4, updated: .distantPast)
    }
    return rows
  }
  private var results: [Result] {
    var ranked: [(row: Result, score: Int)] = []
    let empty = query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    for row in all {
      guard scope == .all || row.scope == scope else { continue }
      guard !empty || row.scope == .actions else { continue }
      if let score = SearchRank.score(query: query, title: row.title, keywords: row.detail) {
        ranked.append((row, score))
      }
    }
    ranked.sort { lhs, rhs in
      if lhs.score != rhs.score { return lhs.score > rhs.score }
      if lhs.row.updated != rhs.row.updated { return lhs.row.updated > rhs.row.updated }
      return lhs.row.title < rhs.row.title
    }
    return ranked.map { $0.row }
  }
  var body: some View {
    @Bindable var router = router
    List {
      if results.isEmpty { ContentUnavailableView.search(text: query) }
      ForEach(results) { row in
        Button {
          open(row)
        } label: {
          Label {
            VStack(alignment: .leading) {
              Text(row.title).foregroundStyle(Color.primary)
              Text(row.detail).font(.caption).foregroundStyle(.secondary)
            }
          } icon: {
            Image(systemName: row.symbol)
          }
        }
      }
      if let threadError {
        Section { Text(threadError).font(.footnote).foregroundStyle(.secondary) }
      }
    }
    .navigationTitle("Search")
    .searchable(
      text: $query, isPresented: $router.searchPresented,
      prompt: Text("Documents, applications, threads, actions")
    )
    .searchScopes($scope) { ForEach(Scope.allCases, id: \.self) { Text($0.rawValue).tag($0) } }
    .searchSuggestions {
      if query.isEmpty { ForEach(recent, id: \.self) { Text($0).searchCompletion($0) } }
    }
    .onSubmit(of: .search) { remember() }
    .task(id: session.state.publicAccountScope) { await refresh() }
    .refreshable { await refresh() }
    .sheet(isPresented: $newDocument) {
      if let library = session.library {
        NewDocumentSheet(library: library) { router.search.append($0) }
      }
    }
  }
  private func refresh() async {
    threads = []
    await session.applications?.start()
    guard !Task.isCancelled, let scope = session.state.publicAccountScope,
      let api = session.drafts?.api
    else { return }
    let cached = await SearchThreadIndex.shared.cached(scope: scope)
    guard !Task.isCancelled, scope == session.state.publicAccountScope else { return }
    threads = cached
    do {
      let updated = try await SearchThreadIndex.shared.refresh(api: api, scope: scope)
      guard !Task.isCancelled, scope == session.state.publicAccountScope else { return }
      threads = updated
      threadError = nil
    } catch {
      if !Task.isCancelled {
        threadError = String(localized: "Threads couldn't refresh. Showing cached titles.")
      }
    }
  }
  private func remember() {
    let value = query.trimmingCharacters(in: .whitespacesAndNewlines)
    if !value.isEmpty { recent = Array(([value] + recent.filter { $0 != value }).prefix(6)) }
  }
  private func open(_ result: Result) {
    remember()
    router.searchPresented = false
    if let route = result.route {
      router.search.append(route)
      return
    }
    switch result.action {
    case "new": newDocument = true
    case "documents": router.tab = .documents
    case "applications": router.tab = .applications
    case "career": router.tab = .career
    case "settings": router.tab = .settings
    default: break
    }
  }
}

/// Coordinator replaces this destination with W5's AgentThreadDestination at merge. Exact ID only.
struct SearchThreadDestination: View {
  let id: String
  @Environment(SessionModel.self) private var session
  @State private var value: JSONValue?
  @State private var error: String?
  var body: some View {
    Group {
      if let value {
        List {
          ForEach(Array((value["messages"]?.array ?? []).enumerated()), id: \.offset) {
            _, message in
            VStack(alignment: .leading) {
              Text(message["role"]?.string ?? "").font(.caption).foregroundStyle(.secondary)
              Text(
                (message["parts"]?.array ?? []).filter { $0["type"]?.string == "text" }.compactMap {
                  $0["text"]?.string
                }.joined(separator: "\n"))
            }
          }
        }
      } else if let error {
        ContentUnavailableView(
          "Couldn't Open Conversation", systemImage: "bubble.left", description: Text(error))
      } else {
        ProgressView()
      }
    }
    .navigationTitle(
      value?[path: ["thread", "title"]]?.string ?? String(localized: "Conversation")
    )
    .task(id: id) {
      do {
        value = try await session.drafts?.api.json(
          "GET",
          "/agent/threads/"
            + (id.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? ""))
      } catch { self.error = APIError(error).message }
    }
  }
}
