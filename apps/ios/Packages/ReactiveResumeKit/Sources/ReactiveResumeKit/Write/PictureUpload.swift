import Foundation
import HTTPTypes
import OpenAPIRuntime

extension DocumentAPI {
	/// Existing `/files` alias, with the same middleware/refresh path as document requests.
	public func uploadPicture(_ data: Data, contentType: String = "image/jpeg") async throws -> String {
		guard data.count <= 10 * 1024 * 1024 else { throw APIError.invalidResponse }
		let boundary = "rr-" + UUID().uuidString
		var body = Data("--\(boundary)\r\nContent-Disposition: form-data; name=\"file\"; filename=\"picture\"\r\nContent-Type: \(contentType)\r\n\r\n".utf8)
		body.append(data)
		body.append(Data("\r\n--\(boundary)--\r\n".utf8))
		var request = HTTPRequest(method: .post, scheme: nil, authority: nil, path: "/files")
		request.headerFields[.contentType] = "multipart/form-data; boundary=\(boundary)"
		request.headerFields[.accept] = "application/json"
		guard let base = URL(string: origin + "/api/openapi") else { throw APIError.invalidResponse }
		let transport = transport
		let (_, response) = try await AuthMiddleware(credential: credential).intercept(request, body: HTTPBody(body), baseURL: base, operationID: "uploadPicture") { request, body, base in
			try await transport.send(request, body: body, baseURL: base, operationID: "uploadPicture")
		}
		guard let response else { throw APIError.invalidResponse }
		let json = try JSONValue(data: await Data(collecting: response, upTo: AuthMiddleware.maxBodyBytes))
		guard let url = json["url"]?.string else { throw APIError.invalidResponse }
		return url
	}
}
