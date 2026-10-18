import ReactiveResumeKit
import SwiftUI

struct DocumentsView: View {
	@Environment(SessionModel.self) private var session

	var body: some View {
		if let library = session.library {
			LibraryView(library: library)
		} else {
			ContentUnavailableView {
				Label("No Documents Yet", systemImage: "doc.text")
			} description: {
				Text("Your resumes and cover letters will appear here.")
			}
			.navigationTitle("Documents")
		}
	}
}

/// The library: every resume and letter as paper in a grid, with search (type scopes), tag and sort choices,
/// multi-select with bulk actions, and each card's context menu. Renders from the cache, then refreshes.
private struct LibraryView: View {
	let library: DocumentLibrary
	@Environment(SessionModel.self) private var session
	@Environment(Router.self) private var router
	@Environment(\.zoomNamespace) private var zoom
	@Environment(\.dynamicTypeSize) private var dynamicTypeSize
	@Environment(\.accessibilityReduceMotion) private var reduceMotion
	@State private var actions: LibraryActions
	@State private var filter = DocumentFilter()
	@State private var selecting = false
	@State private var selected: Set<String> = []
	@State private var showingNew = false
	@AppStorage("documents.listView") private var listView = false
	@Namespace private var fallbackZoom

	init(library: DocumentLibrary) {
		self.library = library
		_actions = State(initialValue: LibraryActions(library: library))
	}

	private var shown: [DocumentSummary] { filter.apply(library.documents) }
	private var selection: [DocumentSummary] { shown.filter { selected.contains($0.id) } }

	private var columns: [GridItem] {
		dynamicTypeSize.isAccessibilitySize
			? [GridItem(.flexible())]
			: [GridItem(.adaptive(minimum: 150, maximum: 220), spacing: 20, alignment: .top)]
	}

	var body: some View {
		content
			.navigationTitle(selecting ? Text("\(selection.count) Selected") : Text("Documents"))
			.navigationSubtitle(subtitle)
			.modifier(DocumentSearch(query: $filter.query))
			.searchScopes($filter.kind, activation: .onSearchPresentation) {
				Text("All (\(library.documents.count))").tag(DocumentSummary.Kind?.none)
				Text("Resumes (\(library.documents.filter { $0.kind == .resume }.count))").tag(
					DocumentSummary.Kind?.some(.resume))
				Text("Letters (\(library.documents.filter { $0.kind == .letter }.count))").tag(
					DocumentSummary.Kind?.some(.letter))
			}
			.toolbar { toolbar }
			.toolbar(selecting ? .hidden : .automatic, for: .tabBar)
			.sheet(isPresented: $showingNew) { NewDocumentSheet(library: library, onOpen: open) }
			.libraryActions(actions, onOpen: open)
			.animation(reduceMotion ? nil : .smooth, value: filter)
			.animation(reduceMotion ? nil : .smooth, value: selecting)
	}

	private var subtitle: Text {
		if library.isOffline { return Text("Offline") }
		if library.error != nil, library.hasLoaded { return Text("Couldn’t refresh") }
		return Text(verbatim: "")
	}

	@ViewBuilder private var content: some View {
		if !library.hasLoaded {
			if let error = library.error {
				ContentUnavailableView {
					Label(
						"Couldn’t Load Documents",
						systemImage: error.isOffline ? "wifi.slash" : "exclamationmark.triangle"
					)
				} description: {
					Text(verbatim: error.message)
				} actions: {
					Button("Try Again") { Task { await library.refresh() } }
						.buttonStyle(.borderedProminent)
				}
			} else {
				skeleton
			}
		} else if library.documents.isEmpty {
			ContentUnavailableView {
				Label("No Documents Yet", systemImage: "doc.text")
			} description: {
				Text("Import the resume you have, or start a new one.")
			} actions: {
				Button("New Resume") { showingNew = true }
					.buttonStyle(.borderedProminent)
			}
		} else if shown.isEmpty {
			ContentUnavailableView {
				Label(
					filter.query.isEmpty
						? "Nothing Matches These Filters" : "No Results for “\(filter.query)”",
					systemImage: "magnifyingglass"
				)
			} description: {
				Text("Search covers titles, tags and linked applications.")
			} actions: {
				Button("Clear Search and Filters") { filter = DocumentFilter() }
			}
		} else {
			if listView {
				List(shown) { card($0) }.refreshable { await library.refresh() }
			} else {
				grid
			}
		}
	}

