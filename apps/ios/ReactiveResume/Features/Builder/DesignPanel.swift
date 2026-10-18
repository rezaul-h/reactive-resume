import ReactiveResumeKit
import SwiftUI

/// Design, as the web's Design panel: Template · Type · Color · Page, then Layout, Advanced (every exact value,
/// custom CSS, reset) and Notes. Letters edit their own type, color and page unless they match their resume.
struct DesignPanel: View {
	let draft: DraftSession
	let origin: String
	let renderer: DocumentRenderer
	@State private var sheet: Sheet?

	enum Sheet: String, Identifiable {
		case templates, typography, layout, styles
		var id: Self { self }
	}

	private var source: DesignSource { DesignSource(draft: draft) }
	private var isLetter: Bool { draft.kind == .letter }
	private var letterLinked: Bool { isLetter && draft.content?["designLinked"]?.bool == true }

	var body: some View {
		Form {
			if draft.isLocked { LockedDesignNotice() }
			if isLetter { LetterMatchSection(draft: draft, api: renderer.api) }
			if !letterLinked {
				TemplateSection(source: source, origin: origin) { sheet = .templates }
				TypeSection(source: source) { sheet = .typography }
				ColorSection(source: source)
				PageSection(source: source)
			}
			if !isLetter {
				LayoutSection(source: source) { sheet = .layout }
				AdvancedSection(source: source, renderer: renderer, open: { sheet = $0 })
				NotesSection(draft: draft)
			}
		}
		.disabled(draft.isLocked)
		.sheet(item: $sheet) { sheet in
			switch sheet {
			case .templates: TemplateGallery(source: source, origin: origin)
			case .typography: TypographySheet(source: source)
			case .layout: LayoutSheet(source: source)
			case .styles: CustomStylesSheet(source: source, renderer: renderer)
			}
		}
	}
}

private struct LockedDesignNotice: View {
	var body: some View {
		Section { Label("This document is locked. Unlock it to change its design.", systemImage: "lock.fill") }
	}
}

// MARK: Letter

private struct LetterMatchSection: View {
	let draft: DraftSession
	let api: DocumentAPI
	@Environment(Router.self) private var router
	@State private var working = false
	@State private var failed = false

	private var linked: Bool { draft.content?["designLinked"]?.bool == true }
	private var resumeID: String? { draft.content?["sourceResumeId"]?.string }

	var body: some View {
		Section {
			if let resumeID {
				// A server change, as on the web: the letter takes (or keeps a copy of) the resume's design at once.
				Toggle("Match the Resume", isOn: Binding { linked } set: { setLinked($0) })
					.disabled(working)
				if linked {
					Button("Change the Resume's Design", systemImage: "paintpalette") {
						router.push(.document(kind: .resume, id: resumeID, name: ""))
					}
				}
			} else {
				Text("Choose a resume in Write to match its design. Until then, the letter has its own.")
					.foregroundStyle(.secondary)
			}
		} header: {
			Text("Matching the Resume")
		} footer: {
			if failed {
				Label("Couldn't change the design. Try again.", systemImage: "exclamationmark.triangle")
			} else if linked {
				Text("Template, type and colors follow the resume, so the pair always matches.")
			} else {
				Text("The letter keeps a design of its own.")
			}
		}
	}

	private func setLinked(_ value: Bool) {
		working = true
		failed = false
		Task {
			do { try await draft.updateLetter(["designLinked": .bool(value)], api: api) } catch { failed = true }
			working = false
		}
	}
}

// MARK: Template

private struct TemplateSection: View {
	let source: DesignSource
	let origin: String
	let browse: () -> Void

