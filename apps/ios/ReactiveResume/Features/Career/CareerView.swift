import ReactiveResumeKit
import SwiftUI

struct CareerView: View {
  @Environment(SessionModel.self) private var session
  @State private var tab = "Today"
  var body: some View {
    VStack(spacing: 0) {
      Picker("Career", selection: $tab) {
        ForEach(["Today", "Coach", "Knowledge", "Offers", "Agent"], id: \.self) { Text($0) }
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
  @Environment(SessionModel.self) private var session
  @State private var notifications: [JSONValue] = []
  @State private var opportunities: [JSONValue] = []
  @State private var schedules: [JSONValue] = []
  @State private var editing: CareerScheduleInput?
  @State private var error: String?
  @State private var loading = true
  var body: some View {
    List {
      if loading { ProgressView() }
      if let error {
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
        if notifications.isEmpty { Text("You're up to date.").foregroundStyle(.secondary) }
        ForEach(Array(notifications.enumerated()), id: \.offset) { _, notice in
          VStack(alignment: .leading) {
            AIResultView(value: notice["notice"] ?? notice)
            if notice["readAt"] == .null {
              Button("Mark Read") {
                mutate(
                  "POST",
                  "/career/notifications/\(DocumentAPI.component(notice["id"]?.string ?? ""))/read")
              }
            }
            AIReportButton(
              source: "career",
              content: String(data: (try? notice.data()) ?? Data(), encoding: .utf8)
                ?? "Career notice")
          }
        }
      }
      Section("New Roles") {
        if opportunities.isEmpty {
          Text("No new roles yet. Add an opportunity discovery schedule.").foregroundStyle(
            .secondary)
        }
        ForEach(Array(opportunities.enumerated()), id: \.offset) { _, role in
          VStack(alignment: .leading) {
            Text(role["title"]?.string ?? role["role"]?.string ?? "Opportunity").font(.headline)
            AIResultView(value: role["data"] ?? role)
            HStack {
              Button("Track") {
                mutate(
                  "POST",
                  "/career/opportunities/\(DocumentAPI.component(role["id"]?.string ?? ""))/track")
              }
              Button("Dismiss", role: .destructive) {
                mutate(
                  "DELETE",
                  "/career/opportunities/" + DocumentAPI.component(role["id"]?.string ?? ""))
              }
            }
          }
        }
      }
      Section("Schedules") {
        ForEach(Array(schedules.enumerated()), id: \.offset) { _, schedule in
          Button {
            editing = .init(value: schedule)
          } label: {
            VStack(alignment: .leading) {
              Text(schedule["kind"]?.string?.capitalized ?? "Schedule")
              Text(schedule["enabled"]?.bool == true ? "On" : "Off").font(.caption)
              Text(schedule["nextRunAt"]?.string ?? "").font(.footnote)
            }
          }
        }
        Button("Add Schedule", systemImage: "plus") { editing = .init(value: nil) }
      }
    }
    .task {
      await session.applications?.start()
      await load()
    }.refreshable { await load() }
    .sheet(item: $editing) { input in CareerScheduleSheet(existing: input.value) { await load() } }
  }
  private func load() async {
    guard let api = session.aiAPI else {
      loading = false
      return
    }
    defer { loading = false }
    do {
      async let notices = api.json("GET", "/career/notifications")
      async let roles = api.json("GET", "/career/opportunities")
      async let plans = api.json("GET", "/career/schedules")
      (notifications, opportunities, schedules) = try await (
        notices.array ?? [], roles.array ?? [], plans.array ?? []
      )
      error = nil
    } catch { self.error = AIErrorText.describe(error) }
  }
  private func mutate(_ method: String, _ path: String) {
    Task {
      do {
        _ = try await session.aiAPI?.json(method, path)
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
