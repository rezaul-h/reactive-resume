import ReactiveResumeKit
import SwiftUI
import UIKit

/// W2a can call `request(documentID:path:)` with an ATS JSON pointer or dotted path.
/// Includes document identity so another open builder cannot receive a misplaced jump.
enum WriteFocus {
	struct Request: Equatable {
		let id = UUID()
		let path: String
	}
	static let notification = Notification.Name("me.rxresu.builder.write.focus")
	static func request(documentID: String, path: String) {
		NotificationCenter.default.post(
			name: notification, object: nil, userInfo: ["documentID": documentID, "path": path])
	}
}

struct WriteSelection: Hashable, Identifiable {
	enum Kind: Hashable { case basics, picture, section, entry, add }
	var kind: Kind
	var sectionID = ""
	var itemID = ""
	var focus: [String] = []
	var id: Self { self }
}

/// A path binding always reads the current draft, including changes from undo, refresh and other panels.
struct WriteBinding {
	let draft: DraftSession
	let path: [String]
	var value: JSONValue? { draft.content.flatMap { ResumeWriteModel.value($0, at: path) } }
	func child(_ keys: String...) -> WriteBinding { WriteBinding(draft: draft, path: path + keys) }
	func child(path keys: [String]) -> WriteBinding { WriteBinding(draft: draft, path: path + keys) }
	func set(_ value: JSONValue, structural: Bool = false) {
		draft.update(coalesceKey: path.joined(separator: "."), newStep: structural) {
			ResumeWriteModel.set(&$0, at: path, to: value)
		}
	}
	var string: Binding<String> {
		Binding(
			get: { value?.string ?? "" },
			set: { set(.string($0.replacingOccurrences(of: "\n", with: " "))) })
	}
	var bool: Binding<Bool> {
		Binding(get: { value?.bool ?? false }, set: { set(.bool($0), structural: true) })
	}
	func number(default defaultValue: Double = 0) -> Binding<Double> {
		Binding(get: { value?.number ?? defaultValue }, set: { set(.number($0)) })
	}
	func choice(default defaultValue: String) -> Binding<String> {
		Binding(get: { value?.string ?? defaultValue }, set: { set(.string($0), structural: true) })
	}
	func mutateArray(_ change: (inout [JSONValue]) -> Void) {
		draft.update(newStep: true) { data in
			var array = ResumeWriteModel.value(data, at: path)?.array ?? []
			change(&array)
			ResumeWriteModel.set(&data, at: path, to: .array(array))
		}
	}
}

struct WriteTextField: View {
	let title: String
	let field: WriteBinding
	var focus = false
	@FocusState private var focused: Bool
	@State private var touched = false
	@Environment(\.dynamicTypeSize) private var typeSize

	var body: some View {
		VStack(alignment: .leading) {
			LabeledContent(LocalizedStringKey(title)) {
				TextField(LocalizedStringKey(title), text: field.string, axis: .vertical)
					.multilineTextAlignment(typeSize.isAccessibilitySize ? .leading : .trailing)
					.focused($focused)
					.keyboardType(isURL ? .URL : title == "Email" ? .emailAddress : .default)
					.textInputAutocapitalization(isURL || title == "Email" ? .never : .sentences)
					.autocorrectionDisabled(isURL || title == "Email")
			}
			if touched, let error {
				Label(error, systemImage: "exclamationmark.circle").font(.caption).foregroundStyle(.red)
			}
		}
		.onChange(of: focused) { _, value in if !value { touched = true } }
		.task { if focus { focused = true } }
		.onChange(of: focus) { _, value in if value { focused = true } }
	}

