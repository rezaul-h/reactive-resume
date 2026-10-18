import Foundation

/// The Design panel's presets and colour maths, as the web's `apps/web/src/features/resume/editor/design/presets.ts`.
/// Every function reads or edits a design `metadata` object (a resume's `data.metadata`, a letter's `style.metadata`).
public enum DesignPresets {
	public struct FontPairing: Sendable, Identifiable, Hashable {
		public let id: String
		public let label: String
		public let heading: String
		public let body: String
		public let headingWeight: String
	}

	/// Five traditional faces in Regular and Bold; other families leave the control with no selection.
	public static let fontPairings: [FontPairing] = [
		.init(id: "classic", label: "Classic", heading: "EB Garamond", body: "EB Garamond", headingWeight: "600"),
		.init(id: "traditional", label: "Traditional", heading: "Tinos", body: "Tinos", headingWeight: "700"),
		.init(id: "balanced", label: "Balanced", heading: "Source Serif 4", body: "Source Sans 3", headingWeight: "600"),
		.init(id: "professional", label: "Professional", heading: "Carlito", body: "Carlito", headingWeight: "700"),
		.init(id: "clean", label: "Clean", heading: "Lato", body: "Lato", headingWeight: "700"),
	]

	public static func fontPairing(_ metadata: JSONValue) -> String? {
		let heading = metadata[path: ["typography", "heading", "fontFamily"]]?.string
		let body = metadata[path: ["typography", "body", "fontFamily"]]?.string
		return fontPairings.first { $0.heading == heading && $0.body == body }?.id
	}

	public static func applyFontPairing(_ metadata: inout JSONValue, _ id: String) {
		guard let pairing = fontPairings.first(where: { $0.id == id }) else { return }
		metadata[path: ["typography", "heading", "fontFamily"]] = .string(pairing.heading)
		metadata[path: ["typography", "heading", "fontWeights"]] = .array([.string(pairing.headingWeight)])
		metadata[path: ["typography", "body", "fontFamily"]] = .string(pairing.body)
		metadata[path: ["typography", "body", "fontWeights"]] = .array([.string("400"), .string("700")])
	}

	/// Density: body line height and the gap between entries ("normal" is the default).
	static let densities: [(id: String, lineHeight: Double, gapY: Double)] = [
		("compact", 1.35, 4), ("normal", 1.5, 6), ("roomy", 1.65, 8),
	]

	public static func density(_ metadata: JSONValue) -> String? {
		let lineHeight = metadata[path: ["typography", "body", "lineHeight"]]?.number
		let gapY = metadata[path: ["page", "gapY"]]?.number
		return densities.first { $0.lineHeight == lineHeight && $0.gapY == gapY }?.id
	}

	public static func applyDensity(_ metadata: inout JSONValue, _ id: String) {
		guard let density = densities.first(where: { $0.id == id }) else { return }
		metadata[path: ["typography", "body", "lineHeight"]] = .number(density.lineHeight)
		metadata[path: ["page", "gapY"]] = .number(density.gapY)
	}

	/// Page margins in points.
	static let margins: [(id: String, x: Double, y: Double)] = [("narrow", 10, 8), ("normal", 14, 12), ("wide", 19, 16)]

	public static func margins(_ metadata: JSONValue) -> String? {
		let x = metadata[path: ["page", "marginX"]]?.number
		let y = metadata[path: ["page", "marginY"]]?.number
		return margins.first { $0.x == x && $0.y == y }?.id
	}

	public static func applyMargins(_ metadata: inout JSONValue, _ id: String) {
		guard let margin = margins.first(where: { $0.id == id }) else { return }
		metadata[path: ["page", "marginX"]] = .number(margin.x)
		metadata[path: ["page", "marginY"]] = .number(margin.y)
	}

	public static let textSize: ClosedRange<Double> = 9...12.5
	public static let textSizeStep = 0.5

	/// Sets the body size and scales the heading with it, keeping their ratio.
	public static func applyTextSize(_ metadata: inout JSONValue, _ size: Double) {
		let body = metadata[path: ["typography", "body", "fontSize"]]?.number ?? 0
		let heading = metadata[path: ["typography", "heading", "fontSize"]]?.number ?? 0
		let ratio = body > 0 ? heading / body : 1.4
		metadata[path: ["typography", "body", "fontSize"]] = .number(size)
		metadata[path: ["typography", "heading", "fontSize"]] = .number((size * ratio * 2).rounded() / 2)
	}

