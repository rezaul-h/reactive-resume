import Testing
@testable import ReactiveResumeKit

/// Check cards: which part of the resume a finding points at, and the one-step fixes, as the web's `issues.ts`.
@Test func checkIssuesPointAtTheirEntryAndFixTheData() throws {
	var data: JSONValue = .object([
		"basics": .object(["website": .object(["url": .string("example.com")])]),
		"sections": .object(["experience": .object(["items": .array([.object(["id": .string("e1"), "period": .string("soon")])])])]),
		"metadata": .object([
			"typography": .object(["body": .object(["fontSize": .number(7)])]),
			"layout": .object(["pages": .array([.object(["fullWidth": .bool(false), "main": .array([.string("experience")]), "sidebar": .array([.string("skills")])])])]),
		]),
	])
	let finding = { (code: String, pointer: String, params: [String: JSONValue]) -> JSONValue in
		.object(["code": .string(code), "severity": .string("warning"), "pointer": .string(pointer), "key": .string("\(code):\(pointer)"), "params": .object(params)])
	}
	let report = AtsReport(.object([
		"findings": .array([
			finding("MALFORMED_URL", "/basics/website/url", ["value": .string("example.com")]),
			finding("UNPARSEABLE_PERIOD", "/sections/experience/items/0/period", ["value": .string("soon")]),
			finding("SMALL_BODY_FONT", "/metadata/typography/body/fontSize", ["minimum": .number(9)]),
			finding("TWO_COLUMN_LAYOUT", "/metadata/layout", ["sections": .string("skills")]),
		]),
		"score": .number(60), "totalRules": .number(10), "passedRules": .number(6),
	]))
	let issues = CheckIssue.build(report, data: data)

	#expect(issues.map(\.target) == [.basics, .item(sectionID: "experience", itemID: "e1"), nil, nil])
	#expect(issues[1].fix == nil && issues[3].keepLabel)

	for issue in issues { issue.fix?(&data) }
	#expect(data[path: ["basics", "website", "url"]] == .string("https://example.com"))
	#expect(data[path: ["metadata", "typography", "body", "fontSize"]] == .number(9))
	let page = try #require(data[path: ["metadata", "layout", "pages"]]?.array?.first)
	#expect(page["main"] == .array([.string("experience"), .string("skills")]) && page["sidebar"] == .array([]) && page["fullWidth"] == .bool(true))

	CheckIssue.ignore("k")(&data)
	CheckIssue.ignore("k")(&data)
	#expect(data[path: ["metadata", "check", "ignored"]] == .array([.string("k")]))
	#expect(data[path: ["metadata", "check", "hiddenTerms"]] == .array([]))
}
