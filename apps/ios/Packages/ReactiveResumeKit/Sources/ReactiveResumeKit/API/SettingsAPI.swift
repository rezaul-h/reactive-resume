import Foundation
import HTTPTypes
import OpenAPIRuntime

public enum SettingsResource: String, Sendable {
  case profile = "/auth/profile"
  case providers = "/ai-providers"
  case apiKeys = "/auth/api-keys"
  case webAccess = "/integrations/web-access"
}

/// Native settings use the same generated client and authentication middleware as Documents.
/// Read snapshots stay in memory for this signed-in Settings root; exported data and secrets are never cached.
public actor SettingsAPI {
  private let client: Client
  private var reads: [SettingsResource: Data] = [:]
  public init(origin: String, credential: APICredential, accountScope: String? = nil) throws {
    client = try Client(origin: origin, credential: credential, accountScope: accountScope)

  }
  public func cached(_ resource: SettingsResource) -> Data? { reads[resource] }
  public func read(_ resource: SettingsResource) async throws -> Data {
    let data: Data
    switch resource {
    case .profile: data = try encode(await client.getProfile().ok.body.json)
    case .providers: data = try encode(await client.listAiProviders().ok.body.json)
    case .apiKeys: data = try encode(await client.listApiKeys().ok.body.json)
    case .webAccess: data = try encode(await client.getWebAccessStatus().ok.body.json)
    }
    reads[resource] = data
    return data
  }
  private func encode<T: Encodable>(_ value: T) throws -> Data {
    let encoder = JSONEncoder()
    encoder.dateEncodingStrategy = .iso8601
    return try encoder.encode(value)
  }
  public func updateProfile(name: String? = nil, username: String? = nil, timezone: String? = nil)
    async throws
  {
    _ = try await client.updateProfile(
      body: .json(.init(name: name, username: username, timezone: timezone))
    ).ok
  }
  public func setProfileImage(_ image: String?) async throws {
    if let image {
      _ = try await client.updateProfile(body: .json(.init(image: image))).ok
    } else {
      _ = try await ExplicitNulls.$keys.withValue(["image"]) {
        try await client.updateProfile(body: .json(.init())).ok
      }
    }
  }
  public func uploadPhoto(_ data: Data, contentType: String, fileExtension: String) async throws
    -> String
  {
    guard data.count <= 10 * 1024 * 1024 else { throw APIError.response(status: 413, body: Data()) }
    let part: Operations.CreateFile.Input.Body.MultipartFormPayload = .undocumented(
      .init(
        name: "file", filename: "profile." + fileExtension,
        headerFields: [.contentType: contentType], body: HTTPBody(data)))
    return try await client.createFile(body: .multipartForm(.init([part]))).ok.body.json.url
  }
  public func saveProvider(
    id: String?, label: String, provider: String, model: String, baseURL: String, apiKey: String?
  ) async throws -> String {
    if let id {
      _ = try await client.updateAiProvider(
        path: .init(id: id),
        body: .json(
          .init(
            label: label, provider: .init(rawValue: provider), model: model, baseURL: baseURL,
            apiKey: apiKey))
      ).ok
      return id
    }
    guard
      let provider = Operations.CreateAiProvider.Input.Body.JsonPayload.ProviderPayload(
        rawValue: provider)
    else { throw APIError.invalidResponse }
    return try await client.createAiProvider(
      body: .json(
        .init(
          label: label, provider: provider, model: model, baseURL: baseURL, apiKey: apiKey ?? ""))
    ).ok.body.json.id
  }
  public func enableProvider(id: String, enabled: Bool) async throws {
    _ = try await client.updateAiProvider(path: .init(id: id), body: .json(.init(enabled: enabled)))
      .ok
  }
  public func testProvider(id: String) async throws -> SettingsProvider {
    let data = try encode(await client.createAiProviderTest(path: .init(id: id)).ok.body.json)
    return try JSONDecoder().decode(SettingsProvider.self, from: data)
  }
  public func defaultProvider(id: String) async throws {
    _ = try await client.setDefaultAiProvider(path: .init(id: id)).ok
  }
  public func deleteProvider(id: String) async throws {
    _ = try await client.deleteAiProvider(path: .init(id: id)).ok
  }
  public func deleteKey(id: String) async throws {
    _ = try await client.deleteApiKey(path: .init(keyId: id)).ok
  }
  public func exportAccount() async throws -> Data {
    try encode(await client.exportAccountData().ok.body.json)
  }
  public func saveWebAccess(provider: String, apiKey: String) async throws {
    guard
      let provider = Operations.SaveWebAccessKey.Input.Body.JsonPayload.ProviderPayload(
        rawValue: provider)
    else { throw APIError.invalidResponse }
    _ = try await client.saveWebAccessKey(body: .json(.init(provider: provider, apiKey: apiKey))).ok
  }
  public func deleteWebAccess() async throws {
    _ = try await client.deleteWebAccessKey(body: .json(.init())).ok
  }
  public func testWebAccess() async throws -> SettingsWebTest {
    let data = try encode(await client.createWebAccessTest(body: .json(.init())).ok.body.json)
    return try JSONDecoder().decode(SettingsWebTest.self, from: data)
  }
}

public struct SettingsWebTest: Decodable, Sendable {
  public struct Result: Decodable, Sendable {
    public let success: Bool
    public let error: String?
  }
  public let search: Result
  public let read: Result
}

public struct SettingsProfile: Decodable, Sendable {
  public let id: String
  public var name: String
  public var username: String
  public var image: String?
  public let email: String
  public let emailVerified: Bool
  public var timezone: String
}
public struct SettingsProvider: Decodable, Identifiable, Sendable {
  public let id: String
  public let managed: Bool
  public let label: String
  public let provider: String
  public let model: String
  public let baseURL: String?
  public let enabled: Bool
  public let isDefault: Bool
  public let testStatus: String
  public let testError: String?
  public let apiKeyPreview: String
}
public struct SettingsKeyList: Decodable, Sendable { public let apiKeys: [SettingsKey] }
public struct SettingsKey: Decodable, Identifiable, Sendable {
  public let id: String
  public let name: String?
  public let start: String?
  public let enabled: Bool
  public let createdAt: String
  public let expiresAt: String?
  public let lastRequest: String?
}
public struct SettingsWebStatus: Decodable, Sendable {
  public let configured: Bool
  public let provider: String?
  public let managed: Bool
  public let canSave: Bool
}
