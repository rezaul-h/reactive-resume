import PDFKit
import ReactiveResumeKit
import SwiftUI

/// Check, as the web's: the score over the live checks (`ats.lint` in the native core, so it works offline), then
/// Issues (numbered cards with a fix, Ignore/Keep, or the field to edit), Job match (a pasted posting against the
/// resume, `ats.match`) and Parser (the text a parser reads from the rendered PDF).
struct CheckPanel: View {
	let draft: DraftSession
	let preview: PreviewModel
	let renderer: DocumentRenderer
	let writingReview: WritingReviewState
	/// Opens Write on the Basics form.
	let openBasics: () -> Void
	@State private var tab = Tab.issues
	@State private var exportedCheck = false
	@State private var report: AtsReport?
	@State private var issues: [CheckIssue] = []
	@State private var failure: String?

	enum Tab: Hashable { case issues, match, parser, writing }

	var body: some View {
		Form {
			if let report {
				ScoreSummary(report: report)
			} else if let failure {
				Label {
					Text(verbatim: failure)
				} icon: {
					Image(systemName: "exclamationmark.triangle")
				}
			} else {
				ProgressView()
			}
			Section {
				Picker("Check Views", selection: $tab) {
					Text("Issues \(issues.count)").tag(Tab.issues)
					Text("Job Match").tag(Tab.match)
					Text("Parser").tag(Tab.parser)
					Text("Writing").tag(Tab.writing)
				}
				.accessiblePickerStyle()
			}
			Section {
				Button("Also Check the Exported PDF", systemImage: "doc.text.magnifyingglass") {
					exportedCheck = true
				}.disabled(preview.pdf == nil)
			}
			switch tab {
			case .issues: if let report { IssuesView(draft: draft, report: report, issues: issues) }
			case .match: JobMatchView(draft: draft, renderer: renderer)
			case .writing: WritingReviewSection(draft: draft, renderer: renderer, state: writingReview)
			case .parser: ParserView(preview: preview, issues: issues)
			}
		}
		.sheet(isPresented: $exportedCheck) {
			NavigationStack { ATSCheckerView(initialPDF: preview.pdf) }
		}
		.task(id: draft.changes) { await lint() }
		.sensoryFeedback(.selection, trigger: tab)
	}

	private func lint() async {
		try? await Task.sleep(for: .milliseconds(150))
		guard !Task.isCancelled, let data = draft.content else { return }
		do {
			let next = AtsReport(try await renderer.core("ats.lint", .object(["data": data])))
			guard !Task.isCancelled else { return }
			report = next
			issues = CheckIssue.build(next, data: data)
			failure = nil
		} catch {
			failure = String(localized: "The checks couldn't run. Edit anything to try again.")
		}
	}
}

private struct ScoreSummary: View {
	let report: AtsReport

	private var verdict: LocalizedStringKey {
		report.score >= 80
			? "Reads cleanly" : report.score >= 50 ? "Mostly readable" : "Hard for software to read"
	}

	var body: some View {
		Section {
			HStack(spacing: 16) {
				Gauge(value: Double(report.score), in: 0...100) {
					Text("Score")
				} currentValueLabel: {
					Text("\(report.score)").monospacedDigit()
				}
				.gaugeStyle(.accessoryCircularCapacity)
				.tint(report.score >= 80 ? Color.accentColor : .orange)
				.accessibilityLabel(Text("Readability score: \(report.score) out of 100"))
				VStack(alignment: .leading, spacing: 4) {
					Text(verdict).font(.headline)
					Text("\(report.passedRules) of \(report.totalRules) checks pass.").font(
						.subheadline
					)
					.foregroundStyle(.secondary)
					Label("Live · updates as you edit", systemImage: "bolt.fill").font(.caption)
						.foregroundStyle(.secondary)
				}
			}
		}
	}
}

// MARK: Issues

private struct IssuesView: View {
	let draft: DraftSession
	let report: AtsReport
	let issues: [CheckIssue]
	@State private var notice: String?

