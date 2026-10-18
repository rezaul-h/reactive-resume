import Foundation
import HTTPTypes
import OpenAPIRuntime

extension DocumentAPI {
  /// Password grants belong to this viewer only, never the shared account cookie jar or disk cache.
  public func publicReader() -> DocumentAPI {
    let configuration = URLSessionConfiguration.ephemeral
    configuration.urlCache = nil
    return DocumentAPI(
      origin: origin, credential: credential, session: URLSession(configuration: configuration))
  }

  /// Native checker contract: multipart upload, not AI parsing. Server discards the file after checking.
  public func checkPDF(_ bytes: Data, jobDescription: String) async throws -> JSONValue {
    try await pdfUpload(bytes, path: "/pdf-checks", fields: ["jobDescription": jobDescription])
  }

  public func importCheckedPDF(_ bytes: Data) async throws -> String {
    let result = try await pdfUpload(
      bytes, path: "/resumes/file-imports", fields: ["format": "PDF"])
    guard let id = result.string else { throw APIError.invalidResponse }
    return id
  }

  private func pdfUpload(_ bytes: Data, path: String, fields: [String: String]) async throws
    -> JSONValue
  {
    let boundary = UUID().uuidString
    var body = Data()
    func append(_ text: String) { body.append(Data(text.utf8)) }
    for (key, value) in fields {
      append("--\(boundary)\r\nContent-Disposition: form-data; name=\"\(key)\"\r\n\r\n\(value)\r\n")
    }
    append(
      "--\(boundary)\r\nContent-Disposition: form-data; name=\"file\"; filename=\"resume.pdf\"\r\nContent-Type: application/pdf\r\n\r\n"
    )
    body.append(bytes)
    append("\r\n--\(boundary)--\r\n")
    guard let base = URL(string: origin + "/api/openapi") else { throw APIError.invalidResponse }
    var request = HTTPRequest(method: .post, scheme: nil, authority: nil, path: path)
    request.headerFields[.contentType] = "multipart/form-data; boundary=\(boundary)"
    let transport = transport
    let (_, response) = try await AuthMiddleware(credential: credential).intercept(
      request, body: HTTPBody(body), baseURL: base, operationID: "pdfUpload"
    ) { request, body, base in
      try await transport.send(request, body: body, baseURL: base, operationID: "pdfUpload")
    }
    guard let response else { throw APIError.invalidResponse }
    return try JSONValue(data: await Data(collecting: response, upTo: AuthMiddleware.maxBodyBytes))
  }
}

/// Small merge seam: IOS-W5 can supply shared safety without coupling public reading to assistant UI.
public protocol PublicSafetyActions: Sendable {
  func report(url: URL, reason: String, note: String) async throws
  func block(username: String) async throws
  func isBlocked(username: String) async -> Bool
}

public actor LocalPublicSafetyActions: PublicSafetyActions {
  private let api: DocumentAPI
  private let key: String
  public init(api: DocumentAPI, scope: String) {
    self.api = api
    key = "publicBlockedAuthors." + scope
  }
  public func isBlocked(username: String) -> Bool {
    (UserDefaults.standard.stringArray(forKey: key) ?? []).contains(username.lowercased())
  }
  public func block(username: String) {
    var blocked = Set(UserDefaults.standard.stringArray(forKey: key) ?? [])
    blocked.insert(username.lowercased())
    UserDefaults.standard.set(Array(blocked), forKey: key)
  }
  public func report(url: URL, reason: String, note: String) async throws {
    _ = try await api.json(
      "POST", "/ai/content-reports",
      body: .object([
        "source": .string("public-resume"), "reason": .string(reason),
        "content": .string(url.absoluteString), "note": .string(note),
      ]))
  }
}
