import PDFKit
import ReactiveResumeKit
import SwiftUI

/// The live page: PDFKit with pinch zoom, floating glass page and zoom controls, and the web's notices for
/// characters a font can't draw and renders that failed (the last pages stay up).
struct PreviewPane: View {
	let preview: PreviewModel
	@State private var controller = PDFController()

	var body: some View {
		ZStack {
			Color(.secondarySystemBackground).ignoresSafeArea()
			if preview.pdf != nil {
				PDFKitView(data: preview.pdf, revision: preview.revision, controller: controller)
					.ignoresSafeArea(edges: .bottom)
			} else if let failure = preview.failure {
				ContentUnavailableView("Couldn't Show the Page", systemImage: "doc.questionmark", description: Text(verbatim: failure))
			} else {
				ProgressView()
			}
		}
		.overlay(alignment: .top) { notices.padding() }
		.overlay(alignment: .bottom) {
			if preview.pdf != nil { controls.padding(.bottom, 12) }
		}
	}

	@ViewBuilder private var notices: some View {
		VStack(spacing: 8) {
			if let failure = preview.failure, preview.pdf != nil {
				Label { Text(verbatim: failure) } icon: { Image(systemName: "exclamationmark.triangle") }
					.notice()
			}
			if let lost = preview.lostCharacters {
				Label(lostCharactersMessage(lost), systemImage: "character.cursor.ibeam").notice()
			}
		}
		.animation(.smooth, value: preview.failure)
		.animation(.smooth, value: preview.lostCharacters)
	}

	/// The web's `getLostCharactersMessage`.
	private func lostCharactersMessage(_ characters: [String]) -> String {
		if characters.isEmpty {
			return String(localized: "Your selected font can't display some characters. They show as “?”. In Design, choose a font that has them.")
		}
		let list = characters.joined(separator: ", ")
		return characters.count == 1
			? String(localized: "Your selected font can't display \(list). It shows as “?”. In Design, choose a font that has it.")
			: String(localized: "Your selected font can't display \(list). They show as “?”. In Design, choose a font that has them.")
	}

	/// Page and zoom controls: the one place besides the page indicator where the design note allows custom glass.
	private var controls: some View {
		GlassEffectContainer(spacing: 12) {
			HStack(spacing: 12) {
				HStack(spacing: 4) {
					Button("Previous Page", systemImage: "chevron.up") { controller.go(by: -1) }
						.disabled(controller.page <= 1)
					Text("\(controller.page) of \(controller.pageCount)")
						.font(.footnote.monospacedDigit())
						.contentTransition(.numericText())
						.accessibilityLabel(Text("Page \(controller.page) of \(controller.pageCount)"))
					Button("Next Page", systemImage: "chevron.down") { controller.go(by: 1) }
						.disabled(controller.page >= controller.pageCount)
				}
				.padding(.horizontal, 8)
				.padding(.vertical, 6)
				.glassEffect(.regular.interactive())
				HStack(spacing: 4) {
					Button("Zoom Out", systemImage: "minus.magnifyingglass") { controller.zoom(by: 1 / 1.25) }
					Button("Fit Page", systemImage: "arrow.up.left.and.down.right.magnifyingglass") { controller.fit() }
					Button("Zoom In", systemImage: "plus.magnifyingglass") { controller.zoom(by: 1.25) }
				}
				.padding(.horizontal, 8)
				.padding(.vertical, 6)
				.glassEffect(.regular.interactive())
			}
			.labelStyle(.iconOnly)
			.buttonStyle(.borderless)
			.imageScale(.large)
		}
	}
}

private extension View {
	func notice() -> some View {
		font(.footnote)
			.padding(.horizontal, 12)
			.padding(.vertical, 8)
			.frame(maxWidth: 480, alignment: .leading)
			.background(.background.secondary, in: .rect(cornerRadius: 12, style: .continuous))
			.transition(.opacity)
	}
}

/// Reads and drives the `PDFView`: current page, page count and zoom.
@MainActor @Observable
final class PDFController {
	private(set) var page = 1
	private(set) var pageCount = 0
	@ObservationIgnored weak var view: PDFView?

	func update() {
		guard let view, let document = view.document else { return }
		pageCount = document.pageCount
		if let current = view.currentPage { page = document.index(for: current) + 1 }
	}

	func go(by delta: Int) {
		guard let view, let document = view.document, let target = document.page(at: page - 1 + delta) else { return }
		view.go(to: target)
	}

	func zoom(by factor: CGFloat) {
		guard let view else { return }
		view.scaleFactor = min(max(view.scaleFactor * factor, view.minScaleFactor), view.maxScaleFactor)
	}

	func fit() {
		guard let view else { return }
		view.scaleFactor = view.scaleFactorForSizeToFit
	}
}

/// `PDFView` for SwiftUI. A new render crossfades over a snapshot of the old pages and keeps the zoom and scroll
/// position, so typing never flashes white or jumps.
private struct PDFKitView: UIViewRepresentable {
	let data: Data?
	let revision: Int
	let controller: PDFController
	@Environment(\.accessibilityReduceMotion) private var reduceMotion

	func makeCoordinator() -> Coordinator { Coordinator(controller: controller) }

	func makeUIView(context: Context) -> PDFView {
		let view = PDFView()
		view.displayMode = .singlePageContinuous
		view.displayDirection = .vertical
		view.autoScales = true
		view.pageShadowsEnabled = true
		view.backgroundColor = .secondarySystemBackground
		controller.view = view
		NotificationCenter.default.addObserver(context.coordinator, selector: #selector(Coordinator.changed), name: .PDFViewPageChanged, object: view)
		return view
	}

	func updateUIView(_ view: PDFView, context: Context) {
		guard context.coordinator.revision != revision, let data, let document = PDFDocument(data: data) else { return }
		let first = view.document == nil
		context.coordinator.revision = revision
		if first {
			view.document = document
			controller.update()
			return
		}
		let zoomed = abs(view.scaleFactor - view.scaleFactorForSizeToFit) > 0.01
		let scale = view.scaleFactor
		let destination = view.currentDestination
		let pageIndex = destination?.page.flatMap { view.document?.index(for: $0) } ?? 0
		let snapshot = view.snapshotView(afterScreenUpdates: false)
		if let snapshot {
			snapshot.frame = view.frame
			view.superview?.addSubview(snapshot)
		}
		view.document = document
		if zoomed { view.scaleFactor = scale } else { view.scaleFactor = view.scaleFactorForSizeToFit }
		if let page = document.page(at: min(pageIndex, document.pageCount - 1)), let point = destination?.point {
			view.go(to: PDFDestination(page: page, at: point))
		}
		controller.update()
		UIView.animate(withDuration: reduceMotion ? 0.15 : 0.25, delay: 0, options: [.curveEaseInOut]) {
			snapshot?.alpha = 0
		} completion: { _ in
			snapshot?.removeFromSuperview()
		}
	}

	@MainActor final class Coordinator: NSObject {
		var revision = -1
		let controller: PDFController
		init(controller: PDFController) { self.controller = controller }
		@objc func changed() { controller.update() }
	}
}