	var body: some View {
		let current = TemplateCatalog.named(source.value("template")?.string)
		Section("Template") {
			Button(action: browse) {
				HStack(spacing: 12) {
					TemplateThumbnail(id: current?.id ?? "onyx", origin: origin)
						.frame(width: 56)
					VStack(alignment: .leading, spacing: 2) {
						Text(verbatim: current?.name ?? "—").foregroundStyle(Color.primary)
						if let current { Text(TemplateTags(template: current).text).font(.footnote).foregroundStyle(Color.secondary) }
					}
					Spacer()
					Image(systemName: "square.grid.2x2").foregroundStyle(.tint)
				}
			}
			.accessibilityLabel(Text("Change Template"))
			if !source.draft.isLetter, let current, current.columns == 2 { SidebarControls(source: source, template: current) }
		}
	}
}

struct TemplateTags {
	let template: TemplateCatalog.Template

	var text: String {
		[template.columns == 1 ? String(localized: "One column") : String(localized: "Two columns"), template.atsSafe ? String(localized: "ATS-safe") : nil]
			.compactMap { $0 }
			.joined(separator: " · ")
	}
}

struct TemplateThumbnail: View {
	let id: String
	let origin: String

	var body: some View {
		AsyncImage(url: TemplateCatalog.imageURL(id, origin: origin)) { image in
			image.resizable().scaledToFill()
		} placeholder: {
			Color.white
		}
		.aspectRatio(1 / 1.414, contentMode: .fit)
		.clipShape(.rect(cornerRadius: 6, style: .continuous))
		.overlay(RoundedRectangle(cornerRadius: 6, style: .continuous).stroke(.separator, lineWidth: 0.5))
	}
}

/// Two-column templates: the sidebar's side and width.
private struct SidebarControls: View {
	let source: DesignSource
	let template: TemplateCatalog.Template

	private var side: Binding<String> {
		Binding {
			if let chosen = source.value("layout", "sidebarSide")?.string { return chosen }
			let own = template.sidebarSide ?? "left"
			let locale = source.value("page", "locale")?.string ?? "en-US"
			let rtl = ["ar", "fa", "he"].contains(String(locale.prefix(2)))
			return rtl ? (own == "left" ? "right" : "left") : own
		} set: { value in
			source.write("sidebarSide", discrete: true) { $0[path: ["layout", "sidebarSide"]] = .string(value) }
		}
	}

	var body: some View {
		Picker("Sidebar", selection: side) {
			Text("Left").tag("left")
			Text("Right").tag("right")
		}
		.pickerStyle(.segmented)
		let width = source.number("layout", "sidebarWidth", default: 35)
		LabeledContent {
			Text("\(Int(width.wrappedValue.rounded()))%").monospacedDigit().foregroundStyle(.secondary)
		} label: {
			Text("Sidebar Width")
		}
		// Continuous (a 1% step draws 40 tick marks); whole percents are stored.
		Slider(value: Binding { width.wrappedValue } set: { width.wrappedValue = $0.rounded() }, in: 10...50) { Text("Sidebar Width") }
	}
}

private struct TemplateGallery: View {
	let source: DesignSource
	let origin: String
	@State private var filter = Filter.all
	@Namespace private var zoom
	@Environment(\.dismiss) private var dismiss
	@Environment(\.dynamicTypeSize) private var typeSize

	enum Filter: String, CaseIterable, Identifiable {
		case all, one, two, ats
		var id: Self { self }
		var title: LocalizedStringKey {
			switch self {
			case .all: "All"
			case .one: "One column"
			case .two: "Two columns"
			case .ats: "ATS-safe"
			}
		}

		func matches(_ template: TemplateCatalog.Template) -> Bool {
			switch self {
			case .all: true
			case .one: template.columns == 1
			case .two: template.columns == 2
			case .ats: template.atsSafe
			}
		}
	}

