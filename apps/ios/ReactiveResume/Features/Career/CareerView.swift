import ReactiveResumeKit
import SwiftUI

struct CareerView: View {
  @Environment(SessionModel.self) private var session
  @State private var tab = "Today"
  var body: some View {
    VStack(spacing: 0) {
      Picker("Career", selection: $tab) {
        ForEach(["Today", "Coach", "Knowledge", "Offers", "Agent"], id: \.self) {
          Text(LocalizedStringKey($0))
        }
      }.pickerStyle(.menu).padding(.horizontal)
      switch tab {
      case "Coach": AgentThreadsView()
      case "Agent": AgentThreadsView(allScopes: true)
      case "Knowledge": CareerKnowledgeView()
      case "Offers": CareerOffersView()
      default: CareerTodayView()
      }
    }.navigationTitle("Career").id(session.accountScope)
  }
}

struct CareerTodayView: View {
  @Environment(\.accessibilityReduceMotion) private var reduceMotion
  @Environment(SessionModel.self) private var session
  @State private var notifications: [JSONValue] = []
  @State private var opportunities: [JSONValue] = []
  @State private var schedules: [JSONValue] = []
  @State private var editing: CareerScheduleInput?
  @State private var error: String?
  @State private var loading = true
  @State private var showRead = false
  @State private var reviewing: CareerScheduleInput?
  @State private var deferred = CareerDeferredActions()
  var body: some View {
    ScrollViewReader { scroll in
      List {
        CareerUndoRows(actions: deferred)
        if loading { ProgressView() }
        if let error = error ?? deferred.failure.map(AIErrorText.describe) {
          Text(error).foregroundStyle(.red)
          Button("Try Again") { Task { await load() } }
          AIProviderLink()
        }
        Section {
          NavigationLink {
            CareerSpokenPracticeEntry()
          } label: {
            Label("Practise a Spoken Answer", systemImage: "mic")
          }
        }
        Section("Coming Up") {
          ForEach(
            session.applications?.applications.filter {
              $0.stage != .closed && $0.nextStep().date != nil
            } ?? []
          ) { app in
            if let store = session.applications {
              NavigationLink {
                ApplicationDetailView(store: store, id: app.id)
              } label: {
                VStack(alignment: .leading) {
                  Text(app.company + " · " + app.role)
                  Text(app.nextStep().title).font(.footnote)
                }
              }
            }
          }
        }
        Section("Needs You") {
          if notifications.isEmpty {
            Text("You're up to date.").foregroundStyle(.secondary)
          }
          Toggle("Show Read Notifications", isOn: $showRead)
          ForEach(notifications.filter { $0["readAt"]?.string == nil }, id: \.self) { notice in
            notification(notice, scroll: scroll)
          }
          if showRead {
            Section("Read Notifications") {
              ForEach(notifications.filter { $0["readAt"]?.string != nil }, id: \.self) { notice in
                notification(notice, scroll: scroll)
              }
            }
          }
        }
        Section("New Roles") {
          if opportunities.isEmpty {
            Text("No new roles yet. Add an opportunity discovery schedule.")
              .foregroundStyle(
                .secondary)
          }
          ForEach(
            Array(
              opportunities.filter { deferred.pending[$0["id"]?.string ?? ""] == nil }.enumerated()),
            id: \.offset
          ) { _, role in
            VStack(alignment: .leading) {
              Text(
                role["title"]?.string ?? role["role"]?.string
                  ?? "Opportunity"
              ).font(.headline)
              Text(
                [role["company"]?.string, role["location"]?.string].compactMap { $0 }.joined(
                  separator: " · "))
              Text(role["snippet"]?.string ?? "")
              Button("Review Role") { reviewing = .init(value: role) }
              if let url = role["url"]?.string.flatMap(URL.init(string:)),
                ["https", "http"].contains(url.scheme ?? "")
              {
                Link("Read Posting", destination: url)
              }
              HStack {
                Button("Track") {
                  deferRole(role, track: true)
                }
                Button("Dismiss", role: .destructive) {
                  deferRole(role, track: false)
                }
              }
            }
          }
        }
        .id("roles")
        Section("Schedules") {
          ForEach(Array(schedules.enumerated()), id: \.offset) { _, schedule in
            Button {
              editing = .init(value: schedule)
            } label: {
              VStack(alignment: .leading) {
                Text(
                  schedule["kind"]?.string?.capitalized
                    ?? "Schedule")
                Text(schedule["enabled"]?.bool == true ? "On" : "Off")
                  .font(.caption)
                Text(schedule["nextRunAt"]?.string ?? "").font(
                  .footnote)
              }
            }
          }
          Button("Add Schedule", systemImage: "plus") { editing = .init(value: nil) }
        }
        .id("schedules")
      }
    }
    .task {
      await session.applications?.start()
      await load()
    }.refreshable { await load() }
    .sheet(item: $reviewing) { input in
      NavigationStack {
        List {
          if let role = input.value {
            LabeledContent("Company", value: role["company"]?.string ?? "Unknown")
            LabeledContent("Role", value: role["role"]?.string ?? "Unknown")
            LabeledContent("Location", value: role["location"]?.string ?? "Unknown")
            Text(role["snippet"]?.string ?? "")
            ForEach(role["matches"]?.array?.compactMap(\.string) ?? [], id: \.self) { Text($0) }
            ForEach(role["unknowns"]?.array?.compactMap(\.string) ?? [], id: \.self) {
              Text("Unknown: \($0)")
            }
            if let url = role["url"]?.string.flatMap(URL.init(string:)),
              ["https", "http"].contains(url.scheme ?? "")
            {
              Link("Read Posting", destination: url)
            }
            Button("Track") {
              deferRole(role, track: true)
              reviewing = nil
            }
            Button("Dismiss", role: .destructive) {
              deferRole(role, track: false)
              reviewing = nil
            }
          }
        }.navigationTitle("Review Role").toolbar {
          ToolbarItem(placement: .cancellationAction) { Button("Close") { reviewing = nil } }
        }
      }
    }
    .onChange(of: session.accountScope) { _, _ in deferred.cancelPending() }
    .sheet(item: $editing) { input in CareerScheduleSheet(existing: input.value) { await load() } }
  }
  @ViewBuilder private func notification(_ notice: JSONValue, scroll: ScrollViewProxy) -> some View
  {
    VStack(alignment: .leading) {
      Text(verbatim: notice["title"]?.string ?? "").font(.headline)
      Text(verbatim: notice["body"]?.string ?? "")
      switch CareerNoticeDestination.resolve(notice) {
      case .opportunities:
        Button("Review Roles") {
          withAnimation(reduceMotion ? nil : .default) {
            scroll.scrollTo("roles", anchor: .top)
          }
        }
      case .application(let id, let tab):
        if let store = session.applications {
          NavigationLink("Open Application") {
            ApplicationDetailView(
              store: store, id: id,
              initialTab: tab)
          }
        }
      case .schedule(let id):
        Button("Review Schedule") {
          if let schedule = schedules.first(where: {
            $0["id"]?.string == id
          }) {
            editing = .init(value: schedule)
          } else {
            error = String(
              localized:
                "This schedule is unavailable. Refresh and try again."
            )
          }
        }
      case .today:
        Button("Review Schedules") {
          withAnimation(reduceMotion ? nil : .default) {
            scroll.scrollTo(
              "schedules", anchor: .top)
          }
        }
      case nil: EmptyView()
      }
      if notice["readAt"]?.string == nil {
        Button("Mark Read") {
          mutate(
            "POST",
            "/career/notifications/\(DocumentAPI.component(notice["id"]?.string ?? ""))/read"
          )
        }
      }
      AIReportButton(
        source: "career",
        content: String(
          data: (try? notice.data()) ?? Data(),
          encoding: .utf8)
          ?? "Career notice")
    }
  }
  private func deferRole(_ role: JSONValue, track: Bool) {
    guard let api = session.aiAPI, let id = role["id"]?.string, !id.isEmpty else { return }
    let scope = session.accountScope
    let cache = session.careerCache
    deferred.schedule(id: id, label: track ? "Role Tracked" : "Role Dismissed") {
      guard session.accountScope == scope else { return }
      _ = try await api.json(
        track ? "POST" : "DELETE",
        "/career/opportunities/" + DocumentAPI.component(id) + (track ? "/track" : ""))
      opportunities.removeAll { $0["id"]?.string == id }
      guard session.accountScope == scope else { return }
      try? await cache?.remove("today")
      await load()
      guard session.accountScope == scope else { return }
      await session.applications?.refresh()
    }
  }
  private func load() async {
    guard let api = session.aiAPI else {
      loading = false
      return
    }
    let cache = session.careerCache
    if loading, let snapshot = await cache?.read("today") {
      notifications = snapshot["notifications"]?.array ?? []
      opportunities = snapshot["opportunities"]?.array ?? []
      schedules = snapshot["schedules"]?.array ?? []
      loading = false
    }
    defer { loading = false }
    do {
      async let notices = api.json("GET", "/career/notifications")
      async let roles = api.json("GET", "/career/opportunities")
      async let plans = api.json("GET", "/career/schedules")
      (notifications, opportunities, schedules) = try await (
        notices.array ?? [], roles.array ?? [], plans.array ?? []
      )
      try? await cache?.write(
        .object([
          "notifications": .array(notifications), "opportunities": .array(opportunities),
          "schedules": .array(schedules),
        ]), key: "today")
      error = nil
    } catch { self.error = AIErrorText.describe(error) }
  }
  private func mutate(_ method: String, _ path: String) {
    guard let api = session.aiAPI else { return }
    let scope = session.accountScope
    Task {
      do {
        guard session.accountScope == scope else { return }
        _ = try await api.json(method, path)
        guard session.accountScope == scope else { return }
        await load()
        await session.applications?.refresh()
      } catch { self.error = AIErrorText.describe(error) }
    }
  }
}
struct CareerScheduleInput: Identifiable {
  let id = UUID()
  let value: JSONValue?
}
