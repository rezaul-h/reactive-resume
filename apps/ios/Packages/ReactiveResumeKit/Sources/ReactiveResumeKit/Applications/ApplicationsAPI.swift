import Foundation
import HTTPTypes
import OpenAPIRuntime

/// Generated client owns routing, serialization, bearer refresh and API errors.
public actor ApplicationsAPI {
  private let client: Client
  public init(origin: String, credential: APICredential, accountScope: String? = nil) throws {
    client = try Client(origin: origin, credential: credential, accountScope: accountScope)
  }
  private func json<T: Encodable>(_ value: T) throws -> JSONValue {
    let encoder = JSONEncoder()
    encoder.dateEncodingStrategy = .iso8601
    return try JSONValue(data: encoder.encode(value))
  }
  private func body<T: Decodable>(_ value: JSONValue, as: T.Type = T.self) throws -> T {
    let decoder = JSONDecoder()
    decoder.dateDecodingStrategy = .custom { decoder in
      let text = try decoder.singleValueContainer().decode(String.self)
      guard let date = ApplicationDates.parse(text) else { throw APIError.invalidResponse }
      return date
    }
    return try decoder.decode(T.self, from: value.data())
  }
  public func list() async throws -> [ApplicationRecord] {
    try json(await client.listApplications().ok.body.json).array?.map(ApplicationRecord.init) ?? []
  }
  public func create(_ value: JSONValue) async throws -> String {
    try await client.createApplication(body: .json(body(value))).ok.body.json
  }
  public func update(id: String, value: JSONValue) async throws -> ApplicationRecord {
    let nulls: Set<String>
    if case .object(let object) = value {
      nulls = Set(object.filter { $0.value == .null }.map(\.key))
    } else {
      nulls = []
    }
    return try await ExplicitNulls.$keys.withValue(nulls) {
      try ApplicationRecord(
        json(
          await client.patchApplication(path: .init(id: id), body: .json(body(value))).ok.body.json)
      )
    }
  }
  public func bulk(_ value: JSONValue) async throws {
    _ = try await client.patchApplications(body: .json(body(value))).ok
  }
  public func delete(ids: [String]) async throws {
    _ = try await client.deleteApplications(body: .json(.init(ids: ids))).ok
  }
  public func importRows(_ rows: [JSONValue]) async throws -> Int {
    Int(
      try await client.importApplications(body: .json(body(.object(["items": .array(rows)])))).ok
        .body.json.imported)
  }
  public func posting(_ input: String) async throws -> JSONValue {
    try json(await client.aiParseApplicationPosting(body: .json(.init(input: input))).ok.body.json)
  }
  public func note(id: String, value: JSONValue) async throws -> ApplicationRecord {
    try ApplicationRecord(
      json(
        await client.addApplicationNote(path: .init(id: id), body: .json(body(value))).ok.body.json)
    )
  }
  public func interview(id: String, entryID: String?, value: JSONValue) async throws
    -> ApplicationRecord
  {
    if let entryID {
      return try ApplicationRecord(
        json(
          await client.updateApplicationInterview(
            path: .init(id: id, entryId: entryID), body: .json(body(value))
          ).ok.body.json))
    }
    return try ApplicationRecord(
      json(
        await client.addApplicationInterview(path: .init(id: id), body: .json(body(value))).ok.body
          .json))
  }
  public func timeline(id: String, entryID: String, value: JSONValue) async throws
    -> ApplicationRecord
  {
    try ApplicationRecord(
      json(
        await client.updateApplicationTimelineEntry(
          path: .init(id: id, entryId: entryID), body: .json(body(value))
        ).ok.body.json))
  }
  public func deleteEntry(id: String, entryID: String) async throws -> ApplicationRecord {
    try ApplicationRecord(
      json(
        await client.deleteApplicationTimelineEntry(path: .init(id: id, entryId: entryID)).ok.body
          .json))
  }
  public func attach(id: String, kind: String, data: Data, filename: String) async throws
    -> ApplicationRecord
  {
    guard data.count <= 10 * 1024 * 1024, data.starts(with: Data("%PDF-".utf8)) else {
      throw APIError.invalidResponse
    }
    let part: Operations.AttachApplicationDocument.Input.Body.MultipartFormPayload = .undocumented(
      .init(
        name: "file", filename: filename, headerFields: [.contentType: "application/pdf"],
        body: HTTPBody(data)))
    return try ApplicationRecord(
      json(
        await client.attachApplicationDocument(
          path: .init(id: id, kind: .init(rawValue: kind)!), body: .multipartForm(.init([part]))
        ).ok.body.json))
  }
  public func detach(id: String, kind: String) async throws -> ApplicationRecord {
    try ApplicationRecord(
      json(
        await client.removeApplicationDocument(path: .init(id: id, kind: .init(rawValue: kind)!)).ok
          .body.json))
  }
}
