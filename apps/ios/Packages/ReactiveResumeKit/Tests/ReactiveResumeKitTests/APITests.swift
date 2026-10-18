import Foundation
import Synchronization
import Testing
@testable import ReactiveResumeKit

/// Answers every request made through its session with `handler`, so the real URLSession transport and middleware run.
final class StubProtocol: URLProtocol, @unchecked Sendable {
	typealias Handler = @Sendable (URLRequest) throws -> (status: Int, body: Data)
	static let handler = Mutex<Handler?>(nil)
	static let requests = Mutex<[URLRequest]>([])

	static var session: URLSession {
		let configuration = URLSessionConfiguration.ephemeral
		configuration.protocolClasses = [StubProtocol.self]
		return URLSession(configuration: configuration)
	}

	override class func canInit(with request: URLRequest) -> Bool { true }
	override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
	override func stopLoading() {}

	override func startLoading() {
		Self.requests.withLock { $0.append(request) }
		do {
			guard let handler = Self.handler.withLock({ $0 }) else { throw URLError(.unknown) }
			let (status, body) = try handler(request)
			let response = HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: "HTTP/1.1",
			                               headerFields: ["Content-Type": "application/json"])!
			client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
			client?.urlProtocol(self, didLoad: body)
			client?.urlProtocolDidFinishLoading(self)
		} catch {
			client?.urlProtocol(self, didFailWithError: error)
		}
	}
}

@Suite(.serialized) struct APITests {
	func expectFailure(_ expected: APIError, _ call: () async throws -> Void) async {
		do {
			try await call()
			Issue.record("expected \(expected)")
		} catch {
			#expect(APIError(error) == expected)
		}
	}

	@Test func mapsErrorEnvelopeAndTransportFailures() async throws {
		let client = try Client(origin: origin, credential: .apiKey("key"), session: StubProtocol.session)
		let envelope = Data(#"{"defined":true,"code":"RESUME_VERSION_CONFLICT","status":409,"message":"Changed elsewhere","data":{"updatedAt":"2026-10-18T10:00:00.000Z"}}"#.utf8)

		StubProtocol.handler.withLock { $0 = { _ in (409, envelope) } }
		await expectFailure(.server(.init(status: 409, code: "RESUME_VERSION_CONFLICT", message: "Changed elsewhere", defined: true, body: envelope))) {
			_ = try await client.listDocuments().ok
		}

		let html = Data("<html>Bad gateway</html>".utf8)
		StubProtocol.handler.withLock { $0 = { _ in (502, html) } }
		await expectFailure(.server(.init(status: 502, code: "HTTP_502", message: "", defined: false, body: html))) {
			_ = try await client.listDocuments().ok
		}

		StubProtocol.handler.withLock { $0 = { _ in throw URLError(.notConnectedToInternet) } }
		await expectFailure(.offline) { _ = try await client.listDocuments().ok }
	}

	@Test func unauthorizedRefreshesOnceRetriesThenExpires() async throws {
		let server = FakeServer(expiresIn: 3600)
		let session = AuthSession(store: MemoryStore(), transport: server.transport)
		await session.restore()
		try await session.signIn(origin: origin, present: server.browser)
		let client = try Client(origin: origin, credential: .session(session), session: StubProtocol.session)

		// The first token is rejected; the refreshed one works.
		StubProtocol.requests.withLock { $0 = [] }
		StubProtocol.handler.withLock {
			$0 = { request in
				let refreshed = request.value(forHTTPHeaderField: "Authorization") == "Bearer refreshed"
				return refreshed ? (200, Data("[]".utf8)) : (401, Data(#"{"defined":false,"code":"UNAUTHORIZED","status":401,"message":"No"}"#.utf8))
			}
		}
		#expect(try await client.listDocuments().ok.body.json.isEmpty)
		#expect(server.counts.withLock { $0.refreshes } == 1)
		#expect(StubProtocol.requests.withLock { $0.count } == 2)

		// Even the refreshed token is rejected: the session ends and the call says so.
		StubProtocol.handler.withLock { $0 = { _ in (401, Data(#"{"code":"UNAUTHORIZED","status":401}"#.utf8)) } }
		await expectFailure(.sessionExpired) { _ = try await client.listDocuments().ok }
		#expect(server.counts.withLock { $0.refreshes } == 2)
		#expect(await session.state == .expired(server: origin))
	}
}
