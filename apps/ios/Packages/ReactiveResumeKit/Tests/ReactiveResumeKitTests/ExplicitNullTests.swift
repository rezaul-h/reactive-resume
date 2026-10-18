import Foundation
import HTTPTypes
import OpenAPIRuntime
import Testing

@testable import ReactiveResumeKit

@Test func explicitNullsPreservePresentKeysAndNonJSONBodies() async throws {
  func transform(_ data: Data, contentType: String) async throws -> Data {
    let request = HTTPTypes.HTTPRequest(
      method: .patch, scheme: "https", authority: "example.test", path: "/test",
      headerFields: [.contentType: contentType])
    let (_, body) = try await ExplicitNulls.$keys.withValue(["image"]) {
      try await ExplicitNullMiddleware().intercept(
        request, body: HTTPBody(data), baseURL: URL(string: "https://example.test")!,
        operationID: "test"
      ) { _, body, _ in
        (HTTPTypes.HTTPResponse(status: .ok), body)
      }
    }
    return try await Data(collecting: #require(body), upTo: 1024)
  }
  let absent = try await transform(
    Data("{\"name\":\"Morgan\"}".utf8), contentType: "application/json")
  let object = try #require(JSONSerialization.jsonObject(with: absent) as? [String: Any])
  #expect(object["image"] is NSNull)
  #expect(object["name"] as? String == "Morgan")
  let present = Data("{\"image\":\"https://example.test/photo.png\"}".utf8)
  #expect(try await transform(present, contentType: "application/json") == present)
  let nonJSON = Data("file bytes".utf8)
  #expect(try await transform(nonJSON, contentType: "application/octet-stream") == nonJSON)
  let array = Data("[]".utf8)
  #expect(try await transform(array, contentType: "application/json") == array)
}
