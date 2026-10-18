import Foundation
import HTTPTypes
import OpenAPIRuntime

/// Voice shares the ordinary authenticated transport, refresh and ephemeral consent boundary.
extension DocumentAPI {
  public func transcribeCareerAnswer(
    audio: Data, providerID: String, model: String, applicationID: String?,
    mediaType: String = "audio/mp4", filename: String = "practice-answer.m4a"
  ) async throws -> JSONValue {
    guard !audio.isEmpty, audio.count <= 2 * 1024 * 1024,
      ["audio/webm", "audio/mp4", "audio/mpeg", "audio/mp3", "audio/wav", "audio/ogg"].contains(
        mediaType)
    else { throw APIError.invalidResponse }
    let metadata = try JSONValue.object([
      "providerId": .string(providerID), "model": .string(model),
    ]).data()
    guard let base = URL(string: origin + "/api/openapi") else { throw APIError.invalidResponse }
    let client = Client(
      serverURL: base, configuration: .init(dateTranscoder: .iso8601WithFractionalSeconds),
      transport: transport,
      middlewares: [
        AuthMiddleware(credential: credential, accountScope: accountScope, consentBody: metadata)
      ])
    typealias Part = Operations.TranscribeCareerAnswer.Input.Body.MultipartFormPayload
    func field(_ name: String, _ value: String) -> Part {
      .undocumented(
        .init(name: name, headerFields: [.contentType: "text/plain"], body: HTTPBody(value)))
    }
    var parts: [Part] = [field("providerId", providerID), field("model", model)]
    // Omitted applicationId defaults to null; never send the literal string "null".
    if let applicationID { parts.append(field("applicationId", applicationID)) }
    parts.append(
      .undocumented(
        .init(
          name: "audio", filename: filename, headerFields: [.contentType: mediaType],
          body: HTTPBody(audio))))
    let result = try await client.transcribeCareerAnswer(body: .multipartForm(.init(parts))).ok.body
      .json
    return .object(["id": .string(result.id), "text": .string(result.text)])
  }
}

/// Mirrors AI_VOICE_MODELS in packages/ai/src/types.ts; server revalidates model support.
public enum CareerVoiceModels {
  public static func models(provider: String, speech: Bool) -> [String] {
    switch (provider, speech) {
    case ("openai", false): ["gpt-4o-mini-transcribe", "gpt-4o-transcribe", "whisper-1"]
    case ("openai", true): ["gpt-4o-mini-tts", "tts-1"]
    case ("gemini", false): ["gemini-3.5-transcribe"]
    case ("gemini", true):
      ["gemini-3.8-flash-tts", "gemini-3.8-flash-lite-tts", "gemini-2.5-flash-preview-tts"]
    case ("mistral", false): ["voxtral-mini-latest"]
    case ("mistral", true): ["voxtral-mini-tts-latest"]
    case ("xai", false): ["grok-voice-transcribe-2.0"]
    case ("xai", true): ["grok-tts"]
    case ("groq", false): ["whisper-large-v3-turbo", "whisper-large-v3"]
    case ("vercel-ai-gateway", false):
      ["openai/gpt-4o-mini-transcribe", "google/gemini-3.5-transcribe", "openai/whisper-1"]
    case ("vercel-ai-gateway", true): ["openai/tts-1", "google/gemini-3.8-flash-tts"]
    default: []
    }
  }
}

/// Same opt-in English transcript correction as web recorder.ts. Other words stay untouched.
public enum TranscriptNumbers {
  private static let small = [
    "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven",
    "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
  ]
  private static let tens = [
    "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety",
  ]
  private static let scales = ["thousand": 1000, "million": 1_000_000]
  public static func digits(_ text: String) -> String {
    let word =
      "(?:" + (small + tens + ["hundred", "thousand", "million"]).joined(separator: "|") + #")\b"#
    let number = #"\b"# + word + #"(?:(?:[\s-]+|(?<=hundred|thousand)\s+and\s+)"# + word + ")*"
    let percent = #"\s+per\s?cent\b"#
    guard
      let range = try? NSRegularExpression(
        pattern: "(" + number + #")(\s+to\s+)("# + number + ")(" + percent + ")",
        options: .caseInsensitive),
      let phrase = try? NSRegularExpression(
        pattern: "(" + number + ")(" + percent + ")?", options: .caseInsensitive)
    else { return text }
    var result = range.stringByReplacingMatches(
      in: text, range: NSRange(text.startIndex..., in: text), withTemplate: "$1$4$2$3$4")
    let matches = phrase.matches(in: result, range: NSRange(result.startIndex..., in: result))
    for match in matches.reversed() {
      guard let wordsRange = Range(match.range(at: 1), in: result),
        let matchRange = Range(match.range, in: result),
        let value = parse(String(result[wordsRange]))
      else { continue }
      let percentage = match.range(at: 2).location != NSNotFound
      guard value >= 10 || percentage else { continue }
      result.replaceSubrange(matchRange, with: String(value) + (percentage ? "%" : ""))
    }
    return result
  }
  private static func parse(_ text: String) -> Int? {
    var total = 0
    var current = 0
    var last = ""
    for word in text.lowercased().split(whereSeparator: { $0.isWhitespace || $0 == "-" }).map(
      String.init)
    {
      if word == "and" { continue }
      if let value = small.firstIndex(of: word) {
        if last == "small" || last == "ten" && (value == 0 || value >= 10) { return nil }
        current += value
        last = "small"
      } else if let value = tens.firstIndex(of: word) {
        if last == "small" || last == "ten" { return nil }
        current += (value + 2) * 10
        last = "ten"
      } else if word == "hundred" {
        guard last == "small" || last == "ten", current < 100 else { return nil }
        current *= 100
        last = "hundred"
      } else {
        guard !last.isEmpty, last != "scale", let scale = scales[word] else { return nil }
        total += current * scale
        current = 0
        last = "scale"
      }
    }
    return total + current
  }
}
