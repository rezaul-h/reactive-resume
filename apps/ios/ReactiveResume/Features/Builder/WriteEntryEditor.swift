import ReactiveResumeKit
import SwiftUI

struct WriteEntryEditor: View {
	let draft: DraftSession
	let sectionID: String
	let itemID: String
	var focus: [String] = []
	@State private var createdID: String?
	@State private var confirmDelete = false
	@Environment(\.dismiss) private var dismiss
	private var data: JSONValue { draft.content ?? .object([:]) }
	private var type: String { ResumeWriteModel.type(data, id: sectionID) }
	private var field: WriteBinding { WriteBinding(draft: draft, path: ResumeWriteModel.sectionPath(sectionID) + ["items", "@" + (createdID ?? itemID)]) }

	var body: some View {
		Group {
			if itemID == "new", createdID == nil { ProgressView() }
			else if let entry = field.value {
				ScrollViewReader { proxy in
					Form {
						Section {
							ForEach(Self.fields(type), id: \.0) { key, title in
								WriteTextField(title: title, field: field.child(key), focus: focus == field.path + [key]).id(key)
							}
							if Self.isDraft(entry, type: type) { Label("This entry is a draft. Add its primary field before it prints.", systemImage: "pencil.line").font(.footnote).foregroundStyle(.secondary) }
							Toggle("Hidden from PDF", isOn: field.child("hidden").bool)
						}
						if entry["dates"] != nil || entry["period"] != nil || entry["date"] != nil { WriteDatesFields(entry: field, single: ["awards", "certifications", "publications"].contains(type)).id("dates") }
						if entry["website"] != nil { Section("Link") { WriteWebsiteFields(field: field.child("website"), focus: focus) }.id("website") }
						if entry["description"] != nil { WriteRichText(field: field.child("description")).id("description") }
						if entry["content"] != nil { WriteRichText(field: field.child("content"), title: "Text").id("content") }
						if entry["recipient"] != nil { WriteRichText(field: field.child("recipient"), title: "Recipient").id("recipient") }
						if entry["keywords"] != nil { WriteKeywords(field: field.child("keywords")).id("keywords") }
						if entry["level"] != nil {
							Section("Level") {
								Picker("Rating", selection: field.child("level").number()) {
									Text("Hidden").tag(0.0)
									ForEach(1...5, id: \.self) { Text("\($0) / 5").tag(Double($0)) }
								}
							}
						}
						if entry["icon"] != nil { Section("Icon") { WriteIconFields(field: field) }.id("icon") }
						if type == "experience" { WriteRoles(field: field.child("roles"), focus: focus).id("roles") }
						Section {
							Button("Duplicate Entry", systemImage: "plus.square.on.square") {
								let copy = ResumeWriteModel.duplicate(entry)
								WriteBinding(draft: draft, path: ResumeWriteModel.sectionPath(sectionID) + ["items"]).mutateArray { $0.append(copy) }
							}
							Button("Delete Entry", role: .destructive) { confirmDelete = true }
						}
					}
					.onAppear {
						let tail = focus.dropFirst(field.path.count)
						if let key = tail.first { proxy.scrollTo(key, anchor: .top) }
					}
				}
			} else { ContentUnavailableView("Entry removed", systemImage: "doc.badge.minus", description: Text("Undo in the builder to restore it.")) }
		}
		.disabled(draft.isLocked)
		.navigationTitle(LocalizedStringKey(type.capitalized))
		.task {
			if itemID == "new", createdID == nil {
				draft.update(newStep: true) { createdID = ResumeWriteModel.appendEntry(&$0, sectionID: sectionID) }
			}
		}
		.confirmationDialog("Delete this entry?", isPresented: $confirmDelete, titleVisibility: .visible) {
			Button("Delete Entry", role: .destructive) {
				WriteBinding(draft: draft, path: ResumeWriteModel.sectionPath(sectionID) + ["items"]).mutateArray { $0.removeAll { $0["id"]?.string == (createdID ?? itemID) } }
				dismiss()
			}
		}
	}

