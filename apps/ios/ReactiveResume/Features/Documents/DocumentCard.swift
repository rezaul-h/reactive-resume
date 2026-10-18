import ReactiveResumeKit
import SwiftUI

/// A page of paper: the first page rendered on the device, with the template's preview (resumes) or drawn lines
/// (letters) until the render arrives. The paper is white in both themes, as on the web, so it reads as a document
/// rather than chrome.
struct PaperThumbnail: View {
	let document: DocumentSummary
	let origin: String
	@Environment(SessionModel.self) private var session
	@State private var rendered: UIImage?
	@Environment(\.accessibilityReduceMotion) private var reduceMotion

	var body: some View {
		Rectangle()
			.fill(.white)
			.aspectRatio(1 / 1.4142, contentMode: .fit)
			.overlay {
				if let rendered {
					Image(uiImage: rendered).resizable().scaledToFill().transition(.opacity)
				} else if document.kind == .letter {
					LetterLines()
				} else if let template = document.template,
					let url = URL(string: "\(origin)/templates/jpg/\(template).jpg")
				{
					AsyncImage(
						url: url,
						transaction: Transaction(animation: reduceMotion ? nil : .smooth)
					) { phase in
						if let image = phase.image {
							image.resizable().scaledToFill().transition(.opacity)
						}
					}
				}
			}
			.clipShape(.rect(cornerRadius: 12, style: .continuous))
			.overlay {
				RoundedRectangle(cornerRadius: 12, style: .continuous).strokeBorder(
					Color(.separator), lineWidth: 0.5)
			}
			.accessibilityHidden(true)
			.task(id: renderKey) { await loadRender() }
	}

	/// Re-renders after an edit on the server or a new draft on this device.
	private var renderKey: String {
		let draftKey = "\(document.kind == .resume ? "resume" : "letter"):\(document.documentID)"
		return
			"\(document.id)@\(document.updatedAt.timeIntervalSince1970)@\(session.drafts?.pending.contains(draftKey) == true)"
	}

	private func loadRender() async {
		guard let drafts = session.drafts, let png = await drafts.thumbnail(for: document) else {
			return
		}
		let image = await Self.decode(png)
		withAnimation(reduceMotion ? nil : .smooth) { rendered = image }
	}

	@concurrent private static func decode(_ png: Data) async -> UIImage? {
		UIImage(data: png)?.preparingForDisplay()
	}
}

/// A letter's page from lines: letters have no preview image.
private struct LetterLines: View {
	var body: some View {
		GeometryReader { proxy in
			let width = proxy.size.width
			VStack(alignment: .leading, spacing: width * 0.04) {
				line(0.4, width, height: 0.035)
				line(0.6, width).padding(.bottom, width * 0.06)
				line(0.33, width)
				ForEach(0..<7, id: \.self) { index in line(index % 3 == 2 ? 0.8 : 1, width) }
				line(0.25, width).padding(.top, width * 0.04)
			}
			.padding(width * 0.14)
		}
	}

	private func line(_ fraction: CGFloat, _ width: CGFloat, height: CGFloat = 0.025) -> some View {
		Capsule().fill(.black.opacity(0.1)).frame(
			width: (width * 0.72) * fraction, height: width * height)
	}
}

/// A card in the library grid: paper, title, "Resume · Edited 2 hours ago", the linked job and tags.
struct DocumentCard: View {
	let document: DocumentSummary
	let origin: String
	var selection: Bool?
	var isNew = false
	var compact = false
	@Environment(\.accessibilityReduceMotion) private var reduceMotion

	var body: some View {
		(compact
			? AnyLayout(HStackLayout(alignment: .top, spacing: 12))
			: AnyLayout(VStackLayout(alignment: .leading, spacing: 8))) {
				PaperThumbnail(document: document, origin: origin)
					.frame(width: compact ? 64 : nil)
					.overlay(alignment: .topTrailing) { badges.padding(8) }
					.overlay(alignment: .bottomTrailing) {
						if let selection {
							Image(
								systemName: selection
									? "checkmark.circle.fill" : "circle"
							)
							.font(.title2)
							.symbolRenderingMode(selection ? .palette : .hierarchical)
							.foregroundStyle(
								selection
									? AnyShapeStyle(.white) : AnyShapeStyle(.gray),
								selection ? AnyShapeStyle(.tint) : AnyShapeStyle(.white)
							)
							.background(Circle().fill(.white).padding(2))
							.padding(8)
							.contentTransition(
								reduceMotion ? .identity : .symbolEffect(.replace))
						}
					}
				VStack(alignment: .leading, spacing: 2) {
					if isNew { Text("New").font(.caption.bold()).foregroundStyle(.tint) }
					Text(verbatim: document.name)
						.font(.subheadline.weight(.semibold))
						.lineLimit(2)
					Text(document.meta)
						.font(.caption)
						.foregroundStyle(.secondary)
					if let application = document.application {
						Text(verbatim: "\(application.company) · \(application.role)")
							.font(.caption)
							.foregroundStyle(.secondary)
							.lineLimit(1)
					}
					if !document.tags.isEmpty {
						Text(verbatim: document.tags.map { "#\($0)" }.joined(separator: " "))
							.font(.caption)
							.foregroundStyle(.tint)
							.lineLimit(1)
					}
				}
			}
			.contentShape(.rect)
	}

	@ViewBuilder private var badges: some View {
		HStack(spacing: 4) {
			if document.isPublic { Badge(systemImage: "globe", label: "Public") }
			if document.isLocked { Badge(systemImage: "lock.fill", label: "Locked") }
		}
	}
}

/// A status chip on the paper. The paper is white in both themes, so the chip doesn't follow the theme either.
private struct Badge: View {
	let systemImage: String
	let label: LocalizedStringKey
	@Environment(\.accessibilityReduceMotion) private var reduceMotion

	var body: some View {
		Image(systemName: systemImage)
			.font(.caption2.weight(.semibold))
			.foregroundStyle(.white)
			.frame(width: 22, height: 22)
			.background(.black.opacity(0.75), in: .rect(cornerRadius: 4, style: .continuous))
			.contentTransition(reduceMotion ? .identity : .symbolEffect(.replace))
			.accessibilityLabel(Text(label))
	}
}

extension DocumentSummary {
	var kindLabel: String {
		kind == .resume ? String(localized: "Resume") : String(localized: "Letter")
	}

	/// "Resume · Edited 2 hours ago", or the days left in Trash.
	var meta: String {
		if let days = daysLeftInTrash() {
			return String(localized: "\(kindLabel) · \(days) days left")
		}
		return String(
			localized: "\(kindLabel) · Edited \(updatedAt.formatted(.relative(presentation: .named)))")
	}

	/// What VoiceOver reads for a card.
	var accessibilitySummary: String {
		var parts = [name, meta]
		if isLocked { parts.append(String(localized: "Locked")) }
		if isPublic { parts.append(String(localized: "Public")) }
		if let application { parts.append("\(application.company), \(application.role)") }
		if !tags.isEmpty { parts.append(String(localized: "Tags: \(tags.joined(separator: ", "))")) }
		return parts.joined(separator: ", ")
	}
}
