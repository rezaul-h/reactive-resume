import Charts
import ReactiveResumeKit
import SwiftUI

struct ApplicationCalendarView: View {
  let applications: [ApplicationRecord]
  let open: (String) -> Void
  @State private var day = Date.now
  var body: some View {
    List {
      DatePicker("Date", selection: $day, displayedComponents: .date).datePickerStyle(.graphical)
      let events = ApplicationEvent.events(applications)
      Section("Selected Day") {
        let selected = events.filter { Calendar.current.isDate($0.start, inSameDayAs: day) }
        if selected.isEmpty { Text("No interviews or follow-ups").foregroundStyle(.secondary) }
        ForEach(selected) { event in eventRow(event) }
      }
      Section("Upcoming") { ForEach(events.filter { $0.end >= .now }.prefix(30)) { eventRow($0) } }
    }
  }
  private func eventRow(_ event: ApplicationEvent) -> some View {
    Button {
      open(event.applicationID)
    } label: {
      VStack(alignment: .leading) {
        Text(event.title)
        Text(event.start, format: .dateTime.month().day().hour().minute()).foregroundStyle(
          .secondary)
        if !event.location.isEmpty { Text(event.location).font(.caption) }
      }
    }.buttonStyle(.plain)
  }
}
struct ApplicationInsightsView: View {
  let applications: [ApplicationRecord]
  @Environment(SessionModel.self) private var session
  @State private var image: Image?
  private var sent: [ApplicationRecord] { applications.filter { $0.furthestStage >= 1 } }
  private var replies: [ApplicationRecord] { sent.filter { $0.replyAt != nil } }
  private var median: String {
    let days = replies.compactMap { app in
      app.replyAt.map { ($0.timeIntervalSince(app.sentAt) / 86400).rounded() }
    }.sorted()
    guard !days.isEmpty else { return "—" }
    let middle = days.count / 2
    return String(
      format: "%.1f days",
      days.count % 2 == 1 ? days[middle] : (days[middle - 1] + days[middle]) / 2)
  }
  var body: some View {
    List {
      Section("Outcomes") {
        LabeledContent("Sent", value: "\(sent.count)")
        LabeledContent(
          "Reply Rate",
          value: sent.isEmpty
            ? "—" : "\(Int((Double(replies.count) / Double(sent.count) * 100).rounded()))%")
        LabeledContent("Median Reply Time", value: median)
      }
      Section("Furthest Stage Reached") { pipeline.frame(minHeight: 240) }
      Section("Active Stages") {
        Chart(ApplicationStage.pipeline) { stage in
          BarMark(
            x: .value("Count", applications.filter { $0.stage == stage }.count),
            y: .value("Stage", stage.title))
        }.frame(minHeight: 220)
      }
      Section("Resume Comparison") {
        comparison(tailored: true)
        comparison(tailored: false)
      }
      Section("Sent in Last Eight Weeks") {
        Chart(0..<8, id: \.self) { index in
          let start = weekStart(index)
          let count = sent.filter { $0.sentAt >= start && $0.sentAt < weekStart(index + 1) }.count
          BarMark(x: .value("Week", start, unit: .weekOfYear), y: .value("Sent", count))
        }.frame(minHeight: 200)
      }
      Section("Sources") {
        let sources = Array(
          Set(applications.map { $0.text("source").isEmpty ? "Unspecified" : $0.text("source") })
        ).sorted()
        Chart(sources, id: \.self) { source in
          BarMark(
            x: .value(
              "Count",
              applications.filter {
                ($0.text("source").isEmpty ? "Unspecified" : $0.text("source")) == source
              }.count), y: .value("Source", source))
        }.frame(minHeight: CGFloat(max(120, sources.count * 36)))
      }
      Section {
        Button("Create Pipeline Image", systemImage: "photo") {
          let renderer = ImageRenderer(
            content: VStack(alignment: .leading) {
              Text("Application Pipeline").font(.title)
              pipeline.frame(height: 320)
              Text("\(sent.count) sent · \(replies.count) replies").font(.headline)
            }.padding(32).frame(width: 700).background(.background))
          renderer.scale = 2
          if let uiImage = renderer.uiImage { image = Image(uiImage: uiImage) }
        }
        if let image {
          ShareLink(item: image, preview: SharePreview("Application Pipeline", image: image))
        }
      }
    }
  }
  private var pipeline: some View {
    Chart(Array(ApplicationStage.pipeline.dropFirst())) { stage in
      let index = ApplicationStage.pipeline.firstIndex(of: stage) ?? 0
      BarMark(
        x: .value("Reached", applications.filter { $0.furthestStage >= index }.count),
        y: .value("Stage", stage.title))
    }.accessibilityLabel("Application stages reached, including closed applications")
  }
  private func comparison(tailored: Bool) -> some View {
    let documents = session.library?.documents ?? []
    let group = sent.filter { app in
      guard !app.text("resumeId").isEmpty else { return false }
      return documents.contains {
        $0.documentID == app.text("resumeId") && $0.application?.id == app.id
      } == tailored
    }
    return LabeledContent(
      tailored ? "Tailored Resume" : "Base Resume",
      value: "\(group.filter { $0.replyAt != nil }.count) replies / \(group.count) sent")
  }
  private func weekStart(_ index: Int) -> Date {
    var calendar = Calendar.current
    calendar.firstWeekday = 1
    let start = calendar.dateInterval(of: .weekOfYear, for: .now)?.start ?? .now
    return calendar.date(byAdding: .weekOfYear, value: index - 7, to: start) ?? start
  }
}