	var body: some View {
		let data = draft.content ?? .null
		Section {
			if issues.isEmpty {
				Label("Nothing to fix. Every check passes.", systemImage: "checkmark.circle.fill")
					.foregroundStyle(.tint)
			}
			ForEach(issues) { issue in
				IssueCard(
					issue: issue, message: CheckMessages.describe(issue, data: data),
					locked: draft.isLocked
				) {
					apply(issue)
				} showOnPage: {
					PageFocus.request(documentID: draft.id, path: issue.finding.pointer)
				} ignore: {
					draft.update(newStep: true, CheckIssue.ignore(issue.finding.key))
				}
			}
		} footer: {
			VStack(alignment: .leading, spacing: 6) {
				if let notice {
					Label {
						Text(verbatim: notice)
					} icon: {
						Image(systemName: "info.circle")
					}
				}
				Text(
					"The score counts how reliably software reads your resume. It doesn't predict whether you'll be shortlisted."
				)
				if !report.ignored.isEmpty {
					Button("Show \(report.ignored.count) Ignored Issues Again") {
						draft.update(newStep: true, CheckIssue.clear("ignored"))
					}
					.disabled(draft.isLocked)
				}
			}
		}
		.sensoryFeedback(.success, trigger: issues.count)
		Section("Checks by Category") {
			ForEach(AtsReport.categoryOrder, id: \.self) { category in
				if let score = report.categories[category], score.total > 0 {
					CategoryRow(category: category, total: score.total, passed: score.passed)
				}
			}
		}
	}

	private func apply(_ issue: CheckIssue) {
		if let fix = issue.fix {
			draft.update(newStep: true, fix)
			notice = nil
		} else if issue.target != nil {
			// Write resolves the finding's JSON pointer to the section, item and field, and opens on it.
			WriteFocus.request(documentID: draft.id, path: issue.finding.pointer)
			notice = nil
		}
	}
}

private struct IssueCard: View {
	let issue: CheckIssue
	let message: CheckMessages.Message
	let locked: Bool
	let fix: () -> Void
	let showOnPage: () -> Void
	let ignore: () -> Void

	var body: some View {
		VStack(alignment: .leading, spacing: 10) {
			HStack(alignment: .firstTextBaseline, spacing: 10) {
				Text("\(issue.number)")
					.font(.caption.bold())
					.monospacedDigit()
					.frame(minWidth: 22, minHeight: 22)
					.background(.orange, in: .circle)
					.foregroundStyle(.black)
					.accessibilityHidden(true)
				VStack(alignment: .leading, spacing: 3) {
					Text(CheckMessages.categoryName(issue.finding.category)).font(.caption)
						.foregroundStyle(
							.secondary
						).textCase(.uppercase)
					Text(verbatim: message.title).font(.subheadline.weight(.semibold))
					Text(verbatim: message.body).font(.subheadline).foregroundStyle(.secondary)
				}
			}
			ViewThatFits(in: .horizontal) {
				HStack { buttons }
				VStack(alignment: .leading) { buttons }
			}
		}
		.padding(.vertical, 4)
		.accessibilityElement(children: .contain)
		.accessibilityLabel(Text("Issue \(issue.number): \(message.title)"))
	}

	@ViewBuilder private var buttons: some View {
		if issue.fix != nil {
			Button(message.fixLabel, action: fix).buttonStyle(.borderedProminent).disabled(locked)
		} else {
			Button(message.fixLabel, systemImage: "pencil", action: fix).buttonStyle(.bordered)
		}
		if issue.target != nil && !issue.finding.pointer.contains("/metadata") {
			Button("Show on Page", systemImage: "scope", action: showOnPage).buttonStyle(.borderless)
		}
		Button(issue.keepLabel ? "Keep" : "Ignore", action: ignore).buttonStyle(.borderless).disabled(
			locked)
	}
}

