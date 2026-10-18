import ReactiveResumeKit
import SwiftUI

struct ResumeWritePanel: View {
	let draft: DraftSession
	var focusRequest: WriteFocus.Request?
	@State private var selected: WriteSelection?
	@State private var recentlyAdded: Set<String> = []
	@State private var moveFeedback = 0
	@State private var jumpError = false
	@Environment(\.horizontalSizeClass) private var sizeClass
	private var data: JSONValue { draft.content ?? .object([:]) }
	private var rows: [ResumeWriteModel.Row] { ResumeWriteModel.outline(data, recentlyAdded: recentlyAdded) }

	var body: some View {
		presentation
			.sensoryFeedback(.selection, trigger: moveFeedback)
			.onChange(of: focusRequest, initial: true) { _, request in
				if let request { jump(request.path) }
			}
			.alert("This field is no longer available", isPresented: $jumpError) { Button("OK", role: .cancel) {} }
	}

	@ViewBuilder private var presentation: some View {
		if sizeClass == .regular {
			outline.inspector(isPresented: Binding(get: { selected != nil }, set: { if !$0 { selected = nil } })) {
				if let selected { detail(selected).inspectorColumnWidth(min: 320, ideal: 420, max: 600) }
			}
		} else {
			outline.sheet(item: $selected) { selection in detail(selection) }
		}
	}

	private var outline: some View {
		List {
			if draft.isLocked { Label("This resume is locked and cannot be updated.", systemImage: "lock.fill") }
			Section {
				Button { selected = WriteSelection(kind: .basics) } label: {
					Label { VStack(alignment: .leading) { Text("Basics"); Text(data[path: ["basics", "name"]]?.string ?? "").font(.caption).foregroundStyle(Color.secondary) } } icon: { Image(systemName: "person.crop.rectangle") }
				}
				Button("Picture", systemImage: "person.crop.square") { selected = WriteSelection(kind: .picture) }
			}
			Section {
				ForEach(rows) { row in
					Button { selected = WriteSelection(kind: .section, sectionID: row.id) } label: {
						HStack {
							VStack(alignment: .leading) {
								Text(ResumeWriteModel.title(data, id: row.id)).foregroundStyle(Color.primary)
								Text("Page \(row.page + 1) · \(row.column == "sidebar" ? String(localized: "Sidebar") : String(localized: "Main"))").font(.caption).foregroundStyle(Color.secondary)
							}
							Spacer()
							if ResumeWriteModel.section(data, id: row.id)?["hidden"]?.bool == true { Image(systemName: "eye.slash").accessibilityLabel("Hidden") }
							if row.id != "summary" { Text("\(ResumeWriteModel.section(data, id: row.id)?["items"]?.array?.count ?? 0)").monospacedDigit().foregroundStyle(Color.secondary) }
							Image(systemName: "chevron.forward").font(.caption)
								.foregroundStyle(.tertiary)
						}
					}
					.contextMenu {
						Button("Hide / Show", systemImage: "eye") {
							let field = WriteBinding(draft: draft, path: ResumeWriteModel.sectionPath(row.id) + ["hidden"])
							field.bool.wrappedValue.toggle()
						}.disabled(draft.isLocked)
					}
				}
				.onMove(perform: move)
				.moveDisabled(draft.isLocked)
				if rows.isEmpty { ContentUnavailableView("Start writing", systemImage: "text.badge.plus", description: Text("Add a section to tell your story.")) }
			} header: {
				HStack { Text("Outline"); Spacer(); EditButton().disabled(draft.isLocked || rows.count < 2) }
			} footer: { Text("Sections follow print order. Reorder across pages and columns with Edit.") }
			Section { Button("Add Section", systemImage: "plus") { selected = WriteSelection(kind: .add) }.disabled(draft.isLocked) }
		}
	}

	private func detail(_ selection: WriteSelection) -> some View {
		NavigationStack {
			WriteDetail(draft: draft, selection: selection) { id in
				recentlyAdded.insert(id)
				selected = WriteSelection(kind: .section, sectionID: id)
			}
			.navigationDestination(for: WriteSelection.self) { target in WriteDetail(draft: draft, selection: target, added: { _ in }) }
			.toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close", systemImage: "xmark") { selected = nil } } }
		}
	}

