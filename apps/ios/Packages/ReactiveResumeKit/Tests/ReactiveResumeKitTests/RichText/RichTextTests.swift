import Foundation
import SwiftUI
import Testing
@testable import ReactiveResumeKit

private struct Fixture: Decodable {
	let name: String
	let html: String
	let normalized: String
	let iosReason: String?
}

@Suite struct RichTextTests {
	private func fixtures() throws -> [Fixture] {
		var root = URL(fileURLWithPath: #filePath)
		for _ in 0..<8 { root.deleteLastPathComponent() }
		let path = root.appending(path: "apps/android/core/src/test/resources/richtext/fixtures.json")
		return try JSONDecoder().decode([Fixture].self, from: Data(contentsOf: path))
	}

	@Test func sharedWebFixtures() throws {
		let context = EnvironmentValues().fontResolutionContext
		for fixture in try fixtures() {
			let field = try RichTextHTML.load(fixture.html)
			if let reason = fixture.iosReason {
				#expect(!field.isEditable, "\(fixture.name)")
				#expect(field.reasons.contains(where: { $0.contains(reason) }), "\(fixture.name): \(field.reasons)")
			} else {
				#expect(field.isEditable, "\(fixture.name): \(field.reasons)")
				let actual = try RichTextHTML.toHTML(field.text, fontContext: context)
				#expect(actual == fixture.normalized, "\(fixture.name): \(actual.debugDescription)")
			}
			#expect(try field.htmlForSave(fontContext: context) == fixture.html, "Untouched \(fixture.name)")
		}
	}

	@Test func nativeEditsReachHTML() throws {
		let context = EnvironmentValues().fontResolutionContext
		var field = try RichTextHTML.load("<p><strong>Before</strong></p>")
		let range = field.text.range(of: "Before")!
		field.text.replaceSubrange(range, with: AttributedString("After"))
		field.text.font = .body.italic()
		#expect(try field.htmlForSave(fontContext: context) == "<p><em>After</em></p>")
		field.text = AttributedString("A  B")
		#expect(try field.htmlForSave(fontContext: context) == "<p data-resume-whitespace=\"preserve\">A  B</p>")
		field.text = AttributedString("After")
		field.text.font = .body.italic()
		// Editor's font is authoritative: stale presentation intent must not restore removed bold.
		field.text.inlinePresentationIntent = .stronglyEmphasized
		#expect(try field.htmlForSave(fontContext: context) == "<p><em>After</em></p>")
	}

	@Test func literalWhitespaceSurvivesRealEditAndReload() throws {
		let html = "<ol start=\"3\"><li><p data-resume-whitespace=\"preserve\"> A\tB\nC  </p></li><li>Next</li></ol>"
		var field = try RichTextHTML.load(html)
		#expect(field.isEditable)
		field.text[field.text.range(of: "Next")!].foregroundColor = Color(.sRGB, red: 220.0 / 255, green: 38.0 / 255, blue: 38.0 / 255)
		let saved = try field.htmlForSave(fontContext: EnvironmentValues().fontResolutionContext)
		#expect(saved == "<ol start=\"3\"><li><p data-resume-whitespace=\"preserve\"> A\tB\nC  </p></li><li><span style=\"color: #dc2626\">Next</span></li></ol>")
		#expect(try RichTextHTML.load(saved).isEditable)
	}

	@Test func unsupportedFieldCannotOverwriteOriginal() throws {
		var field = try RichTextHTML.load("<p data-indent=\"1\">Original</p>")
		field.text = AttributedString("Accidental edit")
		#expect(try field.htmlForSave(fontContext: EnvironmentValues().fontResolutionContext) == field.originalHTML)
		#expect(try RichTextHTML.load("<p>Other field</p>").isEditable)
	}

	@Test func customMarksSurviveEditSaveAndReload() throws {
		let html = "<p><a href=\"https://example.com\" target=\"_self\" rel=\"author\" title=\"Work\"><mark data-color=\"#123456\" style=\"background-color: #123456; color: inherit; color: #ffffff\">Work</mark></a></p>"
		var field = try RichTextHTML.load(html)
		#expect(field.isEditable)
		field.text[field.text.range(of: "Work")!].underlineStyle = .single
		let saved = try field.htmlForSave(fontContext: EnvironmentValues().fontResolutionContext)
		#expect(saved == "<p><a href=\"https://example.com\" rel=\"author\" target=\"_self\" title=\"Work\"><mark data-color=\"#123456\"><span style=\"color: #ffffff\"><u>Work</u></span></mark></a></p>")
		let reloaded = try RichTextHTML.load(saved)
		#expect(reloaded.isEditable)
		#expect(try reloaded.htmlForSave(fontContext: EnvironmentValues().fontResolutionContext) == saved)
		field.text.link = URL(string: "https://changed.example")
		#expect(try field.htmlForSave(fontContext: EnvironmentValues().fontResolutionContext).contains("rel=\"noopener noreferrer nofollow\" target=\"_blank\""))
	}
}
