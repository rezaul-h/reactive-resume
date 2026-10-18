import Foundation

/// Links the app opens: Universal Links on the app's domain (or the current server) and the `me.rxresu:` scheme.
public enum DeepLink: Equatable, Sendable {
	/// `/auth/native-callback`. `ASWebAuthenticationSession` owns it; the router ignores it.
	case authCallback
	/// `/{username}/{slug}`
	case publicResume(username: String, slug: String)

	/// First path segments the server reserves (never a username). Matches the AASA exclusions.
	static let reserved: Set<String> = [
		"api", "mcp", ".well-known", "uploads", "auth", "dashboard", "builder", "agent", "templates", "ats-checker",
	]

	/// Parses a link. Only known screens; everything else returns nil (the caller opens it in the browser).
	public static func parse(_ url: URL, currentServer: String) -> DeepLink? {
		let path: String
		switch url.scheme?.lowercased() {
		case OAuth.customScheme:
			// `me.rxresu:/a/b` and `me.rxresu://a/b` both mean `/a/b`.
			let rest = url.absoluteString.dropFirst(OAuth.customScheme.count + 1)
			path = "/" + rest.drop(while: { $0 == "/" }).prefix(while: { $0 != "?" && $0 != "#" })
		case "https":
			guard
				url.user == nil, url.password == nil,
				let origin = ServerConfig.origin(from: url.absoluteString),
				origin == ServerConfig.defaultOrigin || origin == currentServer
			else { return nil }
			path = URLComponents(url: url, resolvingAgainstBaseURL: false)?.percentEncodedPath ?? ""
		default:
			return nil
		}

		if path == OAuth.callbackPath { return .authCallback }
		let trimmed = path.hasSuffix("/") ? String(path.dropLast()) : path
		let raw = trimmed.split(separator: "/", omittingEmptySubsequences: false).dropFirst()
		guard raw.count == 2 else { return nil }
		let segments = raw.compactMap { $0.removingPercentEncoding }
		guard
			segments.count == 2,
			segments.allSatisfy(isSafeSegment),
			!reserved.contains(segments[0].lowercased())
		else { return nil }
		return .publicResume(username: segments[0], slug: segments[1])
	}

	static func isSafeSegment(_ segment: String) -> Bool {
		!segment.isEmpty && segment != "." && segment != ".."
			&& segment.unicodeScalars.allSatisfy { !CharacterSet.controlCharacters.contains($0) && !"/\\%?# ".unicodeScalars.contains($0) }
	}
}
