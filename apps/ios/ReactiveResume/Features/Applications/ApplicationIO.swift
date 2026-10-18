import Foundation
import ReactiveResumeKit
import SwiftUI
import UniformTypeIdentifiers

actor ApplicationIO {
  static func read(_ url: URL, maximum: Int) async throws -> Data {
    let access = url.startAccessingSecurityScopedResource()
    defer { if access { url.stopAccessingSecurityScopedResource() } }
    let handle = try FileHandle(forReadingFrom: url)
    defer { try? handle.close() }
    let data = try handle.read(upToCount: maximum + 1) ?? Data()
    guard data.count <= maximum else { throw APIError.response(status: 413, body: Data()) }
    return data
  }
  nonisolated static func tags(_ text: String) -> [String] {
    Array(
      Set(
        text.components(separatedBy: ",").map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
          .filter { !$0.isEmpty })
    ).sorted()
  }
}
struct ApplicationExportDocument: FileDocument {
  static var readableContentTypes: [UTType] { [.data] }
  var data: Data
  init(data: Data) { self.data = data }
  init(configuration: ReadConfiguration) throws {
    data = configuration.file.regularFileContents ?? Data()
  }
  func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
    FileWrapper(regularFileWithContents: data)
  }
}
struct ApplicationCSVInput: Identifiable {
  let id = UUID()
  let table: [[String]]
}
struct ApplicationCSVReview: View {
  let store: ApplicationsStore
  let input: ApplicationCSVInput
  @Environment(\.dismiss) private var dismiss
  @State private var mapping: [String]
  @State private var completed: Int?
  @State private var uncertain = false
  @State private var exportError: String?
  @State private var exporting = false
  init(store: ApplicationsStore, input: ApplicationCSVInput) {
    self.store = store
    self.input = input
    _mapping = State(initialValue: ApplicationCSV.autoMap(input.table.first ?? []))
  }
  @State private var review = ApplicationCSV.map([])
  @State private var reviewedMapping: [String] = []
  var body: some View {
    NavigationStack {
      Form {
        if let completed { Section { Text("Imported \(completed) applications") } }
        Section("Match Columns") {
          ForEach(Array((input.table.first ?? []).enumerated()), id: \.offset) { index, header in
            Picker(header, selection: $mapping[index]) {
              Text("Skip Column").tag("")
              ForEach(ApplicationCSV.fields, id: \.self) { Text($0).tag($0) }
            }
          }
        }
        Section("Review") {
          Text(
            "\(review.rows.count) ready · \(review.skippedRows.count) missing company or role · \(review.contactsSkipped) contacts skipped"
          )
          Text(
            "Imports add new applications. Stage history, interviews and exported contact summaries are not restored."
          ).font(.footnote)
          if review.rows.count > 500 {
            Text("Maximum 500 applications per import.").foregroundStyle(.red)
          }
          ForEach(review.invalid, id: \.self) { Text($0).foregroundStyle(.red) }
          ForEach(Array(review.rows.prefix(10).enumerated()), id: \.offset) { _, row in
            LabeledContent(row["company"]?.string ?? "", value: row["role"]?.string ?? "")
          }
          if !review.skippedRows.isEmpty { Button("Export Skipped Rows") { exporting = true } }
        }
        if let error = store.error { Text(error.message).foregroundStyle(.red) }
        if let exportError { Text(exportError).foregroundStyle(.red) }
        if uncertain {
          Text("Import may have completed. Close and refresh Applications before importing again.")
        }
        Button("Import \(review.rows.count) Applications") {
          Task {
            let success = await store.perform {
              completed = try await store.api.importRows(review.rows)
            }
            if !success { uncertain = store.error?.applicationWriteUncertain == true }
          }
        }.disabled(
          store.busy || mapping != reviewedMapping || uncertain || completed != nil
            || review.rows.isEmpty
            || review.rows.count > 500
            || !review.invalid.isEmpty || !mapping.contains("company") || !mapping.contains("role"))
      }
      .navigationTitle("Import Applications")
      .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } } }
      .fileExporter(
        isPresented: $exporting,
        document: ApplicationExportDocument(
          data: Data(ApplicationCSV.rows([input.table.first ?? []] + review.skippedRows).utf8)),
        contentType: .commaSeparatedText, defaultFilename: "skipped-applications.csv"
      ) { result in
        if case .failure(let error) = result { exportError = error.localizedDescription }
      }
    }
    .task(id: mapping) {
      let table = input.table
      let mapping = mapping
      let next = await Task.detached { ApplicationCSV.map(table, mapping: mapping) }.value
      guard !Task.isCancelled else { return }
      review = next
      reviewedMapping = mapping
    }
  }
}
struct ApplicationExportView: View {
  let all: [ApplicationRecord]
  let filtered: [ApplicationRecord]
  @Environment(\.dismiss) private var dismiss
  @State private var allScope = false
  @State private var dateRange = false
  @State private var from = Date.now.addingTimeInterval(-90 * 86400)
  @State private var to = Date.now
  @State private var format = "CSV"
  @State private var exporting = false
  @State private var data = Data()
  @State private var error: String?
  var body: some View {
    NavigationStack {
      Form {
        Toggle("All Applications", isOn: $allScope)
        Toggle("Application Date Range", isOn: $dateRange)
        if dateRange {
          DatePicker("From", selection: $from, displayedComponents: .date)
          DatePicker("Through", selection: $to, in: from..., displayedComponents: .date)
        }
        Picker("Format", selection: $format) {
          Text("CSV").tag("CSV")
          Text("Calendar (ICS)").tag("ICS")
        }
        Text("Calendar exports include interviews and follow-up dates, in UTC.").font(.footnote)
        Button("Export") {
          let rows = (allScope ? all : filtered).filter {
            guard dateRange else { return true }
            let day = $0.date("appliedAt").map(ApplicationDates.day) ?? ""
            return day >= ApplicationDates.localDay(from) && day <= ApplicationDates.localDay(to)
          }
          let format = format
          Task {
            data = await Task.detached {
              Data(
                (format == "CSV"
                  ? ApplicationCSV.export(rows)
                  : ApplicationEvent.ics(ApplicationEvent.events(rows))).utf8)
            }.value
            exporting = true
          }
        }
        if let error { Text(error).foregroundStyle(.red) }
      }.navigationTitle("Export Applications")
        .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } } }
        .fileExporter(
          isPresented: $exporting, document: ApplicationExportDocument(data: data),
          contentType: format == "CSV"
            ? .commaSeparatedText : (UTType(filenameExtension: "ics") ?? .data),
          defaultFilename: format == "CSV" ? "applications.csv" : "applications.ics"
        ) { result in
          if case .failure(let failure) = result { error = failure.localizedDescription }
        }
    }
  }
}

extension APIError {
  var applicationWriteUncertain: Bool {
    switch self {
    case .network, .invalidResponse: true
    case .server(let failure): failure.status >= 500
    default: false
    }
  }
}
