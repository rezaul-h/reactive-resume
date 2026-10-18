import ReactiveResumeKit
import SwiftUI

/// The design a panel edits: a resume's `data.metadata`, or a letter's own `style.metadata`. Every change goes through
/// the draft (save, undo, preview). `key` names the control, so dragging a slider is one undo step; `discrete` changes
/// (a picked option) are a step of their own, as on the web.
struct DesignSource {
	let draft: DraftSession

	var base: [String] { draft.kind == .resume ? ["metadata"] : ["style", "metadata"] }
	var metadata: JSONValue { draft.content?[path: base] ?? .object([:]) }
	var isLocked: Bool { draft.isLocked }

	func write(_ key: String, discrete: Bool = false, _ change: (inout JSONValue) -> Void) {
		let base = base
		draft.update(coalesceKey: discrete ? nil : "design.\(key)", newStep: discrete) { content in
			var metadata = content[path: base] ?? .object([:])
			change(&metadata)
			content[path: base] = metadata
		}
	}

	func value(_ path: String...) -> JSONValue? { metadata[path: path] }

	func number(_ path: String..., default fallback: Double = 0, discrete: Bool = false) -> Binding<Double> {
		Binding { metadata[path: path]?.number ?? fallback } set: { value in
			write(path.joined(separator: "."), discrete: discrete) { $0[path: path] = .number(value) }
		}
	}

	func bool(_ path: String..., inverted: Bool = false) -> Binding<Bool> {
		Binding { (metadata[path: path]?.bool ?? false) != inverted } set: { value in
			write(path.joined(separator: "."), discrete: true) { $0[path: path] = .bool(value != inverted) }
		}
	}

	func string(_ path: String..., default fallback: String = "", discrete: Bool = true) -> Binding<String> {
		Binding { metadata[path: path]?.string ?? fallback } set: { value in
			write(path.joined(separator: "."), discrete: discrete) { $0[path: path] = .string(value) }
		}
	}

	/// An `rgba(…)` colour field as a `Color` for `ColorPicker`.
	func color(_ path: String...) -> Binding<Color> {
		Binding {
			guard let (r, g, b, a) = metadata[path: path]?.string.flatMap(DesignPresets.channels(rgba:)) else { return .black }
			return Color(.sRGB, red: r / 255, green: g / 255, blue: b / 255, opacity: a)
		} set: { color in
			let resolved = color.resolve(in: EnvironmentValues())
			let rgba = DesignPresets.rgba(Double(resolved.red) * 255, Double(resolved.green) * 255, Double(resolved.blue) * 255, Double(resolved.opacity))
			write(path.joined(separator: ".")) { $0[path: path] = .string(rgba) }
		}
	}
}

/// Template facts the gallery filters on (`packages/schema/src/templates.ts` `templateLayouts`).
enum TemplateCatalog {
	struct Template: Identifiable, Hashable {
		let id: String
		let columns: Int
		/// The sidebar's own side in two-column templates.
		let sidebarSide: String?
		var name: String { id.prefix(1).uppercased() + id.dropFirst() }
		/// One reading order and plain headings: what applicant tracking systems read cleanly.
		var atsSafe: Bool { columns == 1 }
	}

	static let all: [Template] = [
		("azurill", "left"), ("bronzor", nil), ("chikorita", "right"), ("ditgar", "left"), ("ditto", "left"),
		("gengar", "left"), ("glalie", "left"), ("kakuna", nil), ("lapras", nil), ("leafish", "right"), ("meowth", nil),
		("onyx", nil), ("persian", nil), ("pikachu", "left"), ("porygon", nil), ("rhyhorn", nil), ("scizor", nil),
		("smeargle", nil),
	].map { Template(id: $0.0, columns: $0.1 == nil ? 1 : 2, sidebarSide: $0.1) }

	static func named(_ id: String?) -> Template? { all.first { $0.id == id } }

	static func imageURL(_ id: String, origin: String) -> URL? { URL(string: "\(origin)/templates/jpg/\(id).jpg") }
}

/// Resume languages (`packages/utils/src/locale.ts`, less the pseudo-locale), named in the reader's language.
enum ResumeLocales {
	static let all = [
		"af-ZA", "am-ET", "ar-SA", "az-AZ", "bg-BG", "bn-BD", "ca-ES", "cs-CZ", "da-DK", "de-DE", "el-GR", "en-US", "en-GB",
		"es-ES", "fa-IR", "fi-FI", "fr-FR", "he-IL", "hi-IN", "hu-HU", "id-ID", "it-IT", "ja-JP", "km-KH", "kn-IN", "ko-KR",
		"lt-LT", "lv-LV", "ml-IN", "mr-IN", "ms-MY", "ne-NP", "nl-NL", "no-NO", "or-IN", "pl-PL", "pt-BR", "pt-PT", "ro-RO",
		"ru-RU", "sk-SK", "sl-SI", "sq-AL", "sr-SP", "sv-SE", "ta-IN", "te-IN", "th-TH", "tr-TR", "uk-UA", "uz-UZ", "vi-VN",
		"zh-CN", "zh-TW",
	]

	static func name(_ code: String) -> String { Locale.current.localizedString(forIdentifier: code) ?? code }
}

/// Font families and their weights, as the web's font list (`packages/fonts`). Bundled: `FontFamilies.json`.
enum FontCatalog {
	static let weights: [String: [String]] = {
		guard let url = Bundle.main.url(forResource: "FontFamilies", withExtension: "json"),
		      let data = try? Data(contentsOf: url),
		      let list = try? JSONDecoder().decode([String: [String]].self, from: data) else { return [:] }
		return list
	}()

	static let families = weights.keys.sorted { $0.localizedCaseInsensitiveCompare($1) == .orderedAscending }

	/// The web's `getNextWeights`: a heading takes 600 (else the boldest); a body takes 400 and 700 where it can.
	static func defaultWeights(for family: String, heading: Bool) -> [String]? {
		guard let available = weights[family], !available.isEmpty else { return nil }
		if heading { return [available.contains("600") ? "600" : available.last ?? "400"] }
		var chosen = ["400", "700"].filter(available.contains)
		if chosen.isEmpty { chosen.append(available[0]) }
		if chosen.count == 1, let last = available.last, last != chosen[0] { chosen.append(last) }
		return chosen
	}
}
