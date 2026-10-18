import Foundation

/// One component from a generated notices file (`packages/native-core/THIRD_PARTY_NOTICES.md`, the app's
/// `AppNotices.md`): its `## name version` heading, the declared licence and everything under the heading.
public struct ThirdPartyNotice: Identifiable, Hashable, Sendable {
	public let title: String
	public let licence: String
	public let text: String
	public var id: String { title }

	/// Splits a notices file at its `##` headings, skipping headings inside fenced licence texts.
	public static func parse(_ markdown: String) -> [ThirdPartyNotice] {
		var notices: [ThirdPartyNotice] = []
		var title: String?
		var body: [Substring] = []
		var fenced = false
		func flush() {
			guard let title else { return }
			let licence = body.first { $0.hasPrefix("Licence: ") }.map { String($0.dropFirst(9).dropLast($0.hasSuffix(".") ? 1 : 0)) }
			let text = body.filter { !$0.hasPrefix("Licence: ") && !$0.hasPrefix("```") }.joined(separator: "\n")
			notices.append(ThirdPartyNotice(title: title, licence: licence ?? "", text: text.trimmingCharacters(in: .whitespacesAndNewlines)))
		}
		for line in markdown.split(separator: "\n", omittingEmptySubsequences: false) {
			if line.hasPrefix("```") { fenced.toggle() }
			if !fenced, line.hasPrefix("## ") {
				flush()
				title = String(line.dropFirst(3))
				body = []
			} else if title != nil {
				body.append(line)
			}
		}
		flush()
		return notices
	}
}