	var body: some View {
		let current = source.value("template")?.string
		let shown = TemplateCatalog.all.filter(filter.matches)
		NavigationStack {
			ScrollView {
				LazyVGrid(columns: typeSize.isAccessibilitySize ? [GridItem()] : [GridItem(.adaptive(minimum: 150), spacing: 16)], spacing: 20) {
					ForEach(shown) { template in
						NavigationLink(value: template) {
							VStack(alignment: .leading, spacing: 6) {
								TemplateThumbnail(id: template.id, origin: origin)
									.overlay(alignment: .topTrailing) {
										if template.id == current {
											Image(systemName: "checkmark.circle.fill")
												.font(.title3)
												.symbolRenderingMode(.multicolor)
												.padding(6)
										}
									}
									.overlay(RoundedRectangle(cornerRadius: 6, style: .continuous).stroke(.tint, lineWidth: template.id == current ? 3 : 0))
									.matchedTransitionSource(id: template.id, in: zoom)
								Text(verbatim: template.name).font(.subheadline.weight(.medium)).foregroundStyle(Color.primary)
								Text(TemplateTags(template: template).text).font(.caption).foregroundStyle(Color.secondary)
							}
						}
						.buttonStyle(.plain)
						.accessibilityAddTraits(template.id == current ? .isSelected : [])
					}
				}
				.padding()
			}
			.safeAreaInset(edge: .top) {
				Picker("Show Templates", selection: $filter) {
					ForEach(Filter.allCases) { Text($0.title).tag($0) }
				}
				.pickerStyle(.segmented)
				.padding(.horizontal)
				.padding(.bottom, 8)
			}
			.navigationTitle("Templates")
			.navigationSubtitle(Text("\(shown.count) of \(TemplateCatalog.all.count) shown"))
			.navigationBarTitleDisplayMode(.inline)
			.navigationDestination(for: TemplateCatalog.Template.self) { template in
				TemplatePreview(template: template, origin: origin, isCurrent: template.id == current) {
					source.write("template", discrete: true) { $0["template"] = .string(template.id) }
					dismiss()
				}
				.navigationTransition(.zoom(sourceID: template.id, in: zoom))
			}
			.toolbar {
				ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
			}
		}
		.sensoryFeedback(.selection, trigger: filter)
	}
}

private struct TemplatePreview: View {
	let template: TemplateCatalog.Template
	let origin: String
	let isCurrent: Bool
	let apply: () -> Void

	var body: some View {
		ScrollView {
			TemplateThumbnail(id: template.id, origin: origin)
				.shadow(color: .black.opacity(0.12), radius: 12, y: 4)
				.padding()
			Text(TemplateTags(template: template).text).foregroundStyle(.secondary)
		}
		.navigationTitle(Text(verbatim: template.name))
		.navigationBarTitleDisplayMode(.inline)
		.safeAreaInset(edge: .bottom) {
			Button(action: apply) {
				Text(isCurrent ? "Current Template" : "Use This Template").frame(maxWidth: .infinity)
			}
			.buttonStyle(.glassProminent)
			.controlSize(.large)
			.disabled(isCurrent)
			.padding()
		}
		.sensoryFeedback(.success, trigger: isCurrent)
	}
}

// MARK: Type

private struct TypeSection: View {
	let source: DesignSource
	let custom: () -> Void

	var body: some View {
		let pairing = DesignPresets.fontPairing(source.metadata)
		Section {
			ForEach(DesignPresets.fontPairings) { option in
				Button {
					source.write("pairing", discrete: true) { DesignPresets.applyFontPairing(&$0, option.id) }
				} label: {
					HStack {
						VStack(alignment: .leading, spacing: 2) {
							Text(verbatim: option.label).foregroundStyle(Color.primary)
							Text(verbatim: option.heading == option.body ? option.heading : "\(option.heading) + \(option.body)")
								.font(.footnote)
								.foregroundStyle(Color.secondary)
						}
						Spacer()
						if pairing == option.id { Image(systemName: "checkmark").foregroundStyle(.tint) }
					}
				}
				.accessibilityAddTraits(pairing == option.id ? .isSelected : [])
			}
			Button(action: custom) {
				HStack {
					VStack(alignment: .leading, spacing: 2) {
						Text("Custom").foregroundStyle(Color.primary)
						Text(pairing == nil ? familiesLabel : String(localized: "Any font"))
							.font(.footnote)
							.foregroundStyle(Color.secondary)
					}
					Spacer()
					if pairing == nil { Image(systemName: "checkmark").foregroundStyle(.tint) }
					Image(systemName: "chevron.forward").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
				}
			}
			TextSizeRow(source: source)
			Picker("Density", selection: Binding {
				DesignPresets.density(source.metadata)
			} set: { value in
				if let value { source.write("density", discrete: true) { DesignPresets.applyDensity(&$0, value) } }
			}) {
				Text("Compact").tag(Optional("compact"))
				Text("Normal").tag(Optional("normal"))
				Text("Roomy").tag(Optional("roomy"))
			}
			.pickerStyle(.segmented)
		} header: {
			Text("Type")
		} footer: {
			Text("Text size 10–11 pt is recommended.")
		}
	}