private struct CategoryRow: View {
	let category: String
	let total: Int
	let passed: Int
	@State private var open: Bool?

	var body: some View {
		let failing = total - passed
		DisclosureGroup(
			isExpanded: Binding {
				open ?? (failing > 0)
			} set: {
				open = $0
			}
		) {
			Text(CheckMessages.categoryDescription(category)).font(.footnote).foregroundStyle(.secondary)
		} label: {
			HStack {
				Label(
					CheckMessages.categoryName(category),
					systemImage: failing > 0 ? "exclamationmark.circle" : "checkmark.circle"
				)
				.foregroundStyle(failing > 0 ? AnyShapeStyle(.orange) : AnyShapeStyle(.tint))
				Spacer()
				Text(failing > 0 ? "\(failing) to review" : "\(passed) of \(total)").font(.footnote)
					.foregroundStyle(.secondary).monospacedDigit()
			}
		}
	}
}

// MARK: Job match

/// A posting pasted for this visit, matched against the resume's text (`resume.markdown` → `ats.match`). Terms hidden
/// as "not true for me" are left out. Not part of the score.
private struct JobMatchView: View {
	let draft: DraftSession
	let renderer: DocumentRenderer
	@Environment(SessionModel.self) private var session
	@State private var linking = false
	@State private var linkError: String?
	@State private var busy = false
	@State private var posting = ""
	/// The linked application's role, company and saved posting, when the resume was made for one.
	@State private var application: (title: String, posting: String)?
	@State private var result: Result?
	@State private var reading = false

	struct Term: Hashable {
		let term: String
		let label: String
		let postingCount: Int
	}
	struct Result {
		let found: [Term]
		let missing: [Term]
	}

	private var hidden: [String] {
		draft.content?[path: ["metadata", "check", "hiddenTerms"]]?.array?.compactMap(\.string) ?? []
	}

	var body: some View {
		Section {
			if let application {
				LabeledContent("Linked Application", value: application.title)
			}
			if application?.posting.isEmpty != false {
				TextField("Paste a job posting…", text: $posting, axis: .vertical)
					.lineLimit(4...10)
				if !posting.isEmpty { Button("Clear", role: .destructive) { posting = "" } }
			}

			Button(application == nil ? "Link Application" : "Change Application") { linking = true }
				.disabled(draft.isLocked || busy)
				.sheet(isPresented: $linking) {
					NavigationStack {
						List {
							if session.applications?.loading == true { ProgressView() }
							if let error = session.applications?.error {
								Text(error.message).foregroundStyle(.red)
								Button("Reload") { Task { await session.applications?.refresh() } }
							}
							let choices = session.applications?.applications.filter { $0.stage != .closed } ?? []
							if choices.isEmpty, session.applications?.loading != true {
								Text("No Active Applications")
							}
							ForEach(choices) { app in
								Button(app.company + " · " + app.role) {
									linking = false
									Task { await link(app.id) }
								}
							}
						}
						.navigationTitle("Link Application")
						.toolbar {
							ToolbarItem(placement: .cancellationAction) {
								Button("Cancel") { linking = false }
							}
						}
						.task { await session.applications?.start() }
					}
				}
			if application != nil {
				Button("Unlink Application", role: .destructive) { Task { await link(nil) } }.disabled(
					draft.isLocked || busy)
				if !posting.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
					application?.posting.isEmpty == true
				{
					Button("Save Posting to Application") { Task { await savePosting() } }.disabled(
						draft.isLocked || busy)
				}
			}
			if let linkError { Text(verbatim: linkError).foregroundStyle(.red) }
		} header: {
			Text("Job Posting")
		} footer: {
			if let application, !application.posting.isEmpty {
				Text(
					"The posting from the application this resume was made for. The match runs on this device."
				)
			} else {
				Text("For this visit only. Nothing is uploaded: the match runs on this device.")
			}
		}
		.task(id: draft.document?["applicationId"]) { await loadApplication() }
		.task(id: MatchInput(posting: activePosting, changes: draft.changes)) { await match() }
		if reading {
			Section { Label("Reading the posting…", systemImage: "hourglass") }
		} else if let result, !activePosting.isEmpty {
			let total = result.found.count + result.missing.count
			if total == 0 {
				Section { Text("No terms stood out in this posting.") }
			} else {
				Section {
					ProgressView(value: Double(result.found.count), total: Double(total)) {
						Text("\(result.found.count) of \(total) posting terms appear")
					} currentValueLabel: {
						Text("not scored")
					}
				}
				if !result.missing.isEmpty {
					Section("Not in Your Resume · Add Only If True") {
						ForEach(result.missing, id: \.self) { term in
							Menu {
								Text(
									"“\(term.label)” appears \(term.postingCount)× in the posting. If it's part of your experience, add it where it belongs."
								)
								Button("Add to Skills", systemImage: "plus") {
									addToSkills(term.label)
								}
								Button(
									"Not True for Me, Hide It",
									systemImage: "eye.slash"
								) {
									draft.update(
										newStep: true,
										CheckIssue.hideTerm(term.term))
								}
							} label: {
								Label {
									Text(verbatim: term.label).foregroundStyle(
										Color.primary)
								} icon: {
									Image(systemName: "plus.circle")
								}
							}
							.disabled(draft.isLocked)
						}
					}
				}
				if !result.found.isEmpty {
					Section("Already Covered") {
						ForEach(result.found, id: \.self) { term in
							Label {
								Text(verbatim: term.label)
							} icon: {
								Image(systemName: "checkmark").foregroundStyle(.tint)
							}
						}
					}
				}
			}
		}
		if !hidden.isEmpty {
			Section {
				Text("Hidden: \(hidden.joined(separator: ", "))").font(.footnote).foregroundStyle(
					.secondary)
				Button("Show Hidden Terms Again") {
					draft.update(newStep: true, CheckIssue.clear("hiddenTerms"))
				}.disabled(draft.isLocked)
			}
		}
	}

