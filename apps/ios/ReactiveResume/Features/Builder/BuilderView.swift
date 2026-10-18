import BackgroundTasks
import ReactiveResumeKit
import SwiftUI

/// The builder's panels. The web has Write, Design and Check modes plus Page on phones; Share, History and Export
/// are its bar actions.
enum BuilderPanel: String, CaseIterable, Identifiable {
	case write, page, design, check, share, history, export, assistant

	var id: Self { self }

	var title: LocalizedStringKey {
		switch self {
		case .assistant: "Assistant"
		case .write: "Write"
		case .page: "Page"
		case .design: "Design"
		case .check: "Check"
		case .share: "Share"
		case .history: "History"
		case .export: "Export"
		}
	}

	var systemImage: String {
		switch self {
		case .assistant: "sparkles"
		case .write: "square.and.pencil"
		case .page: "doc.richtext"
		case .design: "paintpalette"
		case .check: "checkmark.seal"
		case .share: "link"
		case .history: "clock.arrow.circlepath"
		case .export: "square.and.arrow.up"
		}
	}

	/// The segmented modes; letters have no Check (as on the web).
	static func modes(_ kind: DocumentAPI.Kind) -> [BuilderPanel] {
		kind == .resume ? [.write, .page, .design, .check] : [.write, .page, .design]
	}

	/// The "More Panels" menu; letters have no public link.
	static func more(_ kind: DocumentAPI.Kind) -> [BuilderPanel] {
		kind == .resume ? [.assistant, .share, .history, .export] : [.assistant, .history, .export]
	}
}

/// A resume or letter open for editing: draft, save status, undo/redo, the panels and the live page.
struct BuilderView: View {
	let kind: DocumentSummary.Kind
	let id: String
	let name: String
	var initialPanel: BuilderPanel = .write
	@Environment(SessionModel.self) private var session

	var body: some View {
		if let drafts = session.drafts {
			BuilderContent(
				drafts: drafts, library: session.library, kind: kind == .resume ? .resume : .letter,
				id: id,
				name: name, initialPanel: initialPanel)
		} else {
			ContentUnavailableView("Signed Out", systemImage: "person.crop.circle.badge.xmark")
		}
	}
}

private struct BuilderContent: View {
	let drafts: DraftStore
	let library: DocumentLibrary?
	let name: String
	@State private var draft: DraftSession
	@State private var preview: PreviewModel
	@State private var panel: BuilderPanel = .write
	@State private var writingReview = WritingReviewState()
	@State private var pageFocus: PageFocus.Request?
	/// A conflict found while an editor sheet is open can't present over it; the toolbar offers it again.
	@State private var showingConflict = false
	@State private var writeFocus: WriteFocus.Request?
	@Environment(\.horizontalSizeClass) private var sizeClass
	@Environment(\.undoManager) private var undoManager
	@Environment(\.scenePhase) private var scenePhase

	init(
		drafts: DraftStore, library: DocumentLibrary?, kind: DocumentAPI.Kind, id: String, name: String,
		initialPanel: BuilderPanel
	) {
		self.drafts = drafts
		self.library = library
		self.name = name
		_panel = State(initialValue: initialPanel)
		_draft = State(initialValue: drafts.session(kind, id: id))
		_preview = State(initialValue: PreviewModel(renderer: drafts.renderer))
	}

	private var isWide: Bool { sizeClass == .regular }

	var body: some View {
		content
			.navigationTitle(Text(verbatim: draft.document?["name"]?.string ?? name))
			.navigationSubtitle(statusText)
			.announceChanges(statusMessage)
			.navigationBarTitleDisplayMode(.inline)
			.toolbar { toolbar }
			.toolbar(.hidden, for: .tabBar)
			.task { await open() }
			.task { await draft.observeUpdates() }
			.onChange(of: draft.changes) { requestRender() }
			.onReceive(NotificationCenter.default.publisher(for: WriteFocus.notification)) {
				notification in
				if notification.userInfo?["documentID"] as? String == draft.id,
					let path = notification.userInfo?["path"] as? String
				{
					writeFocus = WriteFocus.Request(path: path)
					panel = .write
				}
			}
			.onReceive(NotificationCenter.default.publisher(for: PageFocus.notification)) {
				notification in
				if notification.userInfo?["documentID"] as? String == draft.id,
					let path = notification.userInfo?["path"] as? String
				{
					pageFocus = .init(path: path)
					panel = .page
				}
			}
			.onChange(of: draft.historyEvent) { _, event in mirror(event) }
			.onChange(of: scenePhase) { _, phase in
				if phase == .active { Task { await draft.refresh() } }
				if phase == .background { Task { await drafts.leave(draft) } }
			}
			.onDisappear {
				Task {
					await drafts.leave(draft)
					await library?.refresh()
				}
			}
			.onChange(of: draft.conflict != nil, initial: true) { _, open in showingConflict = open }
			.sheet(isPresented: Binding(get: { showingConflict && draft.conflict != nil }, set: { showingConflict = $0 })) {
				ConflictSheet(draft: draft)
			}
			.sensoryFeedback(.success, trigger: draft.status == .saved)
	}