	static func fields(_ type: String) -> [(String, String)] {
		switch type {
		case "experience": [("position", "Position"), ("company", "Company"), ("location", "Location")]
		case "education": [("school", "School"), ("degree", "Degree"), ("area", "Area of Study"), ("grade", "Grade"), ("location", "Location")]
		case "projects": [("name", "Name")]
		case "skills": [("name", "Name"), ("proficiency", "Proficiency")]
		case "languages": [("language", "Language"), ("fluency", "Fluency")]
		case "interests": [("name", "Name")]
		case "awards": [("title", "Title"), ("awarder", "Awarder")]
		case "certifications": [("title", "Title"), ("issuer", "Issuer")]
		case "publications": [("title", "Title"), ("publisher", "Publisher")]
		case "volunteer": [("organization", "Organization"), ("location", "Location")]
		case "references": [("name", "Name"), ("position", "Position"), ("phone", "Phone")]
		case "profiles": [("network", "Network"), ("username", "Username")]
		default: []
		}
	}
	static func primary(_ type: String) -> String? {
		["experience": "company", "education": "school", "projects": "name", "skills": "name", "languages": "language", "interests": "name", "awards": "title", "certifications": "title", "publications": "title", "volunteer": "organization", "references": "name", "profiles": "network"][type]
	}
	static func isDraft(_ entry: JSONValue, type: String) -> Bool {
		guard let key = primary(type) else { return false }
		return (entry[key]?.string ?? "").trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
	}
	static func label(_ entry: JSONValue, type: String) -> String {
		let key = type == "experience" && !(entry["position"]?.string ?? "").isEmpty ? "position" : primary(type) ?? "content"
		let text = entry[key]?.string ?? ""
		return text.isEmpty ? String(localized: "Untitled Entry") : type == "summary" ? String(localized: "Text Entry") : text
	}
}

struct WriteKeywords: View {
	let field: WriteBinding
	private var items: [JSONValue] { field.value?.array ?? [] }
	var body: some View {
		Section {
			ForEach(items.indices, id: \.self) { index in
				TextField("Keyword", text: field.child(String(index)).string)
			}
			.onMove { offsets, destination in field.mutateArray { $0.move(fromOffsets: offsets, toOffset: destination) } }
			.onDelete { offsets in field.mutateArray { $0.remove(atOffsets: offsets) } }
			Button("Add Keyword", systemImage: "plus") { field.mutateArray { $0.append(.string("")) } }
		} header: { HStack { Text("Keywords"); Spacer(); EditButton() } }
	}
}

private struct WriteRoles: View {
	let field: WriteBinding
	let focus: [String]
	@State private var selectedRole: String?
	private var roles: [JSONValue] { field.value?.array ?? [] }
	var body: some View {
		Section {
			ForEach(roles, id: \.["id"]) { role in
				if let id = role["id"]?.string {
					NavigationLink { WriteRoleEditor(field: field.child("@" + id), focus: focus) } label: {
						VStack(alignment: .leading) {
							Text(role["position"]?.string?.isEmpty == false ? role["position"]!.string! : String(localized: "Untitled Role"))
							Text(role["period"]?.string ?? "").font(.caption).foregroundStyle(.secondary)
						}
					}
				}
			}
			.onMove { offsets, destination in field.mutateArray { $0.move(fromOffsets: offsets, toOffset: destination) } }
			.onDelete { offsets in field.mutateArray { $0.remove(atOffsets: offsets) } }
			Button("Add Role", systemImage: "plus") {
				let id = UUID().uuidString
				field.mutateArray { $0.append(.object(["id": .string(id), "position": .string(""), "period": .string(""), "dates": ResumeWriteModel.emptyDates, "description": .string("")])) }
				selectedRole = id
			}
		} header: { HStack { Text("Roles at this company"); Spacer(); EditButton() } }
		.navigationDestination(isPresented: Binding(get: { selectedRole != nil }, set: { if !$0 { selectedRole = nil } })) {
			if let selectedRole { WriteRoleEditor(field: field.child("@" + selectedRole), focus: focus) }
		}
		.task {
			if focus.starts(with: field.path), focus.count > field.path.count { selectedRole = String(focus[field.path.count].dropFirst()) }
		}
	}
}

private struct WriteRoleEditor: View {
	let field: WriteBinding
	let focus: [String]
	var body: some View {
		Form {
			if field.value != nil {
				Section { WriteTextField(title: "Position", field: field.child("position"), focus: focus == field.path + ["position"]) }
				WriteDatesFields(entry: field)
				WriteRichText(field: field.child("description"))
			} else { ContentUnavailableView("Role removed", systemImage: "doc.badge.minus") }
		}
		.disabled(field.draft.isLocked)
		.navigationTitle("Role")
	}
}
