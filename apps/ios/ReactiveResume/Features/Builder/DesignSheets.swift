import ReactiveResumeKit
import SwiftUI

// MARK: Typography (exact values)

/// Every typography value, as the web's Advanced → Typography: family, weights, size and line height for body and
/// headings, and hyphenation.
struct TypographySheet: View {
	let source: DesignSource
	@Environment(\.dismiss) private var dismiss

	var body: some View {
		NavigationStack {
			Form {
				group("body", title: "Body")
				group("heading", title: "Heading")
				Section {
					Toggle("Hyphenation", isOn: source.bool("typography", "hyphenation"))
				} footer: {
					Text("Breaks long words between syllables, using the language set in Page.")
				}
			}
			.disabled(source.isLocked)
			.navigationTitle("Typography")
			.navigationBarTitleDisplayMode(.inline)
			.toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
		}
		.presentationDetents([.medium, .large])
	}

	private func group(_ key: String, title: LocalizedStringKey) -> some View {
		let family = source.value("typography", key, "fontFamily")?.string ?? ""
		let weights = source.value("typography", key, "fontWeights")?.array?.compactMap(\.string) ?? []
		let available = FontCatalog.weights[family] ?? ["400", "700"]
		return Section(title) {
			NavigationLink {
				FontFamilyList(selection: family) { picked in
					source.write("\(key).fontFamily", discrete: true) { metadata in
						metadata[path: ["typography", key, "fontFamily"]] = .string(picked)
						if let next = FontCatalog.defaultWeights(for: picked, heading: key == "heading") {
							metadata[path: ["typography", key, "fontWeights"]] = .array(next.map(JSONValue.string))
						}
					}
				}
			} label: {
				LabeledContent("Font Family", value: family)
			}
			if key == "heading" {
				Picker("Font Weight", selection: Binding { weights.first ?? "400" } set: { weight in
					source.write("heading.fontWeights", discrete: true) { $0[path: ["typography", "heading", "fontWeights"]] = .array([.string(weight)]) }
				}) {
					ForEach(available, id: \.self) { Text(verbatim: $0).tag($0) }
				}
			} else {
				Menu {
					ForEach(available, id: \.self) { weight in
						Toggle(isOn: Binding { weights.contains(weight) } set: { on in
							let next = on ? weights + [weight] : weights.filter { $0 != weight }
							// At least one weight stays, as on the web.
							guard !next.isEmpty else { return }
							let sorted = next.sorted { Int($0) ?? 0 < Int($1) ?? 0 }
							source.write("body.fontWeights", discrete: true) { $0[path: ["typography", "body", "fontWeights"]] = .array(sorted.map(JSONValue.string)) }
						}) { Text(verbatim: weight) }
					}
				} label: {
					LabeledContent("Font Weights", value: weights.joined(separator: ", "))
				}
			}
			NumberRow(label: "Font Size", value: source.number("typography", key, "fontSize", default: 10), range: 6...24, step: 0.5, unit: "pt")
			NumberRow(label: "Line Height", value: source.number("typography", key, "lineHeight", default: 1.5), range: 0.5...4, step: 0.05, unit: "×")
		}
	}
}

private struct FontFamilyList: View {
	let selection: String
	let pick: (String) -> Void
	@State private var query = ""
	@Environment(\.dismiss) private var dismiss

	var body: some View {
		let shown = query.isEmpty ? FontCatalog.families : FontCatalog.families.filter { $0.localizedCaseInsensitiveContains(query) }
		List(shown, id: \.self) { family in
			Button {
				pick(family)
				dismiss()
			} label: {
				HStack {
					Text(verbatim: family).foregroundStyle(Color.primary)
					Spacer()
					if family == selection { Image(systemName: "checkmark").foregroundStyle(.tint) }
				}
			}
		}
		.searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always))
		.navigationTitle("Font Family")
		.navigationBarTitleDisplayMode(.inline)
	}
}

// MARK: Layout (pages and section placement)

/// Which sections print on which page and column, as the web's Advanced → Layout: reorder within a column (drag),
/// move between pages and columns (menu), add and remove pages, and full-width pages.
struct LayoutSheet: View {
	let source: DesignSource
	@Environment(\.dismiss) private var dismiss

	private var pages: [JSONValue] { source.value("layout", "pages")?.array ?? [] }
	private var oneColumn: Bool { TemplateCatalog.named(source.value("template")?.string)?.columns == 1 }

