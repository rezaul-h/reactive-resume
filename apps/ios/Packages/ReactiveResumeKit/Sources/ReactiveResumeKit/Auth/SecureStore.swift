import Foundation
import Security
import Synchronization

/// Small secret storage, keyed by string. `Keychain` on device; `MemoryStore` in tests and DEBUG previews.
public protocol SecureStore: Sendable {
	func data(for key: String) throws -> Data?
	func set(_ data: Data, for key: String) throws
	func remove(_ key: String) throws
}

public struct KeychainError: Error, Equatable {
	public let status: OSStatus
}

/// Generic-password items in the app's Keychain, readable after first unlock, never synced or backed up to another device.
public struct Keychain: SecureStore {
	public let service: String

	public init(service: String = "me.rxresu.auth") {
		self.service = service
	}

	private func query(_ key: String) -> [String: Any] {
		[
			kSecClass as String: kSecClassGenericPassword,
			kSecAttrService as String: service,
			kSecAttrAccount as String: key,
			kSecUseDataProtectionKeychain as String: true,
		]
	}

	public func data(for key: String) throws -> Data? {
		var query = query(key)
		query[kSecReturnData as String] = true
		query[kSecMatchLimit as String] = kSecMatchLimitOne
		var result: AnyObject?
		let status = SecItemCopyMatching(query as CFDictionary, &result)
		if status == errSecItemNotFound { return nil }
		guard status == errSecSuccess else { throw KeychainError(status: status) }
		return result as? Data
	}

	public func set(_ data: Data, for key: String) throws {
		let attributes: [String: Any] = [
			kSecValueData as String: data,
			kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
		]
		let status = SecItemUpdate(query(key) as CFDictionary, attributes as CFDictionary)
		if status == errSecItemNotFound {
			let added = SecItemAdd(query(key).merging(attributes) { $1 } as CFDictionary, nil)
			guard added == errSecSuccess else { throw KeychainError(status: added) }
		} else if status != errSecSuccess {
			throw KeychainError(status: status)
		}
	}

	public func remove(_ key: String) throws {
		let status = SecItemDelete(query(key) as CFDictionary)
		guard status == errSecSuccess || status == errSecItemNotFound else { throw KeychainError(status: status) }
	}
}

public final class MemoryStore: SecureStore {
	private let items = Mutex<[String: Data]>([:])

	public init() {}

	public func data(for key: String) throws -> Data? { items.withLock { $0[key] } }
	public func set(_ data: Data, for key: String) throws { items.withLock { $0[key] = data } }
	public func remove(_ key: String) throws { _ = items.withLock { $0.removeValue(forKey: key) } }
}

extension SecureStore {
	func string(for key: String) throws -> String? {
		try data(for: key).flatMap { String(data: $0, encoding: .utf8) }
	}

	func set(_ string: String, for key: String) throws {
		try set(Data(string.utf8), for: key)
	}
}
