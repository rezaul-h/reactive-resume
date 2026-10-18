import PDFKit
import ReactiveResumeKit
import SwiftUI

/// The live page: PDFKit with pinch zoom, floating glass page and zoom controls, and the web's notices for
/// characters a font can't draw and renders that failed (the last pages stay up).
struct PreviewPane: View {
	let preview: PreviewModel
	var draft: DraftSession?
	var focusRequest: PageFocus.Request?
	@State private var controller = PDFController()
	@Environment(\.accessibilityReduceMotion) private var reduceMotion

	var body: some View {
		ZStack {
			Color(.secondarySystemBackground).ignoresSafeArea()
			if preview.pdf != nil {
				PDFKitView(
					data: preview.pdf, revision: preview.revision, controller: controller,
					nodes: preview.pageMap?.nodes ?? [], onEdit: edit
				)
				.ignoresSafeArea(edges: .bottom)
			} else if let failure = preview.failure {
				ContentUnavailableView(
					"Couldn't Show the Page", systemImage: "doc.questionmark",
					description: Text(verbatim: failure))
			} else {
				ProgressView()
			}
		}
		.task(id: "\(preview.revision):\(focusRequest?.id.uuidString ?? "")") { await reveal() }
		.overlay(alignment: .top) { notices.padding() }
		.overlay(alignment: .bottom) {
			if preview.pdf != nil { controls.padding(.bottom, 12) }
		}
	}

	private func edit(_ node: ResumePageMap.Node) {
		guard let draft, draft.kind == .resume, let data = draft.content,
			let path = node.writePath(in: data)
		else { return }
		WriteFocus.request(
			documentID: draft.id,
			path: "/"
				+ path.map {
					$0.replacingOccurrences(of: "~", with: "~0").replacingOccurrences(
						of: "/", with: "~1")
				}.joined(separator: "/"))
	}
	private func reveal() async {
		guard let request = focusRequest, let draft, let data = draft.content else { return }
		var path = request.path.split(separator: "/").map {
			String($0).replacingOccurrences(of: "~1", with: "/").replacingOccurrences(of: "~0", with: "~")
		}
		if path.first == "data" { path.removeFirst() }
		let nodes = preview.pageMap?.nodes ?? []
		let target = nodes.filter { node in
			guard let base = node.writePath(in: data) else { return false }
			if base.first == "basics" { return path.first == "basics" || path.first == "picture" }
			if let itemID = node.itemId, let index = path.firstIndex(of: "items"), path.count > index + 1 {
				return ResumeWriteModel.value(data, at: Array(path.prefix(index + 2)))?["id"]?.string
					== itemID
			}
			return node.itemId == nil
				&& ResumeWriteModel.value(data, at: Array(path.prefix(base.count)))
					== ResumeWriteModel.value(data, at: base)
		}.sorted { $0.width * $0.height < $1.width * $1.height }.first
		guard let target else { return }
		// Show on Page opens this tab fresh; the first layout pass would undo an earlier scroll.
		for _ in 0..<20 where controller.view?.window == nil || controller.view?.bounds.isEmpty != false {
			try? await Task.sleep(for: .milliseconds(50))
		}
		try? await Task.sleep(for: .milliseconds(50))
		controller.show(target)
	}

	@ViewBuilder private var notices: some View {
		VStack(spacing: 8) {
			if let failure = preview.failure, preview.pdf != nil {
				Label {
					Text(verbatim: failure)
				} icon: {
					Image(systemName: "exclamationmark.triangle")
				}
				.notice()
			}
			if let lost = preview.lostCharacters {
				Label(lostCharactersMessage(lost), systemImage: "character.cursor.ibeam").notice()
			}
		}
		.animation(reduceMotion ? nil : .smooth, value: preview.failure)
		.animation(reduceMotion ? nil : .smooth, value: preview.lostCharacters)
	}

	/// The web's `getLostCharactersMessage`.
	private func lostCharactersMessage(_ characters: [String]) -> String {
		if characters.isEmpty {
			return String(
				localized:
					"Your selected font can't display some characters. They show as “?”. In Design, choose a font that has them."
			)
		}
		let list = characters.joined(separator: ", ")
		return characters.count == 1
			? String(
				localized:
					"Your selected font can't display \(list). It shows as “?”. In Design, choose a font that has it."
			)
			: String(
				localized:
					"Your selected font can't display \(list). They show as “?”. In Design, choose a font that has them."
			)
	}

	/// Page and zoom controls: the one place besides the page indicator where the design note allows custom glass.
	private var controls: some View {
		GlassEffectContainer(spacing: 12) {
			ViewThatFits(in: .horizontal) {
				controlGroups(horizontal: true)
				controlGroups(horizontal: false)
			}
		}
	}