	struct MatchInput: Hashable {
		let posting: String
		let changes: Int
	}

	private var activePosting: String {
		let linked = application?.posting ?? ""
		return (linked.isEmpty ? posting : linked).trimmingCharacters(in: .whitespacesAndNewlines)
	}

	private func loadApplication() async {
		application = nil
		guard let id = draft.document?["applicationId"]?.string, !id.isEmpty,
			let found = try? await renderer.api.json(
				"GET",
				"/applications/\(id.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? id)"
			)
		else { return }
		guard !Task.isCancelled, draft.document?["applicationId"]?.string == id else { return }
		let title = [found["role"]?.string, found["company"]?.string].compactMap { $0 }.filter {
			!$0.isEmpty
		}.joined(separator: " · ")
		application = (title, found["jobDescription"]?.string ?? "")
	}

	private func link(_ id: String?) async {
		busy = true
		defer { busy = false }
		do throws(APIError) {
			try await draft.serverWrite { () async throws(APIError) -> JSONValue? in
				_ = try await renderer.api.json(
					"POST", "/documents/application",
					body: .object([
						"type": .string("resume"), "id": .string(draft.id),
						"applicationId": id.map(JSONValue.string) ?? .null,
					]))
				return nil
			}
			await loadApplication()
			await session.library?.refresh()
			linkError = nil
		} catch { linkError = error.message }
	}

	private func savePosting() async {
		guard let id = draft.document?["applicationId"]?.string, let store = session.applications else {
			return
		}
		busy = true
		defer { busy = false }
		do {
			_ = try await store.api.update(id: id, value: .object(["jobDescription": .string(posting)]))
			await loadApplication()
			await store.refresh()
			linkError = nil
		} catch { linkError = APIError(error).message }
	}

