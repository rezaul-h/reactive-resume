import Foundation

public struct ReflowSection: Sendable, Identifiable {
  public let id: String
  public let type: String
  public let title: String
  public let entries: [JSONValue]
}

public enum ResumeReflow {
  /// Semantic tree owns print order, hidden entries, template exceptions and empty-section filtering.
  public static func sections(data: JSONValue, renderer: DocumentRenderer) async throws
    -> [ReflowSection]
  {
    var result: [ReflowSection] = []
    for (index, page) in (data[path: ["metadata", "layout", "pages"]]?.array ?? []).enumerated() {
      let input: JSONValue = .object([
        "data": data, "template": data[path: ["metadata", "template"]] ?? .null,
        "page": page, "pageNumber": .number(Double(index + 1)), "showHeader": .bool(true),
      ])
      let response = try await renderer.core("resume.semanticTree", input)
      for (id, ids) in order(response["tree"] ?? .null) {
        let source =
          data[path: ["sections", id]]
          ?? data["customSections"]?.array?.first { $0["id"]?.string == id }
        let items: [JSONValue] =
          id == "summary"
          ? [
            .object([
              "id": .string("content"),
              "content": data[path: ["summary", "content"]] ?? .string(""),
            ])
          ] : source?["items"]?.array ?? []
        let entries =
          ids.isEmpty
          ? items.filter { $0["hidden"]?.bool != true }
          : ids.compactMap { itemID in items.first { $0["id"]?.string == itemID } }
        guard !entries.isEmpty else { continue }
        let title = try await renderer.core(
          "resume.sectionTitle", .object(["data": data, "sectionId": .string(id)]))
        result.append(
          ReflowSection(
            id: "\(index):\(id)", type: source?["type"]?.string ?? id, title: title.string ?? id,
            entries: entries))
      }
    }
    return result
  }

  public static func order(_ tree: JSONValue) -> [(String, [String])] {
    if tree["kind"]?.string == "section", let id = tree["id"]?.string {
      func items(_ node: JSONValue) -> [String] {
        if node["kind"]?.string == "item", let id = node["id"]?.string { return [id] }
        return (node["children"]?.array ?? []).flatMap(items)
      }
      return [(id, (tree["children"]?.array ?? []).flatMap(items))]
    }
    return (tree["children"]?.array ?? []).flatMap(order)
  }

  public static func safeURL(_ value: String) -> URL? {
    guard let url = URL(string: value),
      ["https", "http", "mailto", "tel"].contains(url.scheme?.lowercased() ?? "")
    else { return nil }
    return url
  }
}
