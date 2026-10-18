import Foundation
import OpenAPIRuntime

/// Every way an API call can fail, as screens need to tell them apart.
public enum APIError: Error, Equatable, Sendable {
	/// The server answered with an error envelope (`defined`, `code`, `status`, `message`, optional `data`).
	case server(ServerFailure)
	/// No connection: the request never reached the server.
	case offline
	/// The connection dropped or timed out; the server may or may not have acted.
	case network
	/// The token was rejected and could not be refreshed; the person has to sign in again.
	case sessionExpired
	/// A success the client could not read (an outdated app or a proxy in the way).
	case invalidResponse

	public struct ServerFailure: Equatable, Sendable {
		public let status: Int
		/// Branch on this, never on `message`.
		public let code: String
		/// Already localised by the server (`Accept-Language`); may be empty for non-envelope bodies.
		public let message: String
		/// Whether the procedure declared this error.
		public let defined: Bool
		/// The whole response body, for error-specific `data` (for example a conflict's `updatedAt`).
		public let body: Data
	}

	/// Maps a failed response. Bodies without the envelope (a proxy's HTML page) keep the status as `HTTP_<status>`.
	public static func response(status: Int, body: Data) -> APIError {
		struct Envelope: Decodable {
			let defined: Bool?
			let code: String
			let status: Int?
			let message: String?
		}
		let envelope = try? JSONDecoder().decode(Envelope.self, from: body)
		return .server(ServerFailure(
			status: envelope?.status ?? status,
			code: envelope?.code ?? "HTTP_\(status)",
			message: envelope?.message ?? "",
			defined: envelope?.defined ?? false,
			body: body
		))
	}

	/// Any error from a generated client call, transport or middleware, as an `APIError`.
	public init(_ error: any Error) {
		switch error {
		case let error as APIError:
			self = error
		case let error as ClientError:
			self = APIError(error.underlyingError)
		case AuthError.signedOut:
			self = .sessionExpired
		case let error as URLError:
			self = Self.offlineCodes.contains(error.code) ? .offline : .network
		case is DecodingError:
			self = .invalidResponse
		default:
			self = .network
		}
	}

	private static let offlineCodes: Set<URLError.Code> = [
		.notConnectedToInternet, .cannotFindHost, .cannotConnectToHost, .dnsLookupFailed,
		.dataNotAllowed, .internationalRoamingOff,
	]

	public var isOffline: Bool { self == .offline }
}