	private func controlGroups(horizontal: Bool) -> some View {
		(horizontal ? AnyLayout(HStackLayout(spacing: 12)) : AnyLayout(VStackLayout(spacing: 8))) {
			HStack(spacing: 4) {
				Button { controller.go(by: -1) } label: {
					Label("Previous Page", systemImage: "chevron.up").frame(minWidth: 44, minHeight: 44)
				}
				.disabled(controller.page <= 1)
				Text("\(controller.page) of \(controller.pageCount)")
					.font(.footnote.monospacedDigit())
					.contentTransition(reduceMotion ? .identity : .numericText())
					.accessibilityLabel(Text("Page \(controller.page) of \(controller.pageCount)"))
				Button { controller.go(by: 1) } label: {
					Label("Next Page", systemImage: "chevron.down").frame(minWidth: 44, minHeight: 44)
				}
				.disabled(controller.page >= controller.pageCount)
			}
			.padding(.horizontal, 8)
			.padding(.vertical, 6)
			.glassEffect(.regular.interactive())
			HStack(spacing: 4) {
				Button { controller.zoom(by: 1 / 1.25) } label: {
					Label("Zoom Out", systemImage: "minus.magnifyingglass").frame(minWidth: 44, minHeight: 44)
				}
				Button { controller.fit() } label: {
					Label("Fit Page", systemImage: "arrow.up.left.and.down.right.magnifyingglass")
						.frame(minWidth: 44, minHeight: 44)
				}
				Button { controller.zoom(by: 1.25) } label: {
					Label("Zoom In", systemImage: "plus.magnifyingglass").frame(minWidth: 44, minHeight: 44)
				}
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

extension View {
	fileprivate func notice() -> some View {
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

	func show(_ node: ResumePageMap.Node) {
		guard let view, let page = view.document?.page(at: node.page) else { return }
		let bounds = page.bounds(for: .mediaBox)
		let rect = CGRect(
			x: node.x, y: bounds.height - node.y - node.height, width: node.width, height: node.height)
		for pageIndex in 0..<(view.document?.pageCount ?? 0) {
			if let page = view.document?.page(at: pageIndex) {
				for annotation in page.annotations where annotation.userName == "Reactive Resume focus"
				{
					page.removeAnnotation(annotation)
				}
			}
		}
		let highlight = PDFAnnotation(bounds: rect, forType: .square, withProperties: nil)
		highlight.userName = "Reactive Resume focus"
		highlight.color = .tintColor
		page.addAnnotation(highlight)
		view.go(to: rect, on: page)
	}

	func go(by delta: Int) {
		guard let view, let document = view.document, let target = document.page(at: page - 1 + delta)
		else { return }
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
	let nodes: [ResumePageMap.Node]
	let onEdit: (ResumePageMap.Node) -> Void
	@Environment(\.accessibilityReduceMotion) private var reduceMotion

	func makeCoordinator() -> Coordinator { Coordinator(controller: controller) }

	func makeUIView(context: Context) -> PDFView {
		let view = PDFView()
		view.displayMode = .singlePageContinuous
		view.displayDirection = .vertical
		view.autoScales = true
		view.pageShadowsEnabled = true
		view.backgroundColor = .secondarySystemBackground
		let tap = UITapGestureRecognizer(
			target: context.coordinator, action: #selector(Coordinator.tapped(_:)))
		tap.cancelsTouchesInView = false
		view.addGestureRecognizer(tap)
		controller.view = view
		NotificationCenter.default.addObserver(
			context.coordinator, selector: #selector(Coordinator.changed), name: .PDFViewPageChanged,
			object: view)
		return view
	}

	func updateUIView(_ view: PDFView, context: Context) {
		context.coordinator.nodes = nodes
		context.coordinator.onEdit = onEdit
		guard context.coordinator.revision != revision, let data, let document = PDFDocument(data: data)
		else { return }
		let first = view.document == nil
		context.coordinator.revision = revision
		if first {
			view.document = document
			controller.update()
			return
		}
		// Swapping the document moves the first responder, which re-enters SwiftUI's focus update while this view
		// update is still running: AttributeGraph then loops on a cycle and the main thread hangs. Swap afterwards.
		DispatchQueue.main.async { [controller, reduceMotion] in
			Self.replace(view, with: document, controller: controller, reduceMotion: reduceMotion)
		}
	}

	@MainActor private static func replace(
		_ view: PDFView, with document: PDFDocument, controller: PDFController, reduceMotion: Bool
	) {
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
		if let page = document.page(at: min(pageIndex, document.pageCount - 1)),
			let point = destination?.point
		{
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
		var nodes: [ResumePageMap.Node] = []
		var onEdit: ((ResumePageMap.Node) -> Void)?
		let controller: PDFController
		init(controller: PDFController) { self.controller = controller }
		@objc func changed() { controller.update() }
		@objc func tapped(_ gesture: UITapGestureRecognizer) {
			guard let view = controller.view, let document = view.document else { return }
			let point = gesture.location(in: view)
			guard let page = view.page(for: point, nearest: false) else { return }
			let local = view.convert(point, to: page)
			// PDFKit owns hyperlinks and text selection.
			if page.annotation(at: local) != nil || view.currentSelection != nil { return }
			let x = local.x
			let y = page.bounds(for: .mediaBox).height - local.y
			let index = document.index(for: page)
			if let node = nodes.filter({
				$0.page == index && x >= $0.x && x <= $0.x + $0.width && y >= $0.y
					&& y <= $0.y + $0.height
			}).min(by: { $0.width * $0.height < $1.width * $1.height }) {
				onEdit?(node)
			}
		}
	}
}