	/// Eight accents, all readable on white.
	public struct Accent: Sendable, Hashable {
		public let label: String
		public let hex: String
	}

	public static let accents: [Accent] = [
		("Moss", "#3E6B4F"), ("Ink blue", "#2F5A8A"), ("Teal", "#1F6E73"), ("Plum", "#6B3E6E"),
		("Rust", "#A0442A"), ("Burgundy", "#8A2C3F"), ("Ochre", "#7A5A12"), ("Graphite", "#3B3F45"),
	].map { Accent(label: $0.0, hex: $0.1) }

	/// The web's "Reset design defaults": typography, design colours/level, sidebar width and the look's page values.
	/// Paper, language, date format, section placement and custom CSS stay.
	public static func reset(_ metadata: inout JSONValue, defaults: JSONValue) {
		metadata["typography"] = defaults["typography"]
		metadata["design"] = defaults["design"]
		metadata[path: ["layout", "sidebarWidth"]] = defaults[path: ["layout", "sidebarWidth"]]
		for key in ["gapX", "gapY", "marginX", "marginY", "hideIcons", "hideLinkUnderline", "hideSectionIcons"] {
			metadata[path: ["page", key]] = defaults[path: ["page", key]]
		}
	}

	// MARK: Colour

	/// `#RRGGBB` (or `RRGGBB`) → channels.
	public static func channels(hex: String) -> (Double, Double, Double)? {
		let digits = hex.trimmingCharacters(in: .whitespaces).replacingOccurrences(of: "#", with: "")
		guard digits.count == 6, let value = Int(digits, radix: 16) else { return nil }
		return (Double((value >> 16) & 255), Double((value >> 8) & 255), Double(value & 255))
	}

	/// `rgba(r, g, b, a)` → channels and alpha; a hex string reads as opaque.
	public static func channels(rgba: String) -> (Double, Double, Double, Double)? {
		let pattern = #"rgba?\(\s*([\d.]+)\s*,\s*([\d.]+)\s*,\s*([\d.]+)\s*(?:,\s*([\d.]+)\s*)?\)"#
		guard let match = rgba.firstMatch(of: try! Regex(pattern)) else {
			return channels(hex: rgba).map { ($0.0, $0.1, $0.2, 1) }
		}
		func number(_ index: Int) -> Double? { match.output[index].substring.flatMap { Double($0) } }
		guard let r = number(1), let g = number(2), let b = number(3) else { return nil }
		return (r, g, b, number(4) ?? 1)
	}

	public static func rgba(_ r: Double, _ g: Double, _ b: Double, _ a: Double = 1) -> String {
		let alpha = a == 1 ? "1" : String(format: "%g", (a * 100).rounded() / 100)
		return "rgba(\(Int(r.rounded())), \(Int(g.rounded())), \(Int(b.rounded())), \(alpha))"
	}

	public static func hex(_ r: Double, _ g: Double, _ b: Double) -> String {
		String(format: "#%02X%02X%02X", Int(r.rounded()), Int(g.rounded()), Int(b.rounded()))
	}

	/// WCAG contrast against white, with transparency laid over white first.
	public static func contrastOnWhite(_ r: Double, _ g: Double, _ b: Double, _ a: Double = 1) -> Double {
		func linear(_ channel: Double) -> Double {
			let value = (channel * a + 255 * (1 - a)) / 255
			return value <= 0.03928 ? value / 12.92 : pow((value + 0.055) / 1.055, 2.4)
		}
		let luminance = 0.2126 * linear(r) + 0.7152 * linear(g) + 0.0722 * linear(b)
		return 1.05 / (luminance + 0.05)
	}

	/// The same hue, darkened step by step until it reads on white (at least 4.6:1).
	public static func darkenForWhite(_ r: Double, _ g: Double, _ b: Double) -> String {
		var rgb = (r, g, b)
		for _ in 0..<40 {
			let rounded = (rgb.0.rounded(), rgb.1.rounded(), rgb.2.rounded())
			if contrastOnWhite(rounded.0, rounded.1, rounded.2) >= 4.6 { return hex(rounded.0, rounded.1, rounded.2) }
			rgb = (rgb.0 * 0.93, rgb.1 * 0.93, rgb.2 * 0.93)
		}
		return "#333333"
	}
}
