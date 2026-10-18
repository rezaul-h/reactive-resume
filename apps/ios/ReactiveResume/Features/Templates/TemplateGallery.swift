import ReactiveResumeKit
import SwiftUI

struct TemplateGallery: View {
  let source: DesignSource
  let origin: String
  @Environment(\.dismiss) private var dismiss
  var body: some View {
    NavigationStack {
      TemplateGalleryContent(current: source.value("template")?.string, origin: origin) { id in
        source.write("template", discrete: true) { $0["template"] = .string(id) }
        dismiss()
      }
      .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
    }
  }
}

struct StandaloneTemplateGallery: View {
  @Environment(SessionModel.self) private var session
  @Environment(Router.self) private var router
  @State private var busy = false
  @State private var error: String?
  var body: some View {
    TemplateGalleryContent(current: nil, origin: session.server) { id in
      guard !busy, let renderer = session.drafts?.renderer, let api = session.drafts?.api else {
        return
      }
      busy = true
      Task {
        defer { busy = false }
        do {
          var data = try await renderer.core("resume.defaults", .object([:]))
          data[path: ["metadata", "template"]] = .string(id)
          let resumeID = try await api.importResume(data: data)
          await session.library?.refresh()
          router.search.append(
            .document(kind: .resume, id: resumeID, name: String(localized: "Untitled resume")))
        } catch { self.error = APIError(error).message }
      }
    }
    .disabled(busy)
    .overlay { if busy { ProgressView("Creating Resume…") } }
    .safeAreaInset(edge: .bottom) { if let error { Text(error).foregroundStyle(.red).padding() } }
  }
}

struct TemplateGalleryContent: View {
  let current: String?
  let origin: String
  let apply: (String) -> Void
  @State private var filter = Filter.all
  @Namespace private var zoom
  @Environment(\.dismiss) private var dismiss
  @Environment(\.dynamicTypeSize) private var typeSize

  enum Filter: String, CaseIterable, Identifiable {
    case all, one, two, ats
    var id: Self { self }
    var title: LocalizedStringKey {
      switch self {
      case .all: "All"
      case .one: "One column"
      case .two: "Two columns"
      case .ats: "ATS-safe"
      }
    }

    func matches(_ template: TemplateCatalog.Template) -> Bool {
      switch self {
      case .all: true
      case .one: template.columns == 1
      case .two: template.columns == 2
      case .ats: template.atsSafe
      }
    }
  }

  var body: some View {
    let shown = TemplateCatalog.all.filter(filter.matches)
    ScrollView {
      LazyVGrid(
        columns: typeSize.isAccessibilitySize
          ? [GridItem()] : [GridItem(.adaptive(minimum: 150), spacing: 16)], spacing: 20
      ) {
        ForEach(shown) { template in
          NavigationLink(value: template) {
            VStack(alignment: .leading, spacing: 6) {
              TemplateThumbnail(id: template.id, origin: origin)
                .overlay(alignment: .topTrailing) {
                  if template.id == current {
                    Image(systemName: "checkmark.circle.fill")
                      .font(.title3)
                      .symbolRenderingMode(.multicolor)
                      .padding(6)
                  }
                }
                .overlay(
                  RoundedRectangle(cornerRadius: 6, style: .continuous).stroke(
                    .tint, lineWidth: template.id == current ? 3 : 0)
                )
                .matchedTransitionSource(id: template.id, in: zoom)
              Text(verbatim: template.name).font(.subheadline.weight(.medium)).foregroundStyle(
                Color.primary)
              Text(TemplateTags(template: template).text).font(.caption).foregroundStyle(
                Color.secondary)
            }
          }
          .buttonStyle(.plain)
          .accessibilityAddTraits(template.id == current ? .isSelected : [])
        }
      }
      .padding()
    }
    .safeAreaInset(edge: .top) {
      Picker("Show Templates", selection: $filter) {
        ForEach(Filter.allCases) { Text($0.title).tag($0) }
      }
      .pickerStyle(.segmented)
      .padding(.horizontal)
      .padding(.bottom, 8)
    }
    .navigationTitle("Templates")
    .navigationSubtitle(Text("\(shown.count) of \(TemplateCatalog.all.count) shown"))
    .navigationBarTitleDisplayMode(.inline)
    .navigationDestination(for: TemplateCatalog.Template.self) { template in
      TemplatePreview(template: template, origin: origin, isCurrent: template.id == current) {
        apply(template.id)
      }
      .navigationTransition(.zoom(sourceID: template.id, in: zoom))
    }
    .sensoryFeedback(.selection, trigger: filter)
  }
}

private struct TemplatePreview: View {
  let template: TemplateCatalog.Template
  let origin: String
  let isCurrent: Bool
  let apply: () -> Void

  var body: some View {
    ScrollView {
      TemplateThumbnail(id: template.id, origin: origin)
        .shadow(color: .black.opacity(0.12), radius: 12, y: 4)
        .padding()
      Text(TemplateTags(template: template).text).foregroundStyle(.secondary)
    }
    .navigationTitle(Text(verbatim: template.name))
    .navigationBarTitleDisplayMode(.inline)
    .safeAreaInset(edge: .bottom) {
      Button(action: apply) {
        Text(isCurrent ? "Current Template" : "Use This Template").frame(maxWidth: .infinity)
      }
      .buttonStyle(.glassProminent)
      .controlSize(.large)
      .disabled(isCurrent)
      .padding()
    }
    .sensoryFeedback(.success, trigger: isCurrent)
  }
}