	private func match() async {
		let posting = activePosting
		guard !posting.isEmpty else {
			result = nil
			return
		}
		try? await Task.sleep(for: .milliseconds(300))
		guard !Task.isCancelled, let data = draft.content else { return }
		if result == nil { reading = true }
		defer { reading = false }
		do {
			let resumeText = try await renderer.markdown(data: data)
			let report = try await renderer.core(
				"ats.match",
				.object(["jobDescription": .string(posting), "resumeText": .string(resumeText)]))
			let hidden = Set(hidden)
			var terms: [(Term, Bool)] = []
			for term in report["terms"]?.array ?? [] {
				guard let name = term["term"]?.string, !hidden.contains(name) else { continue }
				let forms =
					(try? await renderer.core("ats.surfaceForms", .object(["term": .string(name)])))?
					.array?
					.compactMap(\.string) ?? []
				let label = Self.asWritten(forms, in: posting) ?? name
				terms.append(
					(
						Term(
							term: name, label: label,
							postingCount: Int(term["jdCount"]?.number ?? 0)),
						(term["resumeCount"]?.number ?? 0) > 0
					))
			}
			guard !Task.isCancelled else { return }
			result = Result(found: terms.filter(\.1).map(\.0), missing: terms.filter { !$0.1 }.map(\.0))
		} catch {
			result = Result(found: [], missing: [])
		}
	}

	/// The first spelling of a term the posting uses, as it writes it ("Figma", not "figma").
	static func asWritten(_ forms: [String], in posting: String) -> String? {
		for form in forms {
			if let range = posting.range(of: form, options: .caseInsensitive) {
				return String(posting[range])
			}
		}
		return nil
	}

	private func addToSkills(_ name: String) {
		draft.update(newStep: true) { data in
			let skill: JSONValue = .object([
				"id": .string(UUID().uuidString.lowercased()), "hidden": .bool(false),
				"icon": .string(""),
				"iconColor": .string(""),
				"name": .string(name), "proficiency": .string(""), "level": .number(0),
				"keywords": .array([]),
			])
			data[path: ["sections", "skills", "items"]] = .array(
				(data[path: ["sections", "skills", "items"]]?.array ?? []) + [skill])
		}
	}
}

// MARK: Parser

/// What a parser reads, as the web's parser view: the rendered PDF's text layer as pdf.js reads it (`ats.extractPdf`),
/// read by the native core's `ats.parse` (the web's ats-pdf engine), with the fields it recognises, the headings it
/// groups lines under, and the lines and fields behind open issues. Runs on the PDF-check engine, beside previews.
private struct ParserView: View {
	let preview: PreviewModel
	let issues: [CheckIssue]
	@State private var parsed: JSONValue?
	@State private var failed = false

	/// Which live checks each field reflects (the web's `FIELD_CODES`).
	static let fieldCodes: [String: [String]] = [
		"name": ["MISSING_NAME"], "email": ["MISSING_EMAIL", "MALFORMED_EMAIL"],
		"phone": ["MISSING_PHONE"],
		"location": ["MISSING_LOCATION"], "links": ["MALFORMED_URL"],
		"sections": [
			"NON_STANDARD_SECTION_TITLE", "NO_VISIBLE_EXPERIENCE", "SECTION_MISSING_FROM_LAYOUT",
		],
		"dates": [
			"EMPTY_PERIOD", "UNPARSEABLE_PERIOD", "UNPARSEABLE_DATE", "REVERSED_PERIOD",
			"FUTURE_DATED_PERIOD",
		],
	]

