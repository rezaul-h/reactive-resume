import ReactiveResumeKit
import SwiftUI

struct WriteDatesFields: View {
	let entry: WriteBinding
	var single = false
	@State private var invalid: Set<String> = []
	@State private var error: String?
	@State private var tokens: [String: UUID] = [:]
	private var dates: JSONValue { entry.child("dates").value ?? ResumeWriteModel.emptyDates }
	private var page: JSONValue { entry.draft.content?[path: ["metadata", "page"]] ?? .object([:]) }
	private var legacy: String { single ? "date" : "period" }
	var body: some View {
		Section {
			WriteDateInput(title: single ? "Date" : "Start", value: dates["start"]?.string ?? "", page: page) { typed in commit(part: "start", typed: typed) }
			if !single {
				WriteDateInput(title: "End", value: dates["end"]?.string ?? "", page: page) { typed in commit(part: "end", typed: typed) }
					.disabled(dates["present"]?.bool == true)
				Toggle("Present", isOn: Binding(get: { dates["present"]?.bool ?? false }, set: { commit(part: "present", present: $0) }))
			}
			if !invalid.isEmpty {
				Label("This date hasn't been saved. Use a month and year, like Mar 2022, or just a year. The resume keeps the last valid date.", systemImage: "exclamationmark.circle").font(.footnote).foregroundStyle(.red)
			} else if let raw = dates["raw"]?.string {
				Label("Review imported dates: \(raw). Enter dates so they sort and print consistently.", systemImage: "exclamationmark.triangle").font(.footnote)
			} else if !single, dates["present"]?.bool != true, let start = dates["start"]?.string, let end = dates["end"]?.string, end < start, !start.hasPrefix(end) {
				Label("The end is before the start.", systemImage: "exclamationmark.triangle").font(.footnote)
			}
			if let error { Label(error, systemImage: "exclamationmark.triangle").font(.footnote).foregroundStyle(.red) }
			LabeledContent("Printed dates", value: entry.child(legacy).value?.string ?? "")
		} header: { Text(single ? "Date" : "Dates") }
	}

	private func commit(part: String, typed: String = "", present: Bool = false) {
		let token = UUID(); tokens[part] = token
		Task {
			do {
				let parsed: JSONValue
				if part == "present" { parsed = .bool(present) }
				else {
					guard let value = try await WriteDates.read(typed, locale: page["locale"]?.string ?? "en-US") else {
						if tokens[part] == token { invalid.insert(part) }
						return
					}
					parsed = value
				}
				guard tokens[part] == token else { return }
				invalid.remove(part)
				// Rebase on the latest other endpoint while formatting runs on the core actor.
				while tokens[part] == token, entry.value != nil {
					let before = dates
					let settings = page
					var next = before
					next[part] = parsed; next["raw"] = nil
					if part == "present", present { next["end"] = .null }
					let printed = try await WriteDates.format(next, page: settings)
					guard tokens[part] == token else { return }
					if dates != before || page != settings { continue }
					entry.draft.update(coalesceKey: entry.path.joined(separator: ".") + ".dates") { data in
						guard ResumeWriteModel.value(data, at: entry.path) != nil else { return }
						ResumeWriteModel.set(&data, at: entry.path + ["dates"], to: next)
						ResumeWriteModel.set(&data, at: entry.path + [legacy], to: .string(printed))
					}
					error = nil
					return
				}
			} catch { if tokens[part] == token { self.error = String(localized: "Couldn't read dates. The resume keeps the last saved dates. Try again.") } }
		}
	}
}

private struct WriteDateInput: View {
	let title: String
	let value: String
	let page: JSONValue
	let commit: (String) -> Void
	@State private var typed = ""
	@State private var formatted = ""
	@FocusState private var focused: Bool
	@State private var picking = false
	var body: some View {
		LabeledContent(LocalizedStringKey(title)) {
			HStack {
				TextField("Mar 2022", text: Binding(get: { focused ? typed : formatted }, set: { typed = $0; commit($0) }))
					.focused($focused).accessibilityLabel(Text(LocalizedStringKey(title)))
				Button("Choose date", systemImage: "calendar") { picking = true }
					.labelStyle(.iconOnly)
					.popover(isPresented: $picking) {
						DatePicker("Choose month and year", selection: Binding(get: {
							let parts = value.split(separator: "-").compactMap { Int($0) }
							return Calendar(identifier: .gregorian).date(from: DateComponents(year: parts.first ?? 2026, month: parts.count > 1 ? parts[1] : 1, day: 1)) ?? .now
						}, set: { date in
							let parts = Calendar(identifier: .gregorian).dateComponents([.year, .month], from: date)
							let text = String(format: "%04d-%02d", parts.year ?? 2026, parts.month ?? 1)
							typed = text; commit(text); picking = false
						}), displayedComponents: .date).datePickerStyle(.graphical).padding()
						Text("Only month and year are saved.").font(.footnote).padding()
					}
			}
		}
		.onChange(of: focused) { _, active in if active { typed = formatted } }
		.task(id: "\(value)|\(page)") {
			guard !value.isEmpty else { formatted = ""; return }
			do {
				var options: JSONValue = .object(["locale": page["locale"] ?? .string("en-US")]); options["format"] = page["dateFormat"]
				let result = try await NativeCoreEngine.shared.call("dates.formatYearMonth", json: JSONValue.object(["value": .string(value), "options": options]).data())
				guard !Task.isCancelled else { return }
				formatted = try JSONValue(data: result.json).string ?? value
			} catch { formatted = value }
		}
	}
}
