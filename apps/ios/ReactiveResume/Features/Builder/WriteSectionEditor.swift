import ReactiveResumeKit
import SwiftUI

struct WriteSectionEditor: View {
	let draft: DraftSession
	let sectionID: String
	var focus: [String] = []
	@State private var confirmDelete = false
	@State private var feedback = 0
	@State private var sortError: String?
	@Environment(\.dismiss) private var dismiss
	private var data: JSONValue { draft.content ?? .object([:]) }
	private var field: WriteBinding { WriteBinding(draft: draft, path: ResumeWriteModel.sectionPath(sectionID)) }
	private var type: String { ResumeWriteModel.type(data, id: sectionID) }
	private var items: [JSONValue] { field.child("items").value?.array ?? [] }
	var body: some View {
		ScrollViewReader { proxy in
			List {
				Section("Section Settings") {
					WriteTextField(title: "Title", field: field.child("title"), focus: focus == field.path + ["title"])
					Toggle("Hidden from PDF", isOn: field.child("hidden").bool)
					Toggle("Show heading", isOn: Binding(get: { field.child("showHeading").value?.bool ?? true }, set: { field.child("showHeading").set(.bool($0), structural: true) }))
					DisclosureGroup("Layout and Icon") {
						WriteIconFields(field: field, color: false)
						Stepper("Columns: \(Int(field.child("columns").value?.number ?? 1))", value: field.child("columns").number(default: 1), in: 1...6, step: 1)
						if type == "skills" {
							if sectionID == "skills" {
								Toggle("Inline skill items", isOn: Binding(get: { field.child("layout").value?.string == "inline" }, set: { inline in
									draft.update(newStep: true) { data in
										ResumeWriteModel.set(&data, at: field.path + ["layout"], to: .string(inline ? "inline" : "default"))
										if inline { ResumeWriteModel.set(&data, at: field.path + ["columns"], to: .number(1)) }
									}
								}))
							}
							Picker("Keyword Layout", selection: field.child("keywordLayout").choice(default: "inline")) { Text("Inline").tag("inline"); Text("Bulleted list").tag("list") }
						}
						Toggle("Keep on one page", isOn: field.child("keepTogether").bool)
						Toggle("Start on a new page", isOn: field.child("startOnNewPage").bool)
					}
				}
				if sectionID == "summary" { WriteRichText(field: field.child("content"), title: "Summary").id("content") }
				else {
					Section {
						ForEach(items, id: \.["id"]) { item in
							if let id = item["id"]?.string {
								NavigationLink(value: WriteSelection(kind: .entry, sectionID: sectionID, itemID: id)) {
									HStack {
										VStack(alignment: .leading) {
											Text(WriteEntryEditor.label(item, type: type)).foregroundStyle(Color.primary)
											if let period = item["period"]?.string, !period.isEmpty { Text(period).font(.caption).foregroundStyle(Color.secondary) }
											if WriteEntryEditor.isDraft(item, type: type) { Text("Draft · not printed yet").font(.caption).foregroundStyle(Color.secondary) }
										}
										if item["hidden"]?.bool == true { Image(systemName: "eye.slash").accessibilityLabel("Hidden") }
									}
								}
								.contextMenu {
									Button("Duplicate", systemImage: "plus.square.on.square") { duplicate(id) }
									Button("Hide / Show", systemImage: "eye") {
										let hidden = field.child("items", "@" + id, "hidden"); hidden.bool.wrappedValue.toggle()
									}
									Button("Delete Entry", systemImage: "trash", role: .destructive) { field.child("items").mutateArray { $0.removeAll { $0["id"]?.string == id } } }
								}.disabled(draft.isLocked)
							}
						}
						.onMove { offsets, destination in field.child("items").mutateArray { $0.move(fromOffsets: offsets, toOffset: destination) }; feedback += 1 }
						.onDelete { offsets in field.child("items").mutateArray { $0.remove(atOffsets: offsets) } }
						if items.isEmpty { ContentUnavailableView("No entries yet", systemImage: "text.badge.plus", description: Text("Add your first entry below.")) }
						NavigationLink(value: WriteSelection(kind: .entry, sectionID: sectionID, itemID: "new")) { Label("Add Entry", systemImage: "plus") }.disabled(draft.isLocked)
					} header: { HStack { Text("Entries"); Spacer(); EditButton().disabled(draft.isLocked) } }
					if ["experience", "education"].contains(type) {
						Section { Button("Sort by Date", systemImage: "calendar.badge.clock") { sort() }; if let sortError { Text(sortError).font(.footnote) } }
					}
				}
				Section { Button(sectionID == "summary" || ResumeWriteModel.types.contains(sectionID) ? "Clear Section" : "Delete Section", role: .destructive) { confirmDelete = true } }
			}
			.onAppear { if focus.last == "content" { proxy.scrollTo("content", anchor: .top) } }
		}
		.disabled(draft.isLocked)
		.navigationTitle(ResumeWriteModel.title(data, id: sectionID))
		.sensoryFeedback(.selection, trigger: feedback)
		.confirmationDialog("Remove this section's content?", isPresented: $confirmDelete, titleVisibility: .visible) {
			Button("Remove Content", role: .destructive) {
				draft.update(newStep: true) { data in
					if sectionID == "summary" { ResumeWriteModel.set(&data, at: ["summary", "content"], to: .string("")) }
					else if ResumeWriteModel.types.contains(sectionID) { ResumeWriteModel.set(&data, at: field.path + ["items"], to: .array([])) }
					else {
						data["customSections"] = .array((data["customSections"]?.array ?? []).filter { $0["id"]?.string != sectionID })
						ResumeWriteModel.removeFromLayout(&data, id: sectionID)
					}
				}
				dismiss()
			}
		}
	}
	private func duplicate(_ id: String) {
		field.child("items").mutateArray { array in
			guard let index = array.firstIndex(where: { $0["id"]?.string == id }) else { return }
			array.insert(ResumeWriteModel.duplicate(array[index]), at: index + 1)
		}
	}
	private func sort() {
		let source = items
		let locale = data[path: ["metadata", "page", "locale"]] ?? .string("en-US")
		Task {
			do {
				let result = try await NativeCoreEngine.shared.call("resume.sortByPeriod", json: JSONValue.object(["items": .array(source), "locale": locale]).data())
				let output = try JSONValue(data: result.json)
				guard items == source, let sorted = output["items"] else { return }
				field.child("items").set(sorted, structural: true)
				if !(output["unresolvedIds"]?.array ?? []).isEmpty { sortError = String(localized: "Some dates couldn't be read. Those entries stayed at the end.") }
			} catch { sortError = String(localized: "Couldn't sort entries. Try again.") }
		}
	}
}
