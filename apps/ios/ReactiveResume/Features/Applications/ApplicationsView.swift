import Charts
import ReactiveResumeKit
import SwiftUI
import UniformTypeIdentifiers

struct ApplicationsView: View {
  @Environment(SessionModel.self) private var session
  var body: some View {
    Group {
      if let store = session.applications {
        ApplicationsRoot(store: store).id(store.scope)
      } else {
        ContentUnavailableView(
          "Applications Unavailable", systemImage: "briefcase",
          description: Text("Sign in to track applications."))
      }
    }
  }
}

private struct ApplicationsRoot: View {
  let store: ApplicationsStore
  @Environment(\.horizontalSizeClass) private var sizeClass
  @State private var selected: String?
  @State private var query = ""
  @State private var mode = "List"
  @State private var stage = ApplicationStage.saved
  @State private var stageFilter = "all"
  @State private var showClosed = false
  @State private var tags: Set<String> = []
  @State private var sort = "updatedAt"
  @State private var selection: Set<String> = []
  @State private var selecting = false
  @State private var newApplication = false
  @State private var importFile = false
  @State private var csv: ApplicationCSVInput?
  @State private var export = false
  @State private var deleteConfirmation = false
  @State private var bulkTags = false
  @State private var tagText = ""
  @State private var localError: String?
  @State private var closeTarget: String?