	var body: some View {
		Section {
			if failed {
				Text("The page's PDF couldn't be read. Edit anything to render it again.")
			} else if let parsed {
				if (parsed["charCount"]?.number ?? 0) == 0 {
					Text("This PDF has no text layer, so a parser reads nothing from it.")
				} else {
					let contact = parsed["contact"] ?? .null
					let dates = parsed["dates"] ?? .null
					let total = Int(dates["total"]?.number ?? 0)
					let unreadable = Int(dates["unreadable"]?.number ?? 0)
					field("Name", "name", contact["nameLine"]?.string ?? "")
					field("Email", "email", strings(contact["emails"]))
					field("Phone", "phone", strings(contact["phones"]))
					field("Location", "location", contact["locationLine"]?.string ?? "")
					field("Links", "links", strings(contact["links"]))
					field(
						"Sections", "sections",
						(parsed["headings"]?.array ?? []).compactMap { $0["text"]?.string }
							.joined(
								separator: ", "))
					field(
						"Dates", "dates",
						total == 0
							? ""
							: unreadable > 0
								? String(
									localized:
										"\(total) found, \(unreadable) unreadable"
								)
								: String(localized: "\(total) found"))
				}
			} else {
				Label("Reading the PDF…", systemImage: "doc.text.magnifyingglass")
			}
		} header: {
			Text("Extracted from the PDF on the page · reading order")
		} footer: {
			if let parsed, (parsed["charCount"]?.number ?? 0) > 0 {
				Text(
					parsed["columns"]?.number == 2
						? "Text layer ✓ · 2 columns" : "Text layer ✓ · 1 column")
			}
		}
		.task(id: preview.revision) { await read() }
		if let parsed {
			ForEach(Array(groups(parsed).enumerated()), id: \.offset) { _, group in
				Section {
					ForEach(Array(group.lines.enumerated()), id: \.offset) { _, line in
						HStack(alignment: .firstTextBaseline) {
							Text(verbatim: line).font(.footnote.monospaced())
							if let issue = issue(on: line) {
								Spacer()
								chip(issue)
							}
						}
					}
				} header: {
					if let heading = group.heading { Text(verbatim: heading) }
				}
			}
		}
	}

	private func strings(_ value: JSONValue?) -> String {
		value?.array?.compactMap(\.string).joined(separator: ", ") ?? ""
	}

	private func field(_ label: LocalizedStringKey, _ id: String, _ value: String) -> some View {
		let issue = issues.first { (Self.fieldCodes[id] ?? []).contains($0.finding.code) }
		return LabeledContent {
			HStack {
				Text(verbatim: value.isEmpty ? String(localized: "not found") : value)
					.foregroundStyle(
						value.isEmpty ? AnyShapeStyle(.orange) : AnyShapeStyle(.secondary)
					)
					.multilineTextAlignment(.trailing)
				if let issue { chip(issue) }
			}
		} label: {
			Text(label)
		}
	}

	private func chip(_ issue: CheckIssue) -> some View {
		Text("issue \(issue.number)").font(.caption2.bold()).padding(.horizontal, 6).background(
			.orange.opacity(0.3), in: .capsule)
	}

	/// Lines under the headings the parser recognised, in the order it reads them.
	private func groups(_ parsed: JSONValue) -> [(heading: String?, lines: [String])] {
		let headings = Dictionary(
			(parsed["headings"]?.array ?? []).compactMap { heading in
				heading["lineIndex"]?.number.map { (Int($0), heading["text"]?.string ?? "") }
			}, uniquingKeysWith: { first, _ in first })
		var groups: [(heading: String?, lines: [String])] = [(nil, [])]
		for (index, line) in (parsed["lines"]?.array ?? []).compactMap(\.string).enumerated() {
			if let heading = headings[index] {
				groups.append((heading, []))
			} else {
				groups[groups.count - 1].lines.append(line)
			}
		}
		return groups.filter { $0.heading != nil || !$0.lines.isEmpty }
	}

	/// The issue whose text shows on a line, such as a link without https:// or an unreadable date.
	private func issue(on line: String) -> CheckIssue? {
		issues.first { issue in
			let value = issue.finding.text("value")
			return value.count > 2 && line.contains(value)
		}
	}

	private func read() async {
		guard let pdf = preview.pdf else { return }
		do {
			let value = try await LocalAtsCheck.parse(pdf: pdf)
			guard !Task.isCancelled else { return }
			parsed = value
			failed = false
		} catch {
			if !Task.isCancelled { failed = true }
		}
	}
}
