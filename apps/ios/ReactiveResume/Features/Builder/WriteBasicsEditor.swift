import ReactiveResumeKit
import SwiftUI

struct WriteBasicsEditor: View {
	let draft: DraftSession
	var focus: [String] = []
	@State private var expanded: Set<String> = []
	private var field: WriteBinding { WriteBinding(draft: draft, path: ["basics"]) }
	private var custom: [JSONValue] { field.child("customFields").value?.array ?? [] }
	var body: some View {
		Form {
			Section("Basics") {
				ForEach([("name", "Full Name"), ("headline", "Headline"), ("email", "Email"), ("phone", "Phone"), ("location", "Location")], id: \.0) { key, title in
					WriteTextField(title: title, field: field.child(key), focus: focus == ["basics", key])
				}
			}
			Section("Website") { WriteWebsiteFields(field: field.child("website"), inline: false, focus: focus) }
			Section {
				ForEach(custom, id: \.["id"]) { value in
					if let id = value["id"]?.string {
						DisclosureGroup(value["text"]?.string?.isEmpty == false ? value["text"]!.string! : String(localized: "Custom Field"), isExpanded: Binding(get: { expanded.contains(id) }, set: { if $0 { expanded.insert(id) } else { expanded.remove(id) } })) {
							let target = field.child("customFields", "@" + id)
							WriteTextField(title: "Text", field: target.child("text"), focus: focusedCustomID == id && focus.last == "text")
							WriteTextField(title: "Link", field: target.child("link"), focus: focusedCustomID == id && focus.last == "link")
							WriteIconFields(field: target, color: false)
						}
					}
				}
				.onMove { offsets, destination in field.child("customFields").mutateArray { $0.move(fromOffsets: offsets, toOffset: destination) } }
				.onDelete { offsets in field.child("customFields").mutateArray { $0.remove(atOffsets: offsets) } }
				Button("Add Field", systemImage: "plus") {
					field.child("customFields").mutateArray { $0.append(.object(["id": .string(UUID().uuidString), "icon": .string("acorn"), "text": .string(""), "link": .string("")])) }
				}
			} header: { HStack { Text("Custom Fields"); Spacer(); EditButton() } }
		}
		.disabled(draft.isLocked)
		.navigationTitle("Basics")
		.onChange(of: focus, initial: true) { _, _ in if let id = focusedCustomID { expanded.insert(id) } }
	}
	private var focusedCustomID: String? {
		guard focus.starts(with: ["basics", "customFields"]), focus.count > 2, let data = draft.content else { return nil }
		return ResumeWriteModel.value(data, at: Array(focus.prefix(3)))?["id"]?.string
	}
}
