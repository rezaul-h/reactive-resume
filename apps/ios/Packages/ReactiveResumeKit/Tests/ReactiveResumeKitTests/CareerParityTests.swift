import Foundation
import Testing

@testable import ReactiveResumeKit

struct CareerParityTests {
  @Test func comparesOnlyKnownMatchingPayTerms() {
    let a: JSONValue = .object([
      "currency": .string("USD"), "period": .string("year"), "base": .number(100),
    ])
    var b = a
    b["base"] = .number(80)
    #expect(CareerParity.difference(a, b, key: "base") == 20)
    b["period"] = .string("month")
    #expect(CareerParity.difference(a, b, key: "base") == nil)
    b["period"] = .string("year")
    b["currency"] = .string("EUR")
    #expect(CareerParity.difference(a, b, key: "base") == nil)
    #expect(!CareerParity.sameTerms(.null, .null))
    #expect(CareerParity.difference(a, a, key: "variable") == nil)
  }

  @Test func rollsOverdueRepeatsAcrossDSTWithSameLocalHour() throws {
    let zone = try #require(TimeZone(identifier: "Europe/Berlin"))
    let at = try #require(ApplicationDates.parse("2026-03-28T07:00:00Z"))
    let now = try #require(ApplicationDates.parse("2026-03-29T07:00:00Z"))
    let next = CareerParity.rollForward(at, days: 1, zone: zone, now: now)
    #expect(next == ApplicationDates.parse("2026-03-30T06:00:00Z"))
    #expect(CareerParity.rollForward(next, days: 1, zone: zone, now: now) == next)
    #expect(CareerParity.rollForward(at, days: 0, zone: zone, now: now) == at)
    #expect(CareerParity.rollForward(at, days: 1, zone: zone, now: at) > at)
  }

  @Test func allowsOnlyActiveSharedEvidenceAndDetectsCorrections() {
    var fact: JSONValue = .object([
      "id": .string("f"), "status": .string("active"), "applicationId": .null,
      "revisions": .array([.object(["at": .string("2026-10-18T09:00:00Z")])]),
    ])
    let story: JSONValue = .object([
      "updatedAt": .string("2026-10-17T09:00:00Z"),
      "data": .object(["factIds": .array([.string("f")])]),
    ])
    #expect(CareerParity.eligibleFact(fact))
    #expect(CareerParity.evidenceChanged(story, facts: [fact]))
    fact["status"] = .string("excluded")
    #expect(!CareerParity.eligibleFact(fact))
    fact["status"] = .string("active")
    fact["applicationId"] = .string("private-job")
    #expect(!CareerParity.eligibleFact(fact))
    #expect(!CareerParity.evidenceChanged(story, facts: []))
  }

  @Test @MainActor func undoCancelsExactRowAndCommitFinishesOtherRow() async throws {
    let actions = CareerDeferredActions()
    var committed: [String] = []
    actions.schedule(id: "facts/one", label: "Forgotten", delay: .seconds(60)) {
      committed.append("one")
    }
    actions.schedule(id: "stories/two", label: "Deleted", delay: .zero) { committed.append("two") }
    actions.undo("facts/one")
    for _ in 0..<100 where actions.pending["stories/two"] != nil {
      try await Task.sleep(for: .milliseconds(1))
    }
    #expect(committed == ["two"])
    #expect(actions.pending.isEmpty)
    actions.schedule(id: "old-account", label: "Deleted") { committed.append("old-account") }
    actions.cancelPending()
    #expect(actions.pending.isEmpty)
    #expect(committed == ["two"])
  }

  @Test @MainActor func failedMutationRestoresPendingRow() async throws {
    let actions = CareerDeferredActions()
    let rows = ["fact"]
    actions.schedule(id: "fact", label: "Forgotten", delay: .zero) {
      throw URLError(.notConnectedToInternet)
    }
    #expect(rows.filter { actions.pending[$0] == nil }.isEmpty)
    for _ in 0..<100 where actions.pending["fact"] != nil {
      try await Task.sleep(for: .milliseconds(1))
    }
    #expect((actions.failure as? URLError)?.code == .notConnectedToInternet)
    #expect(rows.filter { actions.pending[$0] == nil } == ["fact"])
  }
}