	private var grid: some View {
		ScrollView {
			LazyVGrid(columns: columns, spacing: 24) {
				ForEach(shown) { document in
					card(document)
				}
			}
			.padding()
		}
		.refreshable { await library.refresh() }
	}

	private func card(_ document: DocumentSummary) -> some View {
		let isSelected = selected.contains(document.id)
		return Button {
			if selecting { toggle(document) } else { open(document) }
		} label: {
			DocumentCard(
				document: document, origin: library.origin, selection: selecting ? isSelected : nil,
				isNew: library.newDocumentIDs.contains(document.id), compact: listView
			)
			.matchedTransitionSource(id: document.id, in: zoom ?? fallbackZoom)
		}
		.buttonStyle(.plain)
		.contextMenu {
			DocumentMenu(
				document: document,
				actions: actions,
				onOpen: { open(document) },
				onSelect: selecting ? nil : { startSelecting(with: document) }
			)
		} preview: {
			// Context menu previews are hosted outside this view's environment.
			PaperThumbnail(document: document, origin: library.origin).frame(width: 300).environment(session)
		}
		.accessibilityElement(children: .combine)
		.accessibilityLabel(
			Text(
				verbatim: document.accessibilitySummary
					+ (library.newDocumentIDs.contains(document.id)
						? ", " + String(localized: "New") : ""))
		)
		.accessibilityAddTraits(selecting && isSelected ? [.isButton, .isSelected] : .isButton)
		.accessibilityActions {
			DocumentMenu(
				document: document, actions: actions, onOpen: { open(document) },
				onSelect: selecting ? nil : { startSelecting(with: document) })
		}
		.task(id: document.updatedAt) { await library.loadTemplate(for: document) }
	}

	private var skeleton: some View {
		ScrollView {
			LazyVGrid(columns: columns, spacing: 24) {
				ForEach(0..<6, id: \.self) { index in
					DocumentCard(
						document: DocumentSummary(
							kind: .resume, documentID: "\(index)",
							name: "Placeholder resume", createdAt: .now,
							updatedAt: .now),
						origin: library.origin
					)
				}
			}
			.padding()
		}
		.redacted(reason: .placeholder)
		.disabled(true)
	}

	@ToolbarContentBuilder private var toolbar: some ToolbarContent {
		if selecting {
			ToolbarItem(placement: .topBarLeading) {
				let all = !shown.isEmpty && selection.count == shown.count
				Button(all ? "Deselect All" : "Select All") {
					selected = all ? [] : Set(shown.map(\.id))
				}
			}
			ToolbarItem(placement: .confirmationAction) {
				Button("Done") { stopSelecting() }
			}
			ToolbarItemGroup(placement: .bottomBar) {
				Group {
					Button("Tags", systemImage: "tag") {
						actions.tagging = DocumentBatch(documents: selection)
					}
					Menu("Sharing", systemImage: "globe") {
						Button("Make Public", systemImage: "globe") {
							Task { await actions.setPublic(selection, true) }
						}
						Button("Make Private", systemImage: "eye.slash") {
							Task { await actions.setPublic(selection, false) }
						}
					}
					Menu("Lock", systemImage: "lock") {
						Button("Lock Editing", systemImage: "lock") {
							Task { await actions.setLocked(selection, true) }
						}
						Button("Unlock", systemImage: "lock.open") {
							Task { await actions.setLocked(selection, false) }
						}
					}
					Spacer()
					Button("Move to Trash", systemImage: "trash", role: .destructive) {
						let documents = selection
						Task {
							await actions.trash(documents)
							stopSelecting()
						}
					}
				}
				.disabled(selection.isEmpty)
			}
		} else {
			ToolbarItem(placement: .primaryAction) {
				Button("New", systemImage: "plus") { showingNew = true }
					.keyboardShortcut("n")
			}
			ToolbarItem(placement: .secondaryAction) {
				filterMenu
			}
			ToolbarItem(placement: .secondaryAction) {
				Button("Select", systemImage: "checkmark.circle") { selecting = true }
					.disabled(library.documents.isEmpty)
			}
			ToolbarItem(placement: .secondaryAction) {
				Button("Trash", systemImage: "trash") { router.documents.append(.trash) }
			}
		}
	}

