import Foundation

public struct LocalAtsResult: Sendable {
  public let report: JSONValue?
  public let fullText: String
}

/// The web's PDF checker on the device: native-core pdf.js on the PDF-check engine (`NativeCoreEngine.ats`), so a long
/// check never holds up a preview. The calls can't be interrupted; a caller that cancels just drops the result.
public enum LocalAtsCheck {
  public static func run(pdf: Data, jobDescription: String) async throws -> LocalAtsResult {
    let input: JSONValue = .object(["jobDescription": .string(jobDescription)])
    let value = try await call("ats.checkPdf", input, pdf: pdf)
    return LocalAtsResult(report: value["report"], fullText: value["fullText"]?.string ?? "")
  }

  /// What a parser reads from a PDF (the builder's parser view): pdf.js's text layer without the operator pass, as the
  /// web's parser view reads it, then `ats.parse`.
  public static func parse(pdf: Data) async throws -> JSONValue {
    let raw = try await call("ats.extractPdf", .object(["operatorBudgetMs": .number(0)]), pdf: pdf)
    let input: JSONValue = .object(["raw": raw, "now": .string(Date.now.ISO8601Format())])
    return try JSONValue(data: try await NativeCoreEngine.ats.call("ats.parse", json: input.data()).json)
  }

  /// A file pdf.js can't check comes back as `{ error }`; failing lets the checker offer the server check.
  private static func call(_ method: String, _ input: JSONValue, pdf: Data) async throws -> JSONValue {
    let result = try await NativeCoreEngine.ats.call(method, json: input.data(), blobs: ["pdf": pdf])
    let value = try JSONValue(data: result.json)
    if let code = value["error"]?.string { throw NativeCoreError.failed(unreadableMessage(code)) }
    return value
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