	private func move(_ offsets: IndexSet, _ destination: Int) {
		guard let index = offsets.first, rows.indices.contains(index) else { return }
		let targetIndex = destination > index ? destination - 1 : destination
		guard rows.indices.contains(targetIndex), index != targetIndex else { return }
		let row = rows[index], target = rows[targetIndex]
		draft.update(newStep: true) { ResumeWriteModel.moveSection(&$0, id: row.id, to: target, after: destination > index) }
		moveFeedback += 1
	}

	private func jump(_ raw: String) {
		var path = raw.hasPrefix("/") ? raw.split(separator: "/").map { String($0).replacingOccurrences(of: "~1", with: "/").replacingOccurrences(of: "~0", with: "~") } : raw.split(separator: ".").map(String.init)
		if path.first == "data" { path.removeFirst() }
		guard let first = path.first else { jumpError = true; return }
		if first == "basics" || first == "picture" {
			selected = WriteSelection(kind: first == "basics" ? .basics : .picture, focus: path); return
		}
		let sectionID: String
		var sectionPath: [String]
		if first == "summary" { sectionID = "summary"; sectionPath = ["summary"] }
		else if first == "sections", path.count >= 2 { sectionID = path[1]; sectionPath = Array(path.prefix(2)) }
		else if first == "customSections", path.count >= 2, let id = ResumeWriteModel.value(data, at: Array(path.prefix(2)))?["id"]?.string {
			sectionID = id; sectionPath = ResumeWriteModel.sectionPath(id)
		} else { jumpError = true; return }
		guard ResumeWriteModel.section(data, id: sectionID) != nil else { jumpError = true; return }
		if let itemsIndex = path.firstIndex(of: "items"), path.count > itemsIndex + 1 {
			guard let item = ResumeWriteModel.value(data, at: Array(path.prefix(itemsIndex + 2))), let id = item["id"]?.string else { jumpError = true; return }
			let tail = Array(path.dropFirst(itemsIndex + 2))
			sectionPath += ["items", "@" + id]
			// Resolve nested role indices now, before any reorder can change their meaning.
			if tail.first == "roles", tail.count >= 2, let roleID = ResumeWriteModel.value(item, at: Array(tail.prefix(2)))?["id"]?.string {
				path = sectionPath + ["roles", "@" + roleID] + tail.dropFirst(2)
			} else { path = sectionPath + tail }
			selected = WriteSelection(kind: .entry, sectionID: sectionID, itemID: id, focus: path)
		} else { selected = WriteSelection(kind: .section, sectionID: sectionID, focus: sectionPath + path.dropFirst(sectionPath.count)) }
	}
}

private struct WriteDetail: View {
	let draft: DraftSession
	let selection: WriteSelection
	let added: (String) -> Void
	var body: some View {
		Group {
			switch selection.kind {
			case .basics: WriteBasicsEditor(draft: draft, focus: selection.focus)
			case .picture: WritePictureEditor(draft: draft, focus: selection.focus)
			case .section: WriteSectionEditor(draft: draft, sectionID: selection.sectionID, focus: selection.focus)
			case .entry: WriteEntryEditor(draft: draft, sectionID: selection.sectionID, itemID: selection.itemID, focus: selection.focus)
			case .add: WriteAddSection(draft: draft, added: added)
			}
		}
		.navigationBarTitleDisplayMode(.inline)
	}
}

private struct WriteAddSection: View {
	let draft: DraftSession
	let added: (String) -> Void
	@State private var customType = "experience"
	@State private var title = ""
	var body: some View {
		Form {
			Section("Built-in Sections") {
				ForEach(["summary"] + ResumeWriteModel.types, id: \.self) { type in
					Button(LocalizedStringKey(type.capitalized), systemImage: "plus") {
						var id = type
						draft.update(newStep: true) { id = ResumeWriteModel.addSection(&$0, type: type, custom: false) }
						added(id)
					}
				}
			}
			Section {
				TextField("Section Title", text: $title)
				Picker("Entry Type", selection: $customType) { ForEach(ResumeWriteModel.customTypes, id: \.self) { Text(LocalizedStringKey($0.capitalized)).tag($0) } }
				Button("Add Custom Section", systemImage: "plus.rectangle.on.rectangle") {
					var id = ""
					draft.update(newStep: true) { id = ResumeWriteModel.addSection(&$0, type: customType, custom: true, title: title.trimmingCharacters(in: .whitespacesAndNewlines)) }
					added(id)
				}
			} header: { Text("Custom Section") } footer: { Text("Choose the fields your section needs. Its title can be anything you like.") }
		}
		.disabled(draft.isLocked)
		.navigationTitle("Add Section")
	}
}