	private var familiesLabel: String {
		let heading = source.value("typography", "heading", "fontFamily")?.string ?? ""
		let body = source.value("typography", "body", "fontFamily")?.string ?? ""
		return heading == body ? heading : "\(heading) + \(body)"
	}
}

private struct TextSizeRow: View {
	let source: DesignSource

	var body: some View {
		let size = source.value("typography", "body", "fontSize")?.number ?? 10
		VStack(alignment: .leading) {
			LabeledContent("Text Size") {
				Text("\(size.formatted()) pt").monospacedDigit()
			}
			Slider(value: Binding {
				min(DesignPresets.textSize.upperBound, max(DesignPresets.textSize.lowerBound, size))
			} set: { value in
				source.write("size") { DesignPresets.applyTextSize(&$0, value) }
			}, in: DesignPresets.textSize, step: DesignPresets.textSizeStep) {
				Text("Text Size")
			}
		}
	}
}

// MARK: Color

private struct ColorSection: View {
	let source: DesignSource
	@State private var typed: String?
	@Environment(\.dynamicTypeSize) private var typeSize

	private var currentHex: String {
		guard let (r, g, b, _) = source.value("design", "colors", "primary")?.string.flatMap(DesignPresets.channels(rgba:)) else { return "#000000" }
		return DesignPresets.hex(r, g, b)
	}

	var body: some View {
		let hex = typed ?? currentHex
		let parsed = DesignPresets.channels(hex: hex)
		let shown = parsed ?? DesignPresets.channels(hex: currentHex) ?? (0, 0, 0)
		let ratio = DesignPresets.contrastOnWhite(shown.0, shown.1, shown.2)
		let tooLight = parsed != nil && ratio < 4.5
		Section {
			LazyVGrid(columns: Array(repeating: GridItem(.flexible()), count: typeSize.isAccessibilitySize ? 4 : 8)) {
				ForEach(DesignPresets.accents, id: \.hex) { accent in
					let selected = accent.hex == currentHex
					Button {
						typed = nil
						setAccent(accent.hex, discrete: true)
					} label: {
						Circle()
							.fill(Color(hex: accent.hex))
							.padding(selected ? 4 : 0)
							.overlay(Circle().stroke(selected ? Color(hex: accent.hex) : .clear, lineWidth: 2))
							.frame(minWidth: 32, minHeight: 32)
					}
					.buttonStyle(.plain)
					.accessibilityLabel(Text(verbatim: accent.label))
					.accessibilityAddTraits(selected ? .isSelected : [])
				}
			}
			.padding(.vertical, 4)
			ColorPicker("Accent", selection: source.color("design", "colors", "primary"), supportsOpacity: false)
			LabeledContent("Hex") {
				HStack {
					TextField("Hex", text: Binding { hex } set: { value in
						typed = value
						if DesignPresets.channels(hex: value) != nil { setAccent(value, discrete: false) }
					})
					.font(.body.monospaced())
					.textInputAutocapitalization(.characters)
					.autocorrectionDisabled()
					.multilineTextAlignment(.trailing)
					.onSubmit { typed = nil }
					Text(verbatim: String(format: "%.1f:1", ratio))
						.font(.footnote.monospaced())
						.foregroundStyle(tooLight ? AnyShapeStyle(.orange) : AnyShapeStyle(.secondary))
				}
			}
			if tooLight {
				Label("Too light for headings on white. It may be hard to read and print faintly.", systemImage: "circle.lefthalf.filled")
					.foregroundStyle(.orange)
				Button("Use a Darker Shade") {
					typed = nil
					setAccent(DesignPresets.darkenForWhite(shown.0, shown.1, shown.2), discrete: true)
				}
			}
		} header: {
			Text("Color")
		} footer: {
			Text("Accent is used for headings, icons and the header band. Body text stays near-black for print and ATS.")
		}
	}

