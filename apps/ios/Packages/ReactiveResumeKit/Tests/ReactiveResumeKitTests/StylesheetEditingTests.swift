import Testing
@testable import ReactiveResumeKit

@Suite struct StylesheetEditingTests {
	@Test func formattingKeepsStringsCommentsAndSelectorWhitespace() {
		let source = "/* keep ;{} */\nsection item[title=\"a;b}\"]{color:var(--ink, rgb(1, 2, 3));font-family:'A; B';}"
		#expect(StylesheetEditing.format(source) == "/* keep ;{} */\nsection item[title=\"a;b}\"]{\n\tcolor:var(--ink, rgb(1, 2, 3));\n\tfont-family:'A; B';\n}\n")
		#expect(StylesheetEditing.format("section{color:'unfinished}") == nil)
	}

	@Test func completionAndTargetsUseSemanticContract() {
		#expect(StylesheetEditing.completions("section { font-si", offset: 17) == ["font-size: "])
		#expect(StylesheetEditing.completions("section { text-align: ce", offset: 23).contains("center"))
		#expect(StylesheetEditing.selector(kind: "item", id: "a\"\\\nb") == "item[id=\"a\\\"\\\\\\a b\"]")
	}
}