  private var filtered: [ApplicationRecord] {
    store.applications.filter { app in
      (showClosed || app.stage != .closed)
        && (stageFilter == "all" || app.stage.rawValue == stageFilter)
        && tags.isSubset(of: Set(app.tags))
        && (query.isEmpty
          || ([app.company, app.role, app.text("location")] + app.tags
            + (app.data["contacts"]?.array?.map { $0["name"]?.string ?? "" } ?? []))
            .joined(separator: " ").localizedCaseInsensitiveContains(query))
    }.sorted { a, b in
      switch sort {
      case "company": return a.company.localizedStandardCompare(b.company) == .orderedAscending
      case "next":
        return (a.nextStep().date ?? .distantFuture) < (b.nextStep().date ?? .distantFuture)
      default: return (a.date(sort) ?? .distantPast) > (b.date(sort) ?? .distantPast)
      }
    }
  }
  var body: some View {
    Group {
      if sizeClass == .regular {
        NavigationSplitView {
          content
        } detail: {
          if let selected, store.applications.contains(where: { $0.id == selected }) {
            ApplicationDetailView(store: store, id: selected)
          } else {
            ContentUnavailableView("Select an Application", systemImage: "briefcase")
          }
        }
      } else {
        content.navigationDestination(item: $selected) { id in
          ApplicationDetailView(store: store, id: id)
        }
      }
    }
    .task { await store.start() }
    .sheet(isPresented: $newApplication) {
      ApplicationEditor(store: store, application: nil) { selected = $0 }
    }
    .sheet(item: $csv) { ApplicationCSVReview(store: store, input: $0) }
    .sheet(isPresented: $export) {
      ApplicationExportView(all: store.applications, filtered: filtered)
    }
    .fileImporter(isPresented: $importFile, allowedContentTypes: [.commaSeparatedText, .plainText])
    { result in
      Task {
        do {
          let url = try result.get()
          let data = try await ApplicationIO.read(url, maximum: 5 * 1024 * 1024)
          guard let text = String(data: data, encoding: .utf8) else {
            throw APIError.invalidResponse
          }
          csv = ApplicationCSVInput(table: await Task.detached { ApplicationCSV.parse(text) }.value)
        } catch { localError = APIError(error).message }
      }
    }
    .confirmationDialog(
      "Close Application",
      isPresented: Binding(get: { closeTarget != nil }, set: { if !$0 { closeTarget = nil } }),
      titleVisibility: .visible
    ) {
      ForEach(ApplicationStage.closedReasons, id: \.self) { reason in
        Button(reason.replacingOccurrences(of: "-", with: " ").capitalized) {
          if let id = closeTarget { move(id: id, stage: .closed, reason: reason) }
          closeTarget = nil
        }
      }
    }
    .confirmationDialog(
      "Permanently delete \(selection.count) applications?", isPresented: $deleteConfirmation,
      titleVisibility: .visible
    ) {
      Button("Delete Permanently", role: .destructive) {
        Task {
          if await store.perform({ try await store.api.delete(ids: Array(selection)) }) {
            selection = []
            selecting = false
          }
        }
      }
    } message: {
      Text(
        "Timeline, interviews and linked application data will be deleted. This cannot be undone.")
    }
    .alert("Add Tags", isPresented: $bulkTags) {
      TextField("Comma-separated tags", text: $tagText)
      Button("Add") {
        bulk(value: ["addTags": .array(ApplicationIO.tags(tagText).map(JSONValue.string))])
      }
      Button("Cancel", role: .cancel) {}
    }
  }
  private var content: some View {
    VStack(spacing: 0) {
      Picker("View", selection: $mode) {
        ForEach(["List", "Board", "Calendar", "Insights"], id: \.self) { Text($0) }
      }
      .accessiblePickerStyle().padding(.horizontal)
      if let message = localError ?? store.error?.message {
        HStack {
          Label(
            message,
            systemImage: store.error?.isOffline == true ? "wifi.slash" : "exclamationmark.triangle")
          Button("Retry") {
            Task {
              localError = nil
              await store.refresh()
            }
          }
        }
        .font(.footnote).padding()
      }
      if store.loading && store.applications.isEmpty {
        ProgressView().frame(maxHeight: .infinity)
      } else if store.applications.isEmpty, let error = store.error {
        ContentUnavailableView {
          Label("Couldn’t Load Applications", systemImage: "exclamationmark.triangle")
        } description: {
          Text(error.message)
        } actions: {
          Button("Try Again") { Task { await store.refresh() } }
        }
      } else if store.applications.isEmpty {
        ContentUnavailableView {
          Label("No Applications Yet", systemImage: "briefcase")
        } description: {
          Text("Track jobs from saved to offer.")
        } actions: {
          Button("New Application") { newApplication = true }
          Button("Import CSV") { importFile = true }
        }
      } else if filtered.isEmpty {
        ContentUnavailableView.search(text: query)
      } else {
        switch mode {
        case "Board": board
        case "Calendar": ApplicationCalendarView(applications: filtered) { selected = $0 }
        case "Insights": ApplicationInsightsView(applications: filtered)
        default: groupedList
        }
      }
    }
    .navigationTitle("Applications")
    .navigationSubtitle(
      store.error?.isOffline == true ? "Offline" : "\(filtered.count) applications"
    )
    .searchable(
      text: $query, placement: .navigationBarDrawer(displayMode: .always),
      prompt: "Company, role, location, contacts, tags"
    )
    .refreshable { await store.refresh() }
    .toolbar {
      ToolbarItem(placement: .primaryAction) {
        Button("New", systemImage: "plus") { newApplication = true }.keyboardShortcut("n")
      }
      ToolbarItem { filters }
      ToolbarItem {
        Menu("More", systemImage: "ellipsis") {
          Button(selecting ? "Done Selecting" : "Select Applications") {
            selecting.toggle()
            selection = []
          }
          if selecting {
            Button("Select All (up to 200)") { selection = Set(filtered.prefix(200).map(\.id)) }
          }
          Button("Import CSV", systemImage: "square.and.arrow.down") { importFile = true }
          Button("Export CSV / Calendar", systemImage: "square.and.arrow.up") { export = true }
            .keyboardShortcut("e")
        }
      }
      if selecting {
        ToolbarItemGroup(placement: .bottomBar) {
          Group {
            Text("\(selection.count) selected")
            Menu("Stage") {
              stageActions { stage, reason in
                bulk(value: [
                  "status": .string(stage.rawValue),
                  "closedReason": reason.map(JSONValue.string) ?? .null,
                ])
              }
            }
            Button("Tags") {
              tagText = ""
              bulkTags = true
            }
            Button("Delete", role: .destructive) { deleteConfirmation = true }
          }.disabled(selection.isEmpty || store.busy)
        }
      }
    }
  }
  private var filters: some View {
    Menu("Filter and Sort", systemImage: "line.3.horizontal.decrease") {
      Picker("Stage", selection: $stageFilter) {
        Text("All Stages").tag("all")
        ForEach(ApplicationStage.allCases) { Text($0.title).tag($0.rawValue) }
      }
      Toggle("Show Closed", isOn: $showClosed)
      Picker("Sort", selection: $sort) {
        Text("Last Updated").tag("updatedAt")
        Text("Created").tag("createdAt")
        Text("Company").tag("company")
        Text("Next Step").tag("next")
      }
      Menu("Tags") {
        ForEach(Array(Set(store.applications.flatMap(\.tags))).sorted(), id: \.self) { tag in
          Toggle(
            tag,
            isOn: Binding(
              get: { tags.contains(tag) },
              set: { if $0 { tags.insert(tag) } else { tags.remove(tag) } }))
        }
      }
      Button("Reset Filters") {
        query = ""
        tags = []
        stageFilter = "all"
        showClosed = false
      }
    }
  }
  private var groupedList: some View {
    List {
      ForEach(ApplicationStage.listOrder) { stage in
        let rows = filtered.filter { $0.stage == stage }
        if !rows.isEmpty { Section(stage.title) { ForEach(rows) { row($0) } } }
      }
    }
  }
  private var board: some View {
    Group {
      if sizeClass == .regular {
        ScrollView(.horizontal) {
          HStack(alignment: .top, spacing: 16) {
            ForEach(ApplicationStage.allCases.filter { showClosed || $0 != .closed }) { column in
              VStack(alignment: .leading) {
                Text(column.title).font(.headline)
                ForEach(filtered.filter { $0.stage == column }) { app in
                  row(app).padding().background(.background.secondary, in: .rect(cornerRadius: 12))
                    .draggable(app.id)
                }
                Spacer(minLength: 40)
              }
              .frame(width: 280).padding()
              .dropDestination(for: String.self) { ids, _ in
                guard let id = ids.first, store.applications.contains(where: { $0.id == id }) else {
                  return false
                }
                if column == .closed {
                  closeTarget = id
                } else {
                  move(id: id, stage: column, reason: nil)
                }
                return true
              }
            }
          }.padding()
        }
      } else {
        VStack {
          ScrollView(.horizontal) {
            Picker("Board Stage", selection: $stage) {
              ForEach(ApplicationStage.allCases) { Text($0.title).tag($0) }
            }.accessiblePickerStyle().fixedSize(horizontal: true, vertical: false).padding(
              .horizontal)
          }
          List { ForEach(filtered.filter { $0.stage == stage }) { row($0) } }
        }
      }
    }
  }
  private func row(_ app: ApplicationRecord) -> some View {
    Button {
      if selecting {
        if selection.contains(app.id) {
          selection.remove(app.id)
        } else if selection.count < 200 {
          selection.insert(app.id)
        }
      } else {
        selected = app.id
      }
    } label: {
      HStack {
        if selecting {
          Image(systemName: selection.contains(app.id) ? "checkmark.circle.fill" : "circle")
            .accessibilityLabel(selection.contains(app.id) ? "Selected" : "Not selected")
        }
        VStack(alignment: .leading, spacing: 4) {
          Text(app.role).font(.headline)
          Text(app.company).foregroundStyle(.secondary)
          Text(app.nextStep().title).font(.subheadline)
          if let date = app.nextStep().date {
            Text(date, style: .date).font(.caption).monospacedDigit()
          }
          if !app.tags.isEmpty {
            Text(app.tags.joined(separator: " · ")).font(.caption).foregroundStyle(.secondary)
          }
        }
        Spacer()
      }.contentShape(.rect)
    }
    .buttonStyle(.plain)
    .accessibilityElement(children: .combine)
    .accessibilityActions {
      // Swipe actions already appear here: the next stage and Close.
      ForEach(ApplicationStage.pipeline.filter { $0 != app.stage && $0 != app.stage.next }) { stage in
        Button(stage.title) { move(id: app.id, stage: stage, reason: nil) }
      }
      Button("Select") {
        selecting = true
        selection = [app.id]
      }
    }
    .contextMenu {
      Menu("Move to Stage") {
        stageActions { stage, reason in move(id: app.id, stage: stage, reason: reason) }
      }
      Button("Select") {
        selecting = true
        selection = [app.id]
      }
    }
    .swipeActions(edge: .trailing) {
      if app.stage != .closed { Button("Close") { closeTarget = app.id } }
    }
    .swipeActions(edge: .leading) {
      if let next = app.stage.next {
        Button("\(next.title)") { move(id: app.id, stage: next, reason: nil) }
      }
    }
  }
  private func move(id: String, stage: ApplicationStage, reason: String?) {
    Task {
      await store.perform {
        _ = try await store.api.update(
          id: id,
          value: .object([
            "status": .string(stage.rawValue),
            "closedReason": reason.map(JSONValue.string) ?? .null,
          ]))
      }
    }
  }
  private func bulk(value: [String: JSONValue]) {
    var value = value
    value["ids"] = .array(selection.map(JSONValue.string))
    let payload = JSONValue.object(value)
    Task {
      if await store.perform({ try await store.api.bulk(payload) }) {
        selection = []
        selecting = false
      }
    }
  }
}

@ViewBuilder func stageActions(action: @escaping (ApplicationStage, String?) -> Void) -> some View {
  ForEach(ApplicationStage.pipeline) { stage in Button(stage.title) { action(stage, nil) } }
  Menu("Close Application") {
    ForEach(ApplicationStage.closedReasons, id: \.self) { reason in
      Button(reason.replacingOccurrences(of: "-", with: " ").capitalized) {
        action(.closed, reason)
      }
    }
  }
}
