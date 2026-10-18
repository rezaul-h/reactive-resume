import ReactiveResumeKit
import SwiftUI

/// The words on each Check card, as the web's `describeFinding` (`apps/web/src/features/resume/editor/check/issues.ts`).
enum CheckMessages {
	struct Message {
		let title: String
		let body: String
		/// The fix button: what it applies, or which field to edit.
		let fixLabel: String
	}

	static func categoryName(_ category: String) -> String {
		switch category {
		case "contact": String(localized: "Contact details")
		case "dates": String(localized: "Dates")
		case "layout": String(localized: "Layout")
		case "headings": String(localized: "Section headings")
		default: String(localized: "Writing")
		}
	}

	static func categoryDescription(_ category: String) -> String {
		switch category {
		case "contact": String(localized: "Name, email, phone and location are found, and links are full addresses.")
		case "dates": String(localized: "Every entry has dates in a form systems read, in order, and none in the future.")
		case "layout": String(localized: "Text comes out in the order a person reads it, at a size and spacing that survive.")
		case "headings": String(localized: "Sections use headings systems recognise, and work experience shows.")
		default: String(localized: "Every role says what you did. Opinions on wording live in the web's Writing tab.")
		}
	}

	static func describe(_ issue: CheckIssue, data: JSONValue) -> Message {
		let finding = issue.finding
		let value = finding.text("value")
		let minimum = finding.text("minimum")
		let section = SectionNames.title(finding.text("section"), in: data)
		let entry = entryName(issue.target, data: data)
		switch finding.code {
		case "MISSING_NAME":
			return Message(title: String(localized: "Your name is missing"), body: String(localized: "Systems file you under the name at the top of the page."), fixLabel: String(localized: "Add your name"))
		case "MISSING_EMAIL":
			return Message(title: String(localized: "No email address"), body: String(localized: "Most systems file candidates by email address."), fixLabel: String(localized: "Add an email"))
		case "MALFORMED_EMAIL":
			return Message(title: String(localized: "Email address won't be recognised"), body: String(localized: "“\(value)” isn't a plain address like name@example.com."), fixLabel: String(localized: "Edit the email"))
		case "MISSING_PHONE":
			return Message(title: String(localized: "No phone number"), body: String(localized: "Some application systems ask for one before you can apply."), fixLabel: String(localized: "Add a phone number"))
		case "MISSING_LOCATION":
			return Message(title: String(localized: "No location"), body: String(localized: "A city and country let roles be matched to where you are."), fixLabel: String(localized: "Add a location"))
		case "MALFORMED_URL":
			return Message(
				title: String(localized: "A link isn't a full address"),
				body: String(localized: "Some systems only recognise links that start with https://. This one reads as plain text: “\(value)”."),
				fixLabel: issue.fix == nil ? String(localized: "Edit the link") : String(localized: "Use https://\(value)")
			)
		case "PICTURE_PRESENT":
			return Message(title: String(localized: "Your resume has a photo"), body: String(localized: "Some systems mishandle images, and photos are discouraged in some countries."), fixLabel: String(localized: "Hide the photo"))
		case "EMPTY_PERIOD":
			return Message(title: String(localized: "An entry has no dates"), body: String(localized: "\(entry) doesn't say when. Dates place it on your timeline."), fixLabel: String(localized: "Add dates"))
		case "UNPARSEABLE_PERIOD":
			return Message(title: String(localized: "Dates won't be read"), body: String(localized: "“\(value)” isn't a form systems recognise, such as Mar 2020 – Present."), fixLabel: String(localized: "Fix the dates"))
		case "UNPARSEABLE_DATE":
			return Message(title: String(localized: "A date won't be read"), body: String(localized: "“\(value)” isn't a form systems recognise, such as March 2022."), fixLabel: String(localized: "Fix the date"))
		case "REVERSED_PERIOD":
			return Message(title: String(localized: "Dates run backwards"), body: String(localized: "“\(value)” ends before it starts."), fixLabel: String(localized: "Fix the dates"))
		case "FUTURE_DATED_PERIOD":
			return Message(title: String(localized: "Dates start in the future"), body: String(localized: "“\(value)” starts after today. Check the year, or mark it as current."), fixLabel: String(localized: "Fix the dates"))
		case "SECTION_MISSING_FROM_LAYOUT":
			return Message(title: String(localized: "\(section) never prints"), body: String(localized: "It has entries but isn't placed on a page."), fixLabel: String(localized: "Add it to page 1"))
		case "NO_VISIBLE_EXPERIENCE":
			return Message(title: String(localized: "No work experience shows"), body: String(localized: "Systems look for an experience section. Projects or volunteering can show the same history."), fixLabel: String(localized: "Add experience"))
		case "MISSING_EXPERIENCE_DESCRIPTION":
			return Message(title: String(localized: "A role has no description"), body: String(localized: "\(entry) names the role but not what you did, so it adds no keywords."), fixLabel: String(localized: "Describe the role"))
		case "NON_STANDARD_SECTION_TITLE":
			return Message(title: String(localized: "“\(finding.text("title"))” isn't a heading systems look for"), body: String(localized: "They look for headings such as Experience, Education and Skills."), fixLabel: String(localized: "Use the standard heading"))
		case "MULTI_COLUMN_PROSE_SECTION":
			return Message(title: String(localized: "\(section) is split into \(finding.text("columns")) columns"), body: String(localized: "Columns can scramble the order text is read in."), fixLabel: String(localized: "Use one column"))
		case "PROSE_SECTION_IN_SIDEBAR":
			return Message(title: String(localized: "\(section) sits in the sidebar"), body: String(localized: "Sidebars are often read last, or mixed into the main column."), fixLabel: String(localized: "Move it to the main column"))
		case "TWO_COLUMN_LAYOUT":
			let names = finding.text("sections").split(separator: ",").map { SectionNames.title(String($0), in: data) }.joined(separator: ", ")
			return Message(title: String(localized: "Sidebar is read after the main column"), body: String(localized: "\(names) come last in the text. Most systems still find them; some don't."), fixLabel: String(localized: "Switch to one column"))
		case "SMALL_BODY_FONT":
			return Message(title: String(localized: "Body text is very small"), body: String(localized: "Text under \(minimum) pt can be misread when a system re-renders it."), fixLabel: String(localized: "Use \(minimum) pt"))
		case "TIGHT_LINE_HEIGHT":
			return Message(title: String(localized: "Lines are packed tightly"), body: String(localized: "Lines this close can run together when read. Use at least \(minimum)."), fixLabel: String(localized: "Use \(minimum)"))
		case "TIGHT_PAGE_MARGINS":
			return Message(title: String(localized: "Margins are very narrow"), body: String(localized: "Text this close to the edge can be cut off. Use at least \(minimum) pt."), fixLabel: String(localized: "Use \(minimum) pt margins"))
		default:
			return Message(title: finding.code, body: "", fixLabel: String(localized: "Edit in Write"))
		}
	}

	/// “Senior Designer” for an entry, else "This entry".
	private static func entryName(_ target: IssueTarget?, data: JSONValue) -> String {
		guard case let .item(sectionID, itemID)? = target else { return String(localized: "This entry") }
		let items = data[path: ["sections", sectionID, "items"]]?.array
			?? data["customSections"]?.array?.first { $0["id"]?.string == sectionID }?["items"]?.array ?? []
		guard let item = items.first(where: { $0["id"]?.string == itemID }) else { return String(localized: "This entry") }
		for key in ["position", "title", "name", "degree", "organization", "company", "school", "institution", "network"] {
			if let title = item[key]?.string, !title.isEmpty { return "“\(title)”" }
		}
		return String(localized: "This entry")
	}
}
