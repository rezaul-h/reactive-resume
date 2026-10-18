import Testing
@testable import ReactiveResumeKit

struct DocumentInputValidationTests {
  @Test func nameAndTagBoundariesMatchServerWithoutTruncation() {
    #expect(!DocumentInputValidation.validName(" \n"))
    #expect(DocumentInputValidation.validName(String(repeating: "x", count: 100)))
    #expect(!DocumentInputValidation.validName(String(repeating: "x", count: 101)))
    #expect(DocumentInputValidation.validName(String(repeating: "😀", count: 50)))
    #expect(!DocumentInputValidation.validName(String(repeating: "😀", count: 51)))
    #expect(DocumentInputValidation.validTags(Array(repeating: String(repeating: "x", count: 40), count: 20)))
    #expect(!DocumentInputValidation.validTags(Array(repeating: "x", count: 21)))
    #expect(!DocumentInputValidation.validTags([String(repeating: "😀", count: 21)]))
  }

  @Test func bulkTagsPreservePrivateTagsAndValidateEachResult() {
    let current = ["shared"] + (1...19).map { "private-\($0)" }
    let result = DocumentInputValidation.replacingSharedTags(current, shared: ["shared"], next: ["shared", "new"])
    #expect(result.count == 21)
    #expect(!DocumentInputValidation.validTags(result))
    #expect(DocumentInputValidation.replacingSharedTags(current, shared: ["shared"], next: ["new"]).count == 20)
  }
}