	var body: some View {
		NavigationStack {
			List {
				ForEach(pages.indices, id: \.self) { index in
					let page = pages[index]
					let fullWidth = page["fullWidth"]?.bool == true
					Section {
						Toggle("Full Width", isOn: Binding { fullWidth } set: { setFullWidth(index, $0) })
						column(index, "main", title: fullWidth || oneColumn ? "Sections" : "Main Column")
						if !fullWidth, !oneColumn { column(index, "sidebar", title: "Sidebar") }
					} header: {
						HStack {
							Text("Page \(index + 1)")
							Spacer()
							if pages.count > 1 {
								Button("Remove Page \(index + 1)", systemImage: "trash", role: .destructive) { removePage(index) }
									.labelStyle(.iconOnly)
							}
						}
					}
				}
				Section {
					Button("Add Page", systemImage: "plus") {
						edit { pages in pages.append(.object(["fullWidth": .bool(false), "main": .array([]), "sidebar": .array([])])) }
					}
				} footer: {
					Text("Hold and drag a section to reorder it. Use its menu to move it to another column or page. Removing a page moves its sections to the first page.")
				}
			}
			.disabled(source.isLocked)
			.navigationTitle("Arrange Sections")
			.navigationBarTitleDisplayMode(.inline)
			.toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
		}
	}

	@ViewBuilder private func column(_ page: Int, _ column: String, title: LocalizedStringKey) -> some View {
		let ids = pages[page][column]?.array?.compactMap(\.string) ?? []
		Text(title).font(.footnote.weight(.semibold)).foregroundStyle(.secondary)
		if ids.isEmpty {
			Text("No sections").foregroundStyle(.tertiary)
		}
		ForEach(ids, id: \.self) { id in
			HStack {
				Image(systemName: "line.3.horizontal").foregroundStyle(.tertiary).accessibilityHidden(true)
				Text(verbatim: SectionNames.title(id, in: source.draft.content ?? .null))
				Spacer()
				Menu {
					ForEach(pages.indices, id: \.self) { target in
						let full = pages[target]["fullWidth"]?.bool == true
						Button("Page \(target + 1), Main Column") { move(id, from: (page, column), to: (target, "main")) }
							.disabled(target == page && column == "main")
						if !full, !oneColumn {
							Button("Page \(target + 1), Sidebar") { move(id, from: (page, column), to: (target, "sidebar")) }
								.disabled(target == page && column == "sidebar")
						}
					}
					Button("New Page", systemImage: "plus") { moveToNewPage(id, from: (page, column)) }
				} label: {
					Label("Move To", systemImage: "arrow.up.and.down.and.arrow.left.and.right").labelStyle(.iconOnly)
				}
			}
		}
		.onMove { from, to in
			edit { pages in
				var items = pages[page][column]?.array ?? []
				items.move(fromOffsets: from, toOffset: to)
				pages[page][column] = .array(items)
			}
		}
	}

	private func edit(_ change: (inout [JSONValue]) -> Void) {
		source.write("layout.pages", discrete: true) { metadata in
			var pages = metadata[path: ["layout", "pages"]]?.array ?? []
			change(&pages)
			metadata[path: ["layout", "pages"]] = .array(pages)
		}
	}

	private func setFullWidth(_ index: Int, _ on: Bool) {
		edit { pages in
			pages[index]["fullWidth"] = .bool(on)
			// Full-width pages print no sidebar: its sections move to the main column.
			if on {
				pages[index]["main"] = .array((pages[index]["main"]?.array ?? []) + (pages[index]["sidebar"]?.array ?? []))
				pages[index]["sidebar"] = .array([])
			}
		}
	}

	private func removePage(_ index: Int) {
		edit { pages in
			guard pages.count > 1 else { return }
			let target = index == 0 ? 1 : 0
			for column in ["main", "sidebar"] {
				pages[target][column] = .array((pages[target][column]?.array ?? []) + (pages[index][column]?.array ?? []))
			}
			pages.remove(at: index)
		}
	}

	private func move(_ id: String, from: (Int, String), to: (Int, String)) {
		edit { pages in
			pages[from.0][from.1] = .array((pages[from.0][from.1]?.array ?? []).filter { $0 != .string(id) })
			pages[to.0][to.1] = .array((pages[to.0][to.1]?.array ?? []) + [.string(id)])
		}
	}

	private func moveToNewPage(_ id: String, from: (Int, String)) {
		edit { pages in
			pages[from.0][from.1] = .array((pages[from.0][from.1]?.array ?? []).filter { $0 != .string(id) })
			pages.append(.object(["fullWidth": .bool(false), "main": .array([.string(id)]), "sidebar": .array([])]))
		}
	}
}

