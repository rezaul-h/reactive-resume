import ReactiveResumeKit
import SwiftUI

struct PublicReflowView: View {
  let data: JSONValue
  let sections: [ReflowSection]
  private var basics: JSONValue { data["basics"] ?? .null }
  var body: some View {
    ScrollView {
      VStack(alignment: .leading, spacing: 24) {
        VStack(alignment: .leading, spacing: 8) {
          Text(basics["name"]?.string ?? "").font(.largeTitle.bold()).accessibilityAddTraits(
            .isHeader)
          Text(
            ["headline", "location"].compactMap { basics[$0]?.string }.filter { !$0.isEmpty }
              .joined(separator: " · ")
          ).foregroundStyle(.secondary)
          contact(basics["email"]?.string, prefix: "mailto:")
          contact(basics["phone"]?.string, prefix: "tel:")
          if let value = basics[path: ["website", "url"]]?.string { contact(value, prefix: "") }
          ForEach(Array((basics["customFields"]?.array ?? []).enumerated()), id: \.offset) {
            _, field in
            if let url = ResumeReflow.safeURL(field["link"]?.string ?? "") {
              Link(field["text"]?.string ?? url.absoluteString, destination: url)
            } else {
              Text(field["text"]?.string ?? "")
            }
          }
        }
        ForEach(sections) { section in
          VStack(alignment: .leading, spacing: 16) {
            Text(section.title).font(.title2.bold()).accessibilityAddTraits(.isHeader)
            Divider()
            ForEach(Array(section.entries.enumerated()), id: \.offset) { _, entry in
              PublicReflowEntry(type: section.type, entry: entry)
            }
          }
        }
        Text("Made with Reactive Resume").font(.footnote).foregroundStyle(.secondary)
      }
      .padding().frame(maxWidth: 760, alignment: .leading).frame(maxWidth: .infinity)
    }
    .textSelection(.enabled)
    .environment(
      \.openURL,
      OpenURLAction { url in
        ResumeReflow.safeURL(url.absoluteString) == nil ? .discarded : .systemAction
      })
  }
  @ViewBuilder private func contact(_ value: String?, prefix: String) -> some View {
    if let value, !value.isEmpty, let url = ResumeReflow.safeURL(prefix + value) {
      Link(value, destination: url)
    }
  }
}

private struct PublicReflowEntry: View {
  let type: String
  let entry: JSONValue
  private var shape: (title: [String], detail: [String]) {
    switch type {
    case "experience": (["position", "company"], ["company", "period", "location"])
    case "education": (["school"], ["degree", "area", "grade", "period", "location"])
    case "skills": (["name"], ["proficiency"])
    case "languages": (["language"], ["fluency"])
    case "awards": (["title"], ["awarder", "date"])
    case "certifications": (["title"], ["issuer", "date"])
    case "publications": (["title"], ["publisher", "date"])
    case "volunteer": (["organization"], ["period", "location"])
    case "references": (["name"], ["position", "phone"])
    case "profiles": (["network"], ["username"])
    default: (["name", "title"], ["period"])
    }
  }
  private var title: String {
    shape.title.compactMap { entry[$0]?.string }.first { !$0.isEmpty } ?? ""
  }
  var body: some View {
    VStack(alignment: .leading, spacing: 6) {
      if !title.isEmpty { Text(title).font(.headline) }
      let detail = shape.detail.compactMap { entry[$0]?.string }.filter {
        !$0.isEmpty && $0 != title
      }.joined(separator: " · ")
      if !detail.isEmpty { Text(detail).font(.subheadline).foregroundStyle(.secondary) }
      if let url = ResumeReflow.safeURL(
        entry["url"]?.string ?? entry[path: ["website", "url"]]?.string ?? "")
      {
        Link(
          entry[path: ["website", "label"]]?.string.flatMap { $0.isEmpty ? nil : $0 }
            ?? url.absoluteString, destination: url)
      }
      if let words = entry["keywords"]?.array?.compactMap(\.string), !words.isEmpty {
        Text(words.joined(separator: ", ")).foregroundStyle(.secondary)
      }
      PublicRichText(html: entry["content"]?.string ?? entry["description"]?.string ?? "")
      ForEach(Array((entry["roles"]?.array ?? []).enumerated()), id: \.offset) { _, role in
        Text(role["position"]?.string ?? "").font(.headline)
        Text(role["period"]?.string ?? "").foregroundStyle(.secondary)
        PublicRichText(html: role["description"]?.string ?? "")
      }
    }
  }
}

private struct PublicRichText: View {
  let html: String
  @State private var text = AttributedString()
  var body: some View {
    Text(text).task(id: html) {
      text = await Task.detached {
        guard let value = try? RichTextHTML.load(html).text else { return AttributedString(html) }
        var rendered = AttributedString()
        var counters: [String: Int] = [:]
        var start = value.startIndex
        while start < value.endIndex {
          let end = value.characters[start...].firstIndex(of: "\n") ?? value.endIndex
          let part = AttributedString(value[start..<end])
          if let list = part.runs.first?[RichTextListsAttribute.self]?.last {
            let count = counters[list.id] ?? list.start
            counters[list.id] = count + 1
            rendered.append(AttributedString(list.ordered ? "\(count). " : "• "))
          }
          rendered.append(part)
          if end == value.endIndex { break }
          rendered.append(AttributedString("\n"))
          start = value.characters.index(after: end)
        }
        return rendered
      }.value
    }
  }
}