	private var filterMenu: some View {
		Menu {
			Toggle("List View", systemImage: "list.bullet", isOn: $listView)
			Button("ATS Checker", systemImage: "doc.text.magnifyingglass") {
				router.documents.append(.atsChecker)
			}
			Button("Template Gallery", systemImage: "rectangle.grid.2x2") {
				router.documents.append(.templates)
			}
			Picker("Sort By", systemImage: "arrow.up.arrow.down", selection: $filter.sort) {
				Text("Last Edited").tag(DocumentFilter.Sort.edited)
				Text("Name").tag(DocumentFilter.Sort.name)
				Text("Created").tag(DocumentFilter.Sort.created)
			}
			Picker("Type", systemImage: "doc.on.doc", selection: $filter.kind) {
				Text("All (\(library.documents.count))").tag(DocumentSummary.Kind?.none)
				Text("Resumes (\(library.documents.filter { $0.kind == .resume }.count))").tag(
					DocumentSummary.Kind?.some(.resume))
				Text("Letters (\(library.documents.filter { $0.kind == .letter }.count))").tag(
					DocumentSummary.Kind?.some(.letter))
			}
			let tags = DocumentFilter.tags(in: library.documents)
			if !tags.isEmpty || library.documents.contains(where: \.isPublic) {
				Section("Filter") {
					if library.documents.contains(where: \.isPublic) {
						Toggle("Public", systemImage: "globe", isOn: $filter.publicOnly)
					}
					ForEach(tags, id: \.self) { tag in
						Toggle(
							isOn: Binding {
								filter.tags.contains(tag)
							} set: { on in
								if on {
									filter.tags.insert(tag)
								} else {
									filter.tags.remove(tag)
								}
							}
						) {
							Text(verbatim: "#\(tag)")
						}
					}
				}
			}
			if filter.isFiltering {
				Button("Clear Filters", systemImage: "xmark.circle") { filter = DocumentFilter() }
			}
		} label: {
			Label(
				"Sort and Filter",
				systemImage: filter.isFiltering || filter.sort != .edited
					? "line.3.horizontal.decrease.circle.fill" : "line.3.horizontal.decrease.circle"
			)
		}
	}

	private func open(_ document: DocumentSummary) {
		router.open(document)
	}

	private func open(_ route: Route) {
		router.documents.append(route)
	}

	private func toggle(_ document: DocumentSummary) {
		if selected.contains(document.id) {
			selected.remove(document.id)
		} else {
			selected.insert(document.id)
		}
	}

	private func startSelecting(with document: DocumentSummary) {
		selected = [document.id]
		selecting = true
	}

	private func stopSelecting() {
		selecting = false
		selected = []
	}
}

private struct DocumentSearch: ViewModifier {
	@Binding var query: String
	@Environment(\.horizontalSizeClass) private var sizeClass
	func body(content: Content) -> some View {
		if sizeClass == .regular {
			content.safeAreaInset(edge: .top) {
				TextField("Titles, tags and applications", text: $query)
					.textFieldStyle(.roundedBorder).padding(.horizontal).padding(.bottom, 8)
			}
		} else {
			content.searchable(
				text: $query, placement: .navigationBarDrawer(displayMode: .always),
				prompt: Text("Titles, tags and applications"))
		}
	}
}