	@ViewBuilder private var content: some View {
		if let error = draft.loadError {
			ContentUnavailableView {
				Label(
					"Couldn't Open This Document",
					systemImage: error == .offline ? "wifi.slash" : "exclamationmark.triangle")
			} description: {
				Text(error.message)
			} actions: {
				Button("Try Again") { Task { await open() } }.buttonStyle(.bordered)
			}
		} else if draft.document == nil {
			ProgressView()
		} else if isWide {
			// iPad: the panel beside the page, which is always visible.
			HStack(spacing: 0) {
				panelView(panel == .page ? .write : panel)
					.frame(minWidth: 360, idealWidth: 420, maxWidth: 480)
				Divider().ignoresSafeArea()
				PreviewPane(preview: preview, draft: draft, focusRequest: pageFocus)
			}
		} else if panel == .page || panel == .design {
			// iPhone: Design is a sheet over the page, so every change shows above it.
			PreviewPane(preview: preview, draft: draft, focusRequest: pageFocus)
				.sheet(
					isPresented: Binding {
						panel == .design
					} set: {
						if !$0 { panel = .page }
					}
				) { designSheet }
		} else {
			panelView(panel)
		}
	}

	@ViewBuilder private func panelView(_ panel: BuilderPanel) -> some View {
		switch panel {
		case .assistant:
			AgentThreadsView(draft: draft, renderer: drafts.renderer)
		case .write:
			if draft.kind == .resume {
				BasicsForm(draft: draft, focusRequest: writeFocus)
			} else {
				LetterWritePanel(
					draft: draft, api: drafts.api, renderer: drafts.renderer, library: library
				) { self.panel = .design }
			}
		case .export:
			ExportPanel(draft: draft, renderer: drafts.renderer)
		case .design:
			DesignPanel(draft: draft, origin: drafts.api.origin, renderer: drafts.renderer)
		case .check:
			CheckPanel(
				draft: draft, preview: preview, renderer: drafts.renderer, writingReview: writingReview
			) { self.panel = .write }
		case .share:
			SharePanel(draft: draft, api: drafts.api, username: library?.username)
		case .history:
			HistoryPanel(draft: draft, renderer: drafts.renderer)
		case .page:
			PreviewPane(preview: preview, draft: draft, focusRequest: pageFocus)
		}
	}

	private var designSheet: some View {
		NavigationStack {
			DesignPanel(draft: draft, origin: drafts.api.origin, renderer: drafts.renderer)
				.navigationTitle("Design")
				.navigationBarTitleDisplayMode(.inline)
				.toolbar {
					ToolbarItemGroup(placement: .topBarLeading) {
						Button("Undo", systemImage: "arrow.uturn.backward") { performUndo() }
							.disabled(
								!draft.canUndo)
						Button("Redo", systemImage: "arrow.uturn.forward") { performRedo() }
							.disabled(
								!draft.canRedo)
					}
					ToolbarItem(placement: .confirmationAction) { Button("Done") { panel = .page } }
				}
		}
		.presentationDetents([.medium, .large])
		.presentationBackgroundInteraction(.enabled(upThrough: .medium))
	}

	@ToolbarContentBuilder private var toolbar: some ToolbarContent {
		ToolbarItemGroup(placement: .topBarTrailing) {
			if draft.conflict != nil {
				Button("Resolve Conflict", systemImage: "exclamationmark.icloud") {
					showingConflict = false
					Task { showingConflict = true }
				}
			}
			if draft.status == .error, draft.conflict == nil, draft.hasUnsavedChanges {
				Button("Retry Saving", systemImage: "arrow.clockwise.icloud") { draft.retry() }
			}
			Button("Undo", systemImage: "arrow.uturn.backward") { performUndo() }
				.disabled(!draft.canUndo)
				.keyboardShortcut("z", modifiers: .command)
			Button("Redo", systemImage: "arrow.uturn.forward") { performRedo() }
				.disabled(!draft.canRedo)
				.keyboardShortcut("z", modifiers: [.command, .shift])
		}
		ToolbarItem(placement: .bottomBar) {
			Picker("Panel", selection: $panel) {
				ForEach(BuilderPanel.modes(draft.kind).filter { !isWide || $0 != .page }) { panel in
					Text(panel.title).tag(panel)
				}
			}
			.accessiblePickerStyle()
		}
		ToolbarSpacer(.flexible, placement: .bottomBar)
		ToolbarItem(placement: .bottomBar) {
			Menu("More Panels", systemImage: "ellipsis") {
				Picker("Panel", selection: $panel) {
					ForEach(BuilderPanel.more(draft.kind)) { panel in
						Label(panel.title, systemImage: panel.systemImage).tag(panel)
					}
				}
			}
		}
	}

	private var statusText: Text { Text(verbatim: statusMessage) }

	private var statusMessage: String {
		if draft.isLocked { return String(localized: "Locked") }
		return switch draft.status {
		case .idle, .saved: String(localized: "Saved")
		case .saving: String(localized: "Saving…")
		case .offline: String(localized: "Offline · saved on this device")
		case .error: String(localized: "Not saved")
		}
	}

