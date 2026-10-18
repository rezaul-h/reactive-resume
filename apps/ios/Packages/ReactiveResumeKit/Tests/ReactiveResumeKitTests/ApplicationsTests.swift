import Foundation
import Testing

@testable import ReactiveResumeKit

struct ApplicationsTests {
  @Test func mapsQuotedCSVAndAliasesWithoutDiscardingValidRows() throws {
    let table = ApplicationCSV.parse(
      "\u{feff}Employer,Job Title,Stage,Stage Date,Tags,Contact Name,Contact Email\r\n\"Acme, Inc\",\"Engineer\nSenior\",interview,2026-10-18,\"remote;ios\",Sam,invalid\r\n,Missing,unknown,bad,,,\r\nOther,Designer,unknown,2026-02-30,,,\r\n"
    )
    #expect(table.count == 4)
    let result = ApplicationCSV.map(table)
    #expect(result.rows.count == 1)
    #expect(result.rows[0]["company"]?.string == "Acme, Inc")
    #expect(result.rows[0]["role"]?.string == "Engineer\nSenior")
    #expect(result.rows[0]["tags"] == .array([.string("remote"), .string("ios")]))
    #expect(result.skippedRows.count == 1)
    #expect(result.invalid == ["Row 4: invalid stage, stage date"])
    #expect(result.contactsSkipped == 1)
  }
  @Test func supportsManualMappingAndRejectsMalformedPostingMetadata() {
    let table = [
      ["A", "B", "C"], ["Designer", "Acme", "{\"method\":\"invalid\"}"], ["Writer", "Other", ""],
    ]
    let result = ApplicationCSV.map(table, mapping: ["role", "company", "postingSource"])
    #expect(result.rows.count == 1)
    #expect(result.rows[0]["company"]?.string == "Other")
    #expect(result.invalid == ["Row 2: invalid posting source"])
  }
  @Test func exportGuardsFormulasAndReimportsUnicodeTags() throws {
    let app = ApplicationRecord(
      .object([
        "id": .string("a"), "company": .string(" =2+2"), "role": .string("工程師"),
        "status": .string("saved"), "postingSource": .null,
        "tags": .array([.string("a,b"), .string("déjà")]),
        "appliedAt": .string("2026-10-18T00:00:00Z"), "activity": .array([]),
      ]))
    let csv = ApplicationCSV.export([app])
    #expect(csv.contains("\"\u{27} =2+2\""))
    let table = ApplicationCSV.parse(csv)
    #expect(table[0].count == 19)
    let mapped = ApplicationCSV.map(table)
    #expect(mapped.rows.count == 1)
    let imported = try #require(mapped.rows.first)
    #expect(imported["company"]?.string == "=2+2")
    #expect(imported["tags"] == .array([.string("a,b"), .string("déjà")]))
  }
  @Test func nextStepPrioritizesInProgressInterviewThenFollowUpThenStageWait() throws {
    let now = try #require(ApplicationDates.parse("2026-10-18T12:00:00Z"))
    var app = ApplicationRecord(
      .object([
        "id": .string("a"), "status": .string("applied"),
        "appliedAt": .string("2026-09-01T00:00:00Z"), "followUpAt": .string("2026-10-17T00:00:00Z"),
        "activity": .array([
          .object([
            "id": .string("stage"), "type": .string("stage"), "stage": .string("applied"),
            "at": .string("2026-10-10T12:00:00Z"),
          ]),
          .object([
            "id": .string("interview"), "type": .string("interview"),
            "at": .string("2026-10-18T11:30:00Z"), "durationMinutes": .number(60),
          ]),
        ]),
      ]))
    if case .interview(let entry) = app.nextStep(now: now) {
      #expect(entry.id == "interview")
    } else {
      Issue.record("Expected in-progress interview")
    }
    if case .followUp(_, _, let overdue) = app.nextStep(now: now.addingTimeInterval(3600)) {
      #expect(overdue)
    } else {
      Issue.record("Expected follow-up")
    }
    app.data["followUpAt"] = .null
    #expect(app.nextStep(now: now.addingTimeInterval(3600)) == .waiting(8))
    #expect(app.nextStep(now: now.addingTimeInterval(3 * 86400)) == .noReply(11))
    app.data["status"] = .string("closed")
    #expect(app.nextStep(now: now) == .closed)
    #expect(ApplicationStage.offer.next == nil)
    #expect(ApplicationStage.saved.next == .applied)
  }
  @Test func closedApplicationsRetainFurthestStageAndFirstReply() throws {
    let app = ApplicationRecord(
      .object([
        "status": .string("closed"), "closedReason": .string("not-selected"),
        "appliedAt": .string("2026-10-01T00:00:00Z"),
        "activity": .array([
          .object([
            "type": .string("stage"), "stage": .string("applied"),
            "at": .string("2026-10-01T00:00:00Z"),
          ]),
          .object([
            "type": .string("stage"), "stage": .string("interview"),
            "at": .string("2026-10-05T00:00:00Z"),
          ]),
          .object([
            "type": .string("stage"), "stage": .string("closed"),
            "at": .string("2026-10-10T00:00:00Z"),
          ]),
        ]),
      ]))
    #expect(app.furthestStage == 3)
    #expect(app.replyAt == ApplicationDates.parse("2026-10-05T00:00:00Z"))
  }
  @Test func icsEscapesAndFoldsUTF8WithoutSplittingCharacters() throws {
    let date = try #require(ApplicationDates.parse("2026-10-18T12:00:00Z"))
    let text = ApplicationEvent.ics(
      [
        ApplicationEvent(
          id: "a", applicationID: "a", title: String(repeating: "界", count: 50) + ",;", start: date,
          end: date.addingTimeInterval(3600), location: "A\nB", notes: "")
      ], now: date)
    #expect(text.contains("DTSTART:20261018T120000Z\r\n"))
    #expect(text.contains("LOCATION:A\\nB\r\n"))
    #expect(text.contains("\\,\\;"))
    #expect(text.components(separatedBy: "\r\n").allSatisfy { $0.utf8.count <= 75 })
    #expect(
      text.replacingOccurrences(of: "\r\n ", with: "").contains(String(repeating: "界", count: 50)))
  }
}
