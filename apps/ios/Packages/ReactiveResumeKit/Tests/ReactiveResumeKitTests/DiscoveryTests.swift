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
}