	private func setAccent(_ hex: String, discrete: Bool) {
		guard let (r, g, b) = DesignPresets.channels(hex: hex) else { return }
		source.write("accent", discrete: discrete) { $0[path: ["design", "colors", "primary"]] = .string(DesignPresets.rgba(r, g, b)) }
	}
}

extension Color {
	init(hex: String) {
		let (r, g, b) = DesignPresets.channels(hex: hex) ?? (0, 0, 0)
		self.init(.sRGB, red: r / 255, green: g / 255, blue: b / 255)
	}
}

// MARK: Page

private struct PageSection: View {
	let source: DesignSource

	var body: some View {
		Section {
			Picker("Paper", selection: source.string("page", "format", default: "a4")) {
				Text("Letter").tag("letter")
				Text(verbatim: "A4").tag("a4")
				Text("Free-form").tag("free-form")
			}
			.pickerStyle(.segmented)
			Picker("Language", selection: source.string("page", "locale", default: "en-US")) {
				ForEach(ResumeLocales.all, id: \.self) { code in Text(verbatim: ResumeLocales.name(code)).tag(code) }
			}
			Picker("Margins", selection: Binding {
				DesignPresets.margins(source.metadata)
			} set: { value in
				if let value { source.write("margins", discrete: true) { DesignPresets.applyMargins(&$0, value) } }
			}) {
				Text("Narrow").tag(Optional("narrow"))
				Text("Normal").tag(Optional("normal"))
				Text("Wide").tag(Optional("wide"))
			}
			.pickerStyle(.segmented)
			Toggle(isOn: source.bool("page", "hideIcons", inverted: true)) {
				Text("Icons in Contact Line")
				Text("Also shows the icons on skills, profiles and interests.")
			}
			Toggle("Underline Links", isOn: source.bool("page", "hideLinkUnderline", inverted: true))
		} header: {
			Text("Page")
		} footer: {
			Text("Language changes section titles and date words only, not your content.")
		}
	}
}

// MARK: Layout

private struct LayoutSection: View {
	let source: DesignSource
	let arrange: () -> Void

	var body: some View {
		let pages = source.value("layout", "pages")?.array?.count ?? 0
		Section("Layout") {
			Button(action: arrange) {
				LabeledContent {
					Text("\(pages) pages").foregroundStyle(.secondary)
				} label: {
					Label("Arrange Sections", systemImage: "rectangle.split.2x1")
				}
			}
		}
	}
}

// MARK: Advanced

private struct AdvancedSection: View {
	let source: DesignSource
	let renderer: DocumentRenderer
	let open: (DesignPanel.Sheet) -> Void
	@State private var expanded = false

