import Foundation

public struct LocalAtsResult: Sendable {
  public let report: JSONValue?
  public let fullText: String
  public let parser: JSONValue?
}

public enum LocalAtsCheck {
  /// Preferred path shared with web. Before AND-FIX1 merges, keep PDFKit parser output local and unscored.
  public static func run(pdf: Data, jobDescription: String) async throws -> LocalAtsResult {
    do {
      let input: JSONValue = .object(["jobDescription": .string(jobDescription)])
      let result = try await NativeCoreEngine.shared.call(
        "ats.checkPdf", json: input.data(), blobs: ["pdf": pdf])
      let value = try JSONValue(data: result.json)
      // A file pdf.js can't check comes back as `{ error }`; failing lets the screen offer the server check.
      if let code = value["error"]?.string { throw NativeCoreError.failed(unreadableMessage(code)) }
      return LocalAtsResult(
        report: value["report"], fullText: value["fullText"]?.string ?? "", parser: nil)
    } catch {
      guard String(describing: error).contains("Unknown method") else { throw error }
    }
    #if canImport(PDFKit)
      guard
        let raw = await Task.detached(
          priority: .userInitiated, operation: { PDFTextExtraction.raw(pdf) }
        ).value
      else {
        throw NativeCoreError.failed("This PDF could not be read on this device.")
      }
      let input: JSONValue = .object(["raw": raw, "now": .string(Date.now.ISO8601Format())])
      let result = try await NativeCoreEngine.shared.call("ats.parse", json: input.data())
      let parser = try JSONValue(data: result.json)
      return LocalAtsResult(
        report: nil,
        fullText: parser["lines"]?.array?.compactMap(\.string).joined(separator: "\n") ?? "",
        parser: parser)
    #else
      throw NativeCoreError.failed("PDF extraction is available on iOS.")
    #endif
  }

  static func unreadableMessage(_ code: String) -> String {
    switch code {
    case "too-large": String(localized: "This PDF is larger than 25 MB.")
    case "password": String(localized: "This PDF is password protected.")
    case "unreadable": String(localized: "This file isn't a PDF.")
    default: String(localized: "This PDF couldn't be read on this device.")
    }
  }
}
