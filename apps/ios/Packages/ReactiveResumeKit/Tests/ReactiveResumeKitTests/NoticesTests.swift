import Testing
@testable import ReactiveResumeKit

/// Notices split at their `##` headings, not at a `##` line inside a licence text (swift-collections has one).
@Test func noticesSplitAtHeadingsOutsideLicenceTexts() {
	let notices = ThirdPartyNotice.parse("""
	# Third-party notices
	Intro.
	## swift-collections 1.7.3
	Licence: Apache-2.0 WITH Swift-exception.
	### LICENSE.txt
	```text
	## Runtime Library Exception to the Apache 2.0 License: ##
	```
	## zod 4.6.7
	Licence: MIT.
	""")
	#expect(notices.map(\.title) == ["swift-collections 1.7.3", "zod 4.6.7"])
	#expect(notices.map(\.licence) == ["Apache-2.0 WITH Swift-exception", "MIT"])
	#expect(notices[0].text.contains("Runtime Library Exception"))
}
