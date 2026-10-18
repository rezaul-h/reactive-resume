import Testing

@testable import ReactiveResumeKit

struct StringLimitsTests {
  @Test func utf16ContractFixturesMatchJavaScriptAndKotlin() {
    // Identical fixtures in Android AgentComposerTest: ASCII, supplementary scalar,
    // combining sequence, emoji skin-tone + ZWJ sequence, and flag.
    let fixtures = [("hello", 5), ("😀", 2), ("e\u{301}", 2), ("🧑🏽‍💻", 7), ("🇩🇪", 4)]
    for (value, expected) in fixtures { #expect(value.utf16.count == expected) }
    #expect((6...64).contains(String(repeating: "😀", count: 3).utf16.count))
    #expect(!(6...64).contains(String(repeating: "😀", count: 33).utf16.count))
    #expect("a😀b".prefixUTF16(2) == "a")
    #expect("a😀b".prefixUTF16(3) == "a😀")
    #expect("e\u{301}".prefixUTF16(1) == "e")
  }
}