/// A section's printed name: the title the author gave it, else its type's name.
enum SectionNames {
	static func title(_ id: String, in data: JSONValue) -> String {
		let given: String?
		let type: String
		if id == "summary" {
			given = data[path: ["summary", "title"]]?.string
			type = "summary"
		} else if let section = data[path: ["sections", id]] {
			given = section["title"]?.string
			type = id
		} else if let custom = data["customSections"]?.array?.first(where: { $0["id"]?.string == id }) {
			given = custom["title"]?.string
			type = custom["type"]?.string ?? ""
		} else {
			return id
		}
		if let given, !given.trimmingCharacters(in: .whitespaces).isEmpty { return given }
		return defaultName(type)
	}

	static func defaultName(_ type: String) -> String {
		switch type {
		case "summary": String(localized: "Summary")
		case "profiles": String(localized: "Profiles")
		case "experience": String(localized: "Experience")
		case "education": String(localized: "Education")
		case "projects": String(localized: "Projects")
		case "skills": String(localized: "Skills")
		case "languages": String(localized: "Languages")
		case "interests": String(localized: "Interests")
		case "awards": String(localized: "Awards")
		case "certifications": String(localized: "Certifications")
		case "publications": String(localized: "Publications")
		case "volunteer": String(localized: "Volunteering")
		case "references": String(localized: "References")
		default: String(localized: "Custom Section")
		}
	}
}

// MARK: Custom styles (semantic CSS)

/// The resume's stylesheet, compiled by the native core as on the web; errors list under the editor and the PDF
/// ignores the stylesheet until they're fixed.
struct CustomStylesSheet: View {
	let source: DesignSource
	let renderer: DocumentRenderer
	/// Errors that stop the stylesheet applying (the web's fatal diagnostics), and the rest (its editor's underlines).
	@State private var errors: [String] = []
	@State private var problems: [String] = []
	@Environment(\.dismiss) private var dismiss

	private var stored: JSONValue { source.value("stylesheet", "source") ?? .object(["languageVersion": .number(1), "text": .string("")]) }

	/// Stylesheets saved before the version moved out of the text start with `@version 1;`: hidden here, dropped by
	/// the first edit (the compiler ignores it either way).
	private var text: String {
		(stored["text"]?.string ?? "").replacingOccurrences(of: #"^\s*@version\s+\d+\s*;[ \t]*\r?\n?"#, with: "", options: .regularExpression)
	}

	var body: some View {
		NavigationStack {
			Form {
				Section {
					StylesheetEditor(text: Binding { text } set: { next in
						guard next != text else { return }
						let version = stored["languageVersion"] ?? .number(1)
						source.write("stylesheet") {
							$0["stylesheet"] = .object(["mode": .string("semantic"), "source": .object(["languageVersion": version, "text": .string(next)])])
						}
					}, data: source.draft.content ?? .object([:])) { snapshot in
						let result = try await renderer.core("stylesheet.compile", .object(["languageVersion": stored["languageVersion"] ?? .number(1), "text": .string(snapshot)]))
						return result["fatal"]?.bool != true && !(result["diagnostics"]?.array ?? []).contains { $0["severity"]?.string == "error" }
					}
				} footer: {
					Text("PDF styles support a subset of CSS. Rotation, dashed and dotted borders, and some layout properties are ignored.")
				}
				if !problems.isEmpty {
					Section("Problems") {
						ForEach(problems, id: \.self) { problem in Label { Text(verbatim: problem) } icon: { Image(systemName: "exclamationmark.circle") } }
					}
				}
				if !errors.isEmpty {
					Section {
						ForEach(errors, id: \.self) { Text(verbatim: $0) }
					} header: {
						Label("Custom styles aren't applied. Fix these errors to apply them:", systemImage: "exclamationmark.triangle")
							.foregroundStyle(.red)
							.textCase(nil)
					}
				}
			}
			.disabled(source.isLocked)
			.navigationTitle("Custom Styles")
			.navigationBarTitleDisplayMode(.inline)
			.toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
			.task(id: text) { await compile() }
		}
	}

	private func compile() async {
		try? await Task.sleep(for: .milliseconds(180))
		guard !Task.isCancelled else { return }
		let input: JSONValue = .object(["languageVersion": stored["languageVersion"] ?? .number(1), "text": .string(text)])
		let result: JSONValue
		do { result = try await renderer.core("stylesheet.compile", input) }
		catch { if !Task.isCancelled { errors = [String(localized: "Could not validate stylesheet. Try again.")] }; return }
		guard !Task.isCancelled else { return }
		let fatalCodes: Set<String> = ["RESOURCE_LIMIT", "UNSUPPORTED_VERSION"]
		let diagnostics = result["diagnostics"]?.array ?? []
		errors = diagnostics.filter { fatalCodes.contains($0["code"]?.string ?? "") }.compactMap { $0["message"]?.string }
		problems = diagnostics.filter { !fatalCodes.contains($0["code"]?.string ?? "") }.compactMap { $0["message"]?.string }
	}
}
