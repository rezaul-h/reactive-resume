import Foundation

/// Incremental SSE framing, shared by both layers. CRLF, comments, multiline data and split UTF-8 are retained.
public struct SSEDecoder: Sendable {
  public struct Event: Sendable, Equatable {
    public let name: String
    public let data: String
  }
  private var bytes = Data()
  private var name = "message"
  private var lines: [String] = []
  private var frameBytes = 0
  private var sawField = false
  var isEmpty: Bool { !sawField && bytes.isEmpty }
  public init() {}
  public mutating func feed(_ data: Data) throws -> [Event] {
    bytes.append(data)
    guard bytes.count <= 4 * 1024 * 1024 else { throw APIError.invalidResponse }
    var events: [Event] = []
    while let end = bytes.firstIndex(of: 10) {
      var line = bytes[..<end]
      if line.last == 13 { line = line.dropLast() }
      guard let text = String(data: line, encoding: .utf8) else { throw APIError.invalidResponse }
      bytes.removeSubrange(...end)
      if text.isEmpty {
        if !lines.isEmpty || name == "done" {
          events.append(.init(name: name, data: lines.joined(separator: "\n")))
        }
        name = "message"
        lines = []
        frameBytes = 0
      } else if !text.hasPrefix(":") {
        sawField = true
        let pieces = text.split(separator: ":", maxSplits: 1, omittingEmptySubsequences: false)
        var value = pieces.count > 1 ? String(pieces[1]) : ""
        if value.hasPrefix(" ") { value.removeFirst() }
        if pieces[0] == "event" { name = value }
        if pieces[0] == "data" {
          frameBytes += value.utf8.count
          guard frameBytes <= 4 * 1024 * 1024 else { throw APIError.invalidResponse }
          lines.append(value)
        }
      }
    }
    return events
  }
}

public struct AgentStreamDecoder: Sendable {
  private var outer = SSEDecoder()
  private var inner = SSEDecoder()
  public private(set) var terminated = false
  public init() {}
  /// Unknown UI-message parts are returned intact. A plain letter stream returns text-delta objects.
  public mutating func feed(_ data: Data, letter: Bool = false) throws -> [JSONValue] {
    var result: [JSONValue] = []
    for frame in try outer.feed(data) {
      if frame.name == "error" { throw APIError.response(status: 500, body: Data(frame.data.utf8)) }
      if frame.name == "done" {
        terminated = true
        continue
      }
      guard frame.name == "message" else { continue }
      guard let chunk = try JSONValue(data: Data(frame.data.utf8)).string else {
        throw APIError.invalidResponse
      }
      if letter {
        result.append(.object(["type": .string("text-delta"), "delta": .string(chunk)]))
        continue
      }
      for part in try inner.feed(Data(chunk.utf8)) {
        if part.data == "[DONE]" {
          terminated = true
          continue
        }
        let json = try JSONValue(data: Data(part.data.utf8))
        if json["type"]?.string == "error" {
          throw APIError.response(status: 500, body: try json.data())
        }
        if ["finish", "abort"].contains(json["type"]?.string ?? "") { terminated = true }
        result.append(json)
      }
    }
    return result
  }
  public func finish(allowEmptyResume: Bool = false) throws {
    if !terminated && !(allowEmptyResume && outer.isEmpty) { throw AgentStreamError.interrupted }
  }
}

public enum AgentStreamError: Error, Sendable { case interrupted }

/// Reconciles replay by message/part identity; authoritative transcript is refetched after every run.
public struct AgentTranscript: Sendable {
  public var messages: [JSONValue]
  private var messageID = ""
  public init(messages: [JSONValue] = []) { self.messages = messages }
  public mutating func consume(_ part: JSONValue) {
    let type = part["type"]?.string ?? ""
    if type == "start" {
      messageID = part["messageId"]?.string ?? UUID().uuidString
      // A resumed start replaces the corresponding replayed message instead of duplicating it.
      if let index = messages.firstIndex(where: { $0["id"]?.string == messageID }) {
        messages.remove(at: index)
      }
      messages.append(
        .object(["id": .string(messageID), "role": .string("assistant"), "parts": .array([])]))
      messages[messages.count - 1]["metadata"] = part["messageMetadata"]
      return
    }
    if messageID.isEmpty { consume(.object(["type": .string("start")])) }
    guard let index = messages.firstIndex(where: { $0["id"]?.string == messageID }) else { return }
    if case .object(let update) = part["messageMetadata"] {
      var metadata = messages[index]["metadata"] ?? .object([:])
      for (key, value) in update { metadata[key] = value }
      messages[index]["metadata"] = metadata
    }
    guard !["finish", "abort", "finish-step", "message-metadata"].contains(type) else { return }
    var parts = messages[index]["parts"]?.array ?? []
    let id = part["id"]?.string ?? part["toolCallId"]?.string
    if type == "start-step" {
      parts.append(.object(["type": .string("step-start")]))
    } else if type == "text-start" || type == "reasoning-start" {
      parts.removeAll { $0["id"]?.string == id }
      parts.append(
        .object([
          "id": .string(id ?? ""), "type": .string(type == "text-start" ? "text" : "reasoning"),
          "text": .string(""), "state": .string("streaming"),
        ]))
    } else if type == "text-delta" || type == "reasoning-delta" {
      if let p = parts.firstIndex(where: { $0["id"]?.string == id }) {
        parts[p]["text"] = .string((parts[p]["text"]?.string ?? "") + (part["delta"]?.string ?? ""))
      }
    } else if type == "tool-input-start" || type == "tool-input-delta"
      || type == "tool-input-available" || type == "tool-output-available"
      || type == "tool-output-error"
    {
      let p = parts.firstIndex { $0["toolCallId"]?.string == id }
      var tool =
        p.map { parts[$0] }
        ?? .object([
          "type": .string("tool-" + (part["toolName"]?.string ?? "result")),
          "toolCallId": .string(id ?? ""),
        ])
      if type == "tool-input-delta" {
        tool["inputText"] = .string(
          (tool["inputText"]?.string ?? "") + (part["inputTextDelta"]?.string ?? ""))
      } else {
        tool["state"] = .string(
          type == "tool-input-start"
            ? "input-streaming" : type.replacingOccurrences(of: "tool-", with: ""))
      }
      for key in ["input", "output", "errorText"] { if let v = part[key] { tool[key] = v } }
      if let p { parts[p] = tool } else { parts.append(tool) }
    } else if type == "text-end" || type == "reasoning-end" {
      if let p = parts.firstIndex(where: { $0["id"]?.string == id }) {
        parts[p]["state"] = .string("done")
      }
    } else if type.hasPrefix("data-"), let id,
      let p = parts.firstIndex(where: { $0["id"]?.string == id && $0["type"]?.string == type })
    {
      parts[p] = part
    } else {
      parts.append(part)
    }
    messages[index]["parts"] = .array(parts)
  }
}
