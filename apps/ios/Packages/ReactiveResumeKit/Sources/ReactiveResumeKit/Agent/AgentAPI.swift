import Foundation

extension DocumentAPI {
  /// URLSession bytes: no full-response buffering, no uncertain-message resend. Refresh only on a rejected token.
  public func stream(
    _ method: String, _ path: String, body: JSONValue? = nil, letter: Bool = false,
    jsonEvents: Bool = false,
    consume: @escaping @Sendable (JSONValue) async -> Void
  ) async throws {
    let data = try body?.data()
    var approvedScope: AIConsent.Permit?
    if AIConsent.requiresConsent(method: method, path: path, body: data) {
      approvedScope = try await AIConsent.shared.authorize(
        origin: origin, path: path, body: data, api: self)
    }
    guard let url = URL(string: origin + "/api/openapi" + path) else {
      throw APIError.invalidResponse
    }
    var request = URLRequest(url: url)
    request.httpMethod = method
    request.httpBody = data
    request.timeoutInterval = 300
    request.setValue("text/event-stream", forHTTPHeaderField: "Accept")
    request.setValue("application/json", forHTTPHeaderField: "Content-Type")
    request.setValue(Locale.preferredLanguages.first ?? "en", forHTTPHeaderField: "Accept-Language")
    let version =
      Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "1.0.0"
    let build = Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "10"
    request.setValue("ios/\(version) (\(build))", forHTTPHeaderField: "X-Client")
    let baseRequest = request
    let consentScope = approvedScope
    @Sendable func open(_ request: URLRequest) async throws -> (
      URLSession.AsyncBytes, HTTPURLResponse, Data?
    ) {
      if let consentScope { try await AIConsent.shared.check(permit: consentScope) }
      try Task.checkCancellation()
      let (bytes, response) = try await URLSession.shared.bytes(for: request)
      guard let response = response as? HTTPURLResponse else { throw APIError.invalidResponse }
      if !(200..<300).contains(response.statusCode) {
        var error = Data()
        for try await byte in bytes {
          error.append(byte)
          if error.count >= 65536 { break }
        }
        return (bytes, response, error)
      }
      return (bytes, response, nil)
    }
    let answer: (URLSession.AsyncBytes, HTTPURLResponse, Data?)
    switch credential {
    case .anonymous:
      // Assistant threads belong to an account; a signed-out reader has none.
      throw APIError.sessionExpired
    case .session(let auth):
      answer = try await auth.authorized(origin: origin, scope: accountScope) { token in
        var request = baseRequest
        request.setValue("Bearer " + token, forHTTPHeaderField: "Authorization")
        let value = try await open(request)
        return (
          value,
          AuthSession.rejectsToken(status: value.1.statusCode, body: value.2 ?? Data())
        )
      }
    #if DEBUG
      case .apiKey(let key):
        var request = baseRequest
        request.setValue(key, forHTTPHeaderField: "x-api-key")
        answer = try await open(request)
    #endif
    }
    if let error = answer.2 { throw APIError.response(status: answer.1.statusCode, body: error) }
    guard answer.1.value(forHTTPHeaderField: "Content-Type")?.contains("text/event-stream") == true
    else { throw APIError.invalidResponse }
    if jsonEvents {
      var decoder = SSEDecoder()
      var chunk = Data()
      for try await byte in answer.0 {
        try Task.checkCancellation()
        chunk.append(byte)
        if byte == 10 || chunk.count >= 4096 {
          for event in try decoder.feed(chunk) {
            if event.name == "done" { return }
            if event.name == "error" {
              throw APIError.response(
                status: 500, body: Data(event.data.utf8))
            }
            if event.name == "message" {
              try await consume(JSONValue(data: Data(event.data.utf8)))
            }
          }
          chunk.removeAll(keepingCapacity: true)
        }
      }
      throw AgentStreamError.interrupted
    }
    var parser = AgentStreamDecoder()
    var chunk = Data()
    for try await byte in answer.0 {
      try Task.checkCancellation()
      chunk.append(byte)
      if byte == 10 || chunk.count >= 4096 {
        for part in try parser.feed(chunk, letter: letter) { await consume(part) }
        chunk.removeAll(keepingCapacity: true)
        if parser.terminated { break }
      }
    }
    if !chunk.isEmpty { for part in try parser.feed(chunk, letter: letter) { await consume(part) } }
    try parser.finish(allowEmptyResume: method == "GET" && path.hasSuffix("/stream"))
  }
  public static func component(_ value: String) -> String {
    value.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? value
  }
}

extension DraftSession {
  /// Native-core owns exact passage identity and stale-edit rejection; publishing preserves concurrent draft edits.
  public func acceptProposal(_ proposal: JSONValue, renderer: DocumentRenderer) async throws {
    guard !isLocked, conflict == nil, proposal["status"]?.string != "rejected", let source = content
    else {
      throw AISafetyError.staleProposal
    }
    if kind == .letter {
      guard proposal["target"]?["sectionId"]?.string == "letter" else {
        throw AISafetyError.staleProposal
      }
      let result = try await renderer.core(
        "proposals.applyTo",
        .object(["value": source["content"] ?? .string(""), "proposal": proposal]))
      guard let value = result["value"], value != .null, content == source, !isLocked,
        conflict == nil
      else { throw AISafetyError.staleProposal }
      update(newStep: true) { $0["content"] = value }
    } else {
      let result = try await renderer.core(
        "proposals.apply", .object(["data": source, "proposal": proposal]))
      guard result["applied"]?.bool == true, let next = result["data"], content == source,
        !isLocked, conflict == nil
      else { throw AISafetyError.staleProposal }
      update(newStep: true) { $0 = next }
    }
  }
}