	private var isURL: Bool { field.path.last == "url" || field.path.last == "link" }
	private var error: String? {
		let value = field.value?.string?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
		guard !value.isEmpty else { return nil }
		if title == "Email",
			value.range(of: #"^[^\s@]+@[^\s@]+\.[^\s@]{2,}$"#, options: .regularExpression) == nil
		{
			return String(localized: "Add an @ and the domain, like name@example.com")
		}
		if isURL {
			let url = URL(string: value.contains("://") ? value : "https://" + value)
			if !["https", "http"].contains(url?.scheme ?? "") || !(url?.host()?.contains(".") ?? false) {
				return String(localized: "Enter a web address, like example.com")
			}
		}
		return nil
	}
}

struct WriteWebsiteFields: View {
	let field: WriteBinding
	var inline = true
	var focus: [String] = []
	var body: some View {
		WriteTextField(title: "URL", field: field.child("url"), focus: focus == field.path + ["url"])
		WriteTextField(
			title: "Link Label", field: field.child("label"), focus: focus == field.path + ["label"])
		if inline { Toggle("Show link in title", isOn: field.child("inlineLink").bool) }
	}
}

/// System picker draws SF Symbols; saved values remain the web's Phosphor identifiers.
struct WriteIconFields: View {
	let field: WriteBinding
	var color = true
	var body: some View {
		NavigationLink {
			WriteIconPicker(field: field.child("icon"))
		} label: {
			LabeledContent(
				"Icon",
				value: field.child("icon").value?.string?.isEmpty == false
					? field.child("icon").value!.string! : String(localized: "Default"))
		}
		WriteTextField(title: "Icon Name", field: field.child("icon"))
		if color { WriteColorField(title: "Icon Color", field: field.child("iconColor")) }
	}
}

struct WriteColorField: View {
	let title: String
	let field: WriteBinding
	var body: some View {
		ColorPicker(
			LocalizedStringKey(title),
			selection: Binding(
				get: {
					let value = field.value?.string ?? ""
					let numbers = value.replacingOccurrences(
						of: #"[^0-9.,]"#, with: "", options: .regularExpression
					).split(separator: ",").compactMap { Double($0) }
					guard numbers.count >= 3 else { return .primary }
					return Color(
						.sRGB, red: numbers[0] / 255, green: numbers[1] / 255,
						blue: numbers[2] / 255,
						opacity: numbers.count > 3 ? numbers[3] : 1)
				},
				set: { color in
					var r: CGFloat = 0
					var g: CGFloat = 0
					var b: CGFloat = 0
					var a: CGFloat = 0
					guard UIColor(color).getRed(&r, green: &g, blue: &b, alpha: &a) else { return }
					field.set(
						.string(
							"rgba(\(Int((r * 255).rounded())), \(Int((g * 255).rounded())), \(Int((b * 255).rounded())), \(a))"
						))
				}))
		WriteTextField(title: title + " Value", field: field)
	}
}

struct WriteIconPicker: View {
	let field: WriteBinding
	@State private var search = ""
	@Environment(\.dismiss) private var dismiss
	private var names: [String] {
		WriteIconNames.all.filter { search.isEmpty || $0.localizedCaseInsensitiveContains(search) }
	}
	var body: some View {
		List {
			Section {
				Button("Default") {
					field.set(.string(""), structural: true)
					dismiss()
				}
				Button("None") {
					field.set(.string("none"), structural: true)
					dismiss()
				}
			}
			ForEach(names, id: \.self) { name in
				Button {
					field.set(.string(name), structural: true)
					dismiss()
				} label: {
					HStack {
						Text(name).foregroundStyle(Color.primary)
						Spacer()
						if field.value?.string == name { Image(systemName: "checkmark") }
					}
				}
			}
		}
		.searchable(text: $search, prompt: "Search for an icon")
		.navigationTitle("Icon")
	}
}

/// Reveal a finding in the physical PDF without changing document content.
enum PageFocus {
	struct Request: Equatable {
		let id = UUID()
		let path: String
	}
	static let notification = Notification.Name("me.rxresu.builder.page.focus")
	static func request(documentID: String, path: String) {
		NotificationCenter.default.post(
			name: notification, object: nil, userInfo: ["documentID": documentID, "path": path])
	}
}
