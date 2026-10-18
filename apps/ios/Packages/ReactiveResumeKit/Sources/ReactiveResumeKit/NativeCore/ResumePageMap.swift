import Foundation

public struct ResumePageMap: Codable, Sendable {
  public let nodes: [Node]
  public struct Node: Codable, Sendable, Identifiable {
    public let key: String
    public let kind: String
    public let sectionId: String?
    public let itemId: String?
    public let page: Int
    public let x: Double
    public let y: Double
    public let width: Double
    public let height: Double
    public var id: String { "\(page):\(key)" }
    public func writePath(in data: JSONValue) -> [String]? {
      if kind == "header" { return ["basics"] }
      guard let sectionId, ResumeWriteModel.section(data, id: sectionId) != nil else { return nil }
      let path = ResumeWriteModel.sectionPath(sectionId)
      guard let itemId else { return path }
      let itemPath = path + ["items", "@" + itemId]
      return ResumeWriteModel.value(data, at: itemPath) == nil ? nil : itemPath
    }
  }
}
