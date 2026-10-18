import Foundation
import Testing
@testable import ReactiveResumeKit

struct LetterTests {
	/// The web's `length.ts` bands: 0 empty, under 180 short, 180–320 comfortable, over 320 long.
	@Test func lengthFollowsTheWebBands() {
		let words = { (count: Int) in "<p>" + Array(repeating: "word", count: count).joined(separator: "&nbsp;") + "</p>" }
		#expect(LetterLength.countWords(html: "<p></p><p>  </p>") == 0)
		#expect(LetterLength.countWords(html: "<p>Dear<br />team,</p><ul><li><p>one</p></li></ul>") == 3)
		#expect(LetterLength(words: LetterLength.countWords(html: words(179))) == .short)
		#expect(LetterLength(words: LetterLength.countWords(html: words(180))) == .comfortable)
		#expect(LetterLength(words: LetterLength.countWords(html: words(320))) == .comfortable)
		#expect(LetterLength(words: LetterLength.countWords(html: words(321))) == .long)
		#expect(LetterLength(words: 0) == .empty)
	}

	/// Pair export names match: First-Last-Resume.pdf beside First-Last-Cover-Letter.pdf.
	@Test func exportNamesMatchForThePair() {
		#expect(ExportFileName.make(person: " Dana  Reyes ", documentName: "x", letter: false) == "Dana-Reyes-Resume")
		#expect(ExportFileName.make(person: "Dana Reyes", documentName: "x", letter: true) == "Dana-Reyes-Cover-Letter")
		#expect(ExportFileName.make(person: "", documentName: "Acme / letter", letter: true) == "Acme-letter-Cover-Letter")
		#expect(ExportFileName.make(person: "", documentName: "", letter: false) == "Resume")
	}

	@Test func greetingNameAndDate() {
		#expect(LetterWords.greetingName("Dana Reyes") == "Dana")
		#expect(LetterWords.greetingName("Dr. Dana Reyes") == "Dr. Reyes")
		#expect(LetterWords.greetingName("Design team") == "Design team")
		#expect(LetterWords.greetingName("hiring  team") == nil)
		let letter: JSONValue = .object([
			"letterDate": .string("2026-03-04"),
			"style": .object(["metadata": .object(["page": .object(["locale": .string("en-US")])])]),
		])
		#expect(LetterWords.formattedDate(letter) == "March 4, 2026")
	}
}