	private func open() async {
		// The session outlives this screen: coming back refreshes it instead of opening it again.
		if draft.document == nil { await draft.open() } else { await draft.refresh() }
		requestRender()
	}

	private func requestRender() {
		guard let document = draft.document else { return }
		preview.request(
			draft.kind == .resume ? .resume(data: document["data"] ?? .null) : .letter(document))
	}

	// MARK: Undo (mirrored into the scene's UndoManager, so shake to undo and ⌘Z work)

	private func mirror(_ event: DraftSession.HistoryEvent) {
		guard let undoManager else { return }
		switch event {
		case .step: registerUndo(undoManager)
		case .reset: undoManager.removeAllActions(withTarget: draft)
		}
	}

	private func registerUndo(_ manager: UndoManager) {
		manager.registerUndo(withTarget: draft) { draft in
			MainActor.assumeIsolated {
				draft.undo()
				registerRedo(manager)
			}
		}
	}

	private func registerRedo(_ manager: UndoManager) {
		manager.registerUndo(withTarget: draft) { draft in
			MainActor.assumeIsolated {
				draft.redo()
				registerUndo(manager)
			}
		}
	}

	private func performUndo() {
		if let undoManager, undoManager.canUndo { undoManager.undo() } else { draft.undo() }
	}

	private func performRedo() {
		if let undoManager, undoManager.canRedo { undoManager.redo() } else { draft.redo() }
	}
}

/// "This resume changed elsewhere": keep mine, take theirs, or save a copy.
private struct ConflictSheet: View {
	@Environment(SessionModel.self) private var session
	let draft: DraftSession
	@State private var working = false
	@State private var failed = false
	@State private var confirmTheirs = false

	var body: some View {
		NavigationStack {
			Form {
				Section {
					Text(
						"Changes to “\(draft.conflict?["name"]?.string ?? "")” were saved on another device. Your edits are still on this device. Choose which version to keep."
					)
					if draft.conflict?["isLocked"]?.bool == true {
						Label(
							"This document is locked. Unlock it before keeping your edits here, or save a copy.",
							systemImage: "lock.fill"
						)
						.foregroundStyle(.orange)
					}
				}
				Section {
					choice(
						"Keep Mine", detail: "Save your version over theirs.",
						systemImage: "iphone",
						resolution: .keepMine
					)
					.disabled(draft.conflict?["isLocked"]?.bool == true)
					Button {
						confirmTheirs = true
					} label: {
						row(
							"Take Theirs",
							detail:
								"Discard your edits on this device and load the saved version.",
							systemImage: "icloud.and.arrow.down")
					}
					choice(
						"Save a Copy",
						detail: "Save yours as a new document and keep theirs here.",
						systemImage: "plus.square.on.square", resolution: .saveCopy)
				} footer: {
					if failed {
						Label(
							"Couldn't reach the server. Your edits are still on this device. Try again.",
							systemImage: "exclamationmark.triangle")
					}
				}
			}
			.disabled(working)
			.navigationTitle(
				draft.kind == .resume
					? Text("This resume changed elsewhere") : Text("This letter changed elsewhere")
			)
			.navigationBarTitleDisplayMode(.inline)
			.confirmationDialog(
				"Discard your edits on this device?", isPresented: $confirmTheirs,
				titleVisibility: .visible
			) {
				Button("Take Theirs", role: .destructive) { resolve(.takeTheirs) }
			} message: {
				Text("Your changes on this device will be replaced by the saved version.")
			}
		}
		.interactiveDismissDisabled()
		.presentationDetents([.medium, .large])
	}

	private func choice(
		_ title: LocalizedStringKey, detail: LocalizedStringKey, systemImage: String,
		resolution: DraftSession.Resolution
	) -> some View {
		Button {
			resolve(resolution)
		} label: {
			row(title, detail: detail, systemImage: systemImage)
		}
	}

	private func row(_ title: LocalizedStringKey, detail: LocalizedStringKey, systemImage: String)
		-> some View
	{
		Label {
			VStack(alignment: .leading, spacing: 2) {
				Text(title).font(.body.weight(.semibold)).foregroundStyle(Color.primary)
				Text(detail).font(.footnote).foregroundStyle(Color.secondary)
			}
		} icon: {
			Image(systemName: systemImage)
		}
	}

	private func resolve(_ resolution: DraftSession.Resolution) {
		working = true
		failed = false
		Task {
			do {
				try await draft.resolve(resolution)
				if resolution == .saveCopy, let id = draft.lastSavedCopyID {
					session.library?.markNew(
						kind: draft.kind == .resume ? .resume : .letter, id: id)
					await session.library?.refresh()
				}
			} catch { failed = true }
			working = false
		}
	}
}

/// Schedules the background replay when drafts are waiting (the system picks the time).
enum DraftReplay {
	static let taskIdentifier = "me.rxresu.drafts.replay"

	static func schedule() {
		let request = BGAppRefreshTaskRequest(identifier: taskIdentifier)
		request.earliestBeginDate = .now.addingTimeInterval(15 * 60)
		try? BGTaskScheduler.shared.submit(request)
	}
}
