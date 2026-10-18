import Foundation
import HTTPTypes
import OpenAPIRuntime

/// Swift OpenAPI Generator represents optional nullable fields as Optional, omitting nil during encoding.
/// Opt in per generated call when the server must receive an explicit null instead of an absent field.
public enum ExplicitNulls {
  @TaskLocal public static var keys: Set<String> = []
}

struct ExplicitNullMiddleware: ClientMiddleware {
  func intercept(
    _ request: HTTPTypes.HTTPRequest, body: HTTPBody?, baseURL: URL, operationID: String,
    next:
      @Sendable (HTTPTypes.HTTPRequest, HTTPBody?, URL) async throws -> (
        HTTPTypes.HTTPResponse, HTTPBody?
      )
  ) async throws -> (HTTPTypes.HTTPResponse, HTTPBody?) {
    let keys = ExplicitNulls.keys
    guard !keys.isEmpty,
      request.headerFields[.contentType]?.split(separator: ";").first?.trimmingCharacters(
        in: .whitespaces
      ).lowercased() == "application/json", let body
    else {
      return try await next(request, body, baseURL)
    }
    let data = try await Data(collecting: body, upTo: AuthMiddleware.maxBodyBytes)
    guard var object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else {
      return try await next(request, HTTPBody(data), baseURL)
    }
    var changed = false
    for key in keys where object[key] == nil {
      object[key] = NSNull()
      changed = true
    }
    guard changed else { return try await next(request, HTTPBody(data), baseURL) }
    let encoded = try JSONSerialization.data(withJSONObject: object)
    var request = request
    request.headerFields[.contentLength] = nil
    return try await next(request, HTTPBody(encoded), baseURL)
  }
}
