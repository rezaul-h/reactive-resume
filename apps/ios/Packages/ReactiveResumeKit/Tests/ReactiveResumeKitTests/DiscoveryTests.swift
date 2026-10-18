import Foundation
import Testing

@testable import ReactiveResumeKit

struct DiscoveryTests {
  @Test func searchRequiresEveryTermAndRanksTitleBeforeKeywords() {
    let prefix = SearchRank.score(query: "resume", title: "Résumé designer")!
    let word = SearchRank.score(query: "resume", title: "My résumé")!
    let substring = SearchRank.score(query: "resume", title: "Myresume")!
    let keyword = SearchRank.score(query: "resume", title: "Portfolio", keywords: "resume")!
    #expect(prefix > word && word > substring && substring > keyword)
    #expect(SearchRank.score(query: "design remote", title: "Designer", keywords: "remote") != nil)
    #expect(SearchRank.score(query: "design remote", title: "Designer", keywords: "onsite") == nil)
    #expect(SearchRank.score(query: "   ", title: "Any title") == 0)
  }
  @Test func reflowKeepsTreeOrderAndOnlyEmittedItemIDs() throws {
    // A template may print a sidebar first, duplicate a section across pages, or filter hidden items.
    let tree = try JSONValue(
      data: Data(
        #"{"kind":"page","children":[{"kind":"sidebar","children":[{"kind":"section","id":"skills","children":[{"kind":"group","children":[{"kind":"item","id":"s2","children":[]},{"kind":"item","id":"s1","children":[]}]}]}]},{"kind":"main","children":[{"kind":"section","id":"experience","children":[{"kind":"item","id":"e1","children":[]}]}]}]}"#
          .utf8))
    let order = ResumeReflow.order(tree)
    #expect(order.map(\.0) == ["skills", "experience"])
    #expect(order.map(\.1) == [["s2", "s1"], ["e1"]])
    for value in [
      "javascript:alert(1)", "data:text/html,hello", "file:///private/test", "//example.com",
    ] { #expect(ResumeReflow.safeURL(value) == nil) }
    for value in ["https://example.com", "mailto:person@example.test", "tel:+15550123"] {
      #expect(ResumeReflow.safeURL(value) != nil)
    }
  }
  @Test func careerSnapshotsAndDraftsStayScopedAndRejectLateWrites() async throws {
    let root = URL.temporaryDirectory.appending(path: "ios-gaps-" + UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: root) }
    let a = CareerCache(scope: "server|alice", root: root)
    let b = CareerCache(scope: "server|bob", root: root)
    try await a.write(.array([.string("cached")]), key: "today")
    #expect(await b.read("today") == nil)
    let reopened = CareerCache(scope: "server|alice", root: root)
    #expect(await reopened.read("today") == .array([.string("cached")]))
    let token = await a.beginDraft("form")
    try await a.writeDraft(.string("unsent"), key: "form", token: token)
    #expect(await reopened.read("form") == .string("unsent"))
    try await a.discardDraft("form", token: token)
    try await a.writeDraft(.string("late"), key: "form", token: token)
    #expect(await reopened.read("form") == nil)
    try await a.deactivate(remove: true)
    try await a.write(.string("late response"), key: "today")
    #expect(await reopened.read("today") == nil)
  }
  @Test func careerNoticesKeepExactIDsAndKnownSections() {
    func notice(_ url: String) -> JSONValue { .object(["url": .string(url)]) }
    #expect(
      CareerNoticeDestination.resolve(notice("/dashboard/applications/a%20b/prepare"))
        == .application(id: "a b", tab: "Prepare"))
    #expect(
      CareerNoticeDestination.resolve(notice("/dashboard/career?schedule=exact"))
        == .schedule(id: "exact"))
    for path in [
      "https://example.test/dashboard/career", "//example.test",
      "/dashboard/applications/a/unknown",
    ] {
      #expect(CareerNoticeDestination.resolve(notice(path)) == nil)
    }
  }

  @Test func pageMapTargetsUseIdentityAndRejectDeletedEntries() throws {
    let map = try JSONDecoder().decode(
      ResumePageMap.self,
      from: Data(
        #"{"nodes":[{"key":"item","kind":"item","sectionId":"skills","itemId":"exact","page":0,"x":1,"y":2,"width":30,"height":10}]}"#
          .utf8))
    let data: JSONValue = .object([
      "sections": .object([
        "skills": .object(["items": .array([.object(["id": .string("exact")])])])
      ])
    ])
    #expect(map.nodes.first?.writePath(in: data) == ["sections", "skills", "items", "@exact"])
    #expect(
      map.nodes.first?.writePath(
        in: .object(["sections": .object(["skills": .object(["items": .array([])])])])) == nil)
  }

}