	var body: some View {
		Section {
			DisclosureGroup("Advanced", isExpanded: $expanded) {
				Picker("Date Format", selection: source.string("page", "dateFormat", default: "short")) {
					Text(verbatim: "Mar 2022").tag("short")
					Text(verbatim: "March 2022").tag("long")
					Text(verbatim: "03/2022").tag("numeric")
					Text(verbatim: "2022-03").tag("iso")
				}
				Button { open(.typography) } label: { Label("Typography", systemImage: "textformat") }
				Button { open(.styles) } label: { Label("Custom Styles", systemImage: "curlybraces") }
				ColorPicker("Primary Color", selection: source.color("design", "colors", "primary"))
				ColorPicker("Text Color", selection: source.color("design", "colors", "text"))
				ColorPicker("Background Color", selection: source.color("design", "colors", "background"))
				Picker("Level", selection: source.string("design", "level", "type", default: "circle")) {
					Text("Hidden").tag("hidden")
					Text("Circle").tag("circle")
					Text("Square").tag("square")
					Text("Rectangle").tag("rectangle")
					Text("Full Rectangle").tag("rectangle-full")
					Text("Progress Bar").tag("progress-bar")
					Text("Icon").tag("icon")
				}
				NumberRow(label: "Margin (Horizontal)", value: source.number("page", "marginX"), range: 0...100, step: 1, unit: "pt")
				NumberRow(label: "Margin (Vertical)", value: source.number("page", "marginY"), range: 0...100, step: 1, unit: "pt")
				NumberRow(label: "Spacing (Horizontal)", value: source.number("page", "gapX"), range: 0...100, step: 1, unit: "pt")
				NumberRow(label: "Spacing (Vertical)", value: source.number("page", "gapY"), range: 0...100, step: 1, unit: "pt")
				Toggle("Hide Section Icons", isOn: source.bool("page", "hideSectionIcons"))
				Button("Reset Design Defaults", systemImage: "arrow.counterclockwise") {
					Task {
						guard let defaults = try? await renderer.core("resume.defaults", .object([:]))["metadata"] else { return }
						source.write("reset", discrete: true) { DesignPresets.reset(&$0, defaults: defaults) }
					}
				}
			}
		} footer: {
			if expanded { Text("Reset keeps paper, language, date format, section placement and custom styles. Undo brings the design back.") }
		}
	}
}

/// A number with its unit, typed exactly or stepped.
struct NumberRow: View {
	let label: LocalizedStringKey
	let value: Binding<Double>
	let range: ClosedRange<Double>
	let step: Double
	let unit: String

	var body: some View {
		LabeledContent(label) {
			HStack {
				TextField(label, value: Binding { value.wrappedValue } set: { value.wrappedValue = min(range.upperBound, max(range.lowerBound, $0)) }, format: .number)
					.keyboardType(.decimalPad)
					.multilineTextAlignment(.trailing)
					.monospacedDigit()
					.frame(minWidth: 44)
				Text(verbatim: unit).foregroundStyle(.secondary)
				Stepper(label, value: value, in: range, step: step).labelsHidden()
			}
		}
	}
}

// MARK: Notes

/// Private notes (`metadata.notes`, HTML). Plain paragraphs edit here; anything with formatting stays read-only
/// until the rich-text editor lands, so nothing is lost.
private struct NotesSection: View {
	let draft: DraftSession

	var body: some View {
		let html = draft.content?[path: ["metadata", "notes"]]?.string ?? ""
		Section {
			if LetterText.isPlain(html) {
				TextField("Notes", text: Binding {
					LetterText.text(fromHTML: html)
				} set: { value in
					draft.update(coalesceKey: "notes") { $0[path: ["metadata", "notes"]] = .string(value.isEmpty ? "" : LetterText.html(fromText: value)) }
				}, axis: .vertical)
				.lineLimit(4...)
			} else {
				FormattedTextNotice(text: LetterText.text(fromHTML: html))
			}
		} header: {
			Text("Notes")
		} footer: {
			Text("Keep private notes about this resume here. Nobody else can see them.")
		}
	}
}

/// A field with formatting this editor can't keep yet: shown, not edited.
struct FormattedTextNotice: View {
	let text: String

	var body: some View {
		Text(verbatim: text).textSelection(.enabled)
		Label("Formatting editing coming soon. Edit this field on the web to keep its formatting.", systemImage: "textformat")
			.font(.footnote)
			.foregroundStyle(.secondary)
	}
}

extension DraftSession {
	var isLetter: Bool { kind == .letter }
}
