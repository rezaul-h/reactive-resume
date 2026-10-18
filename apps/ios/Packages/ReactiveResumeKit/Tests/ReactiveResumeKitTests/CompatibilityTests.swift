import Foundation
import Testing
@testable import ReactiveResumeKit

struct CompatibilityTests {
	@Test func decisionsAndIdentity() {
		#expect(AppCompatibility.header(version: "1.1.0", build: 10) == "ios/1.1.0 (10)")
		#expect(!AppCompatibility.blocked(build: 10, minimum: nil))
		#expect(!AppCompatibility.blocked(build: 10, minimum: 10))
		#expect(AppCompatibility.blocked(build: 10, minimum: 11))
		#expect(!AppCompatibility.blocked(build: 12, minimum: 11))
		#expect(AppCompatibility.serverTooOld(nil))
		#expect(AppCompatibility.serverTooOld("6.0.3"))
		#expect(!AppCompatibility.serverTooOld("6.0.4"))
		#expect(!AppCompatibility.serverTooOld("6.1.0-beta.1"))
		let body = Data(#"{"code":"APP_UPDATE_REQUIRED","data":{"minimumBuild":20}}"#.utf8)
		#expect(AppCompatibility.requiredMinimum(status: 426, data: body) == 20)
		#expect(AppCompatibility.requiredMinimum(status: 400, data: body) == nil)
		#expect(AppCompatibility.requiredMinimum(status: 426, data: Data(#"{"code":"OTHER"}"#.utf8)) == nil)
	}

	@Test func persistedAnswersAreOriginScopedAndOfflineRetainsThem() async {
		let suite = "compatibility-tests." + UUID().uuidString
		defer { UserDefaults(suiteName: suite)?.removePersistentDomain(forName: suite) }
		let store = CompatibilityStore(suiteName: suite)
		let origin = "https://first.example.org"
		let offline: HTTPTransport = { _ in throw URLError(.notConnectedToInternet) }
		await store.refresh(origin: origin, transport: offline)
		#expect(await store.answer(origin: origin) == nil)
		await store.refresh(origin: origin, transport: { _ in
			HTTPResponse(status: 200, data: Data(#"{"minimumAppBuild":{"ios":11},"serverVersion":"6.0.4"}"#.utf8))
		})
		await store.refresh(origin: origin, transport: offline)
		#expect(await store.answer(origin: origin)?.minimum == 11)
		#expect(await store.answer(origin: "https://other.example.org") == nil)
		let restored = CompatibilityStore(suiteName: suite)
		#expect(await restored.answer(origin: origin)?.minimum == 11)
		await restored.refresh(origin: origin, transport: { _ in
			HTTPResponse(status: 200, data: Data(#"{"minimumAppBuild":{"ios":10}}"#.utf8))
		})
		#expect(await restored.answer(origin: origin)?.minimum == 10)
		#expect(await restored.answer(origin: origin)?.serverTooOld == true)
	}
	@Test func lateFlagsCannotClearNewerRejection() async {
		let suite = "compatibility-race." + UUID().uuidString
		defer { UserDefaults(suiteName: suite)?.removePersistentDomain(forName: suite) }
		let store = CompatibilityStore(suiteName: suite)
		let origin = "https://race.example.org"
		await store.refresh(origin: origin, transport: { _ in
			await store.requireUpdate(origin: origin, minimum: 30)
			return HTTPResponse(status: 200, data: Data(#"{"minimumAppBuild":{"ios":10},"serverVersion":"6.0.4"}"#.utf8))
		})
		#expect(await store.answer(origin: origin)?.minimum == 30)
	}

}
