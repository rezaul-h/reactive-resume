import AVFoundation
import Foundation
import Observation
import ReactiveResumeKit
import UniformTypeIdentifiers

/// The recorder and its temporary file stay off the main actor. No audio enters durable app storage.
private actor CareerRecorder {
  private var recorder: AVAudioRecorder?
  private var url: URL?
  private var started = Date()
  private var token: Int?
  func start(token: Int) throws {
    self.token = token
    let session = AVAudioSession.sharedInstance()
    try session.setCategory(.playAndRecord, mode: .spokenAudio, options: [.defaultToSpeaker])
    try session.setActive(true)
    let url = FileManager.default.temporaryDirectory.appending(
      path: "practice-" + UUID().uuidString + ".m4a")
    self.url = url
    var values = URLResourceValues()
    values.isExcludedFromBackup = true
    let recorder = try AVAudioRecorder(
      url: url,
      settings: [
        AVFormatIDKey: kAudioFormatMPEG4AAC, AVSampleRateKey: 44_100,
        AVNumberOfChannelsKey: 1, AVEncoderBitRateKey: 64_000,
      ])
    self.recorder = recorder
    recorder.isMeteringEnabled = true
    started = Date()
    guard recorder.record(forDuration: 120) else { throw APIError.invalidResponse }
    var file = url
    try? file.setResourceValues(values)
  }
  func sample() -> (Double, Float, Bool) {
    guard let recorder else { return (0, 0, false) }
    recorder.updateMeters()
    return (
      Date().timeIntervalSince(started), pow(10, recorder.averagePower(forChannel: 0) / 20),
      recorder.isRecording
    )
  }
  func finish(token: Int, keep: Bool) throws -> Data? {
    guard self.token == token else { return nil }
    self.token = nil
    recorder?.stop()
    recorder = nil
    defer {
      if let url { try? FileManager.default.removeItem(at: url) }
      url = nil
      try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }
    guard keep, let url else { return nil }
    let size = try url.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0
    guard size > 0, size <= 2 * 1024 * 1024 else { throw APIError.invalidResponse }
    return try Data(contentsOf: url)
  }
}

@MainActor @Observable
final class CareerVoiceSession: NSObject, AVAudioPlayerDelegate, AVSpeechSynthesizerDelegate {
  private let capture = CareerRecorder()
  private let speech = AVSpeechSynthesizer()
  private var player: AVAudioPlayer?
  private var ticker: Task<Void, Never>?
  private var generation = 0
  private var pending = false
  private var cleanup: Task<Void, Never>?
  var recording = false
  var starting = false
  var seconds = 0
  var level: Float = 0
  var audio: Data?
  var playing = false
  var denied = false
  var error: String?
  var atLimit = false
  /// Emits only after a successful stop, including the hardware duration limit. Discard/import never emits.
  private(set) var completedRecordings = 0
  override init() {
    super.init()
    speech.delegate = self
  }
  func start() async {
    guard !starting, !recording else { return }
    stopPlayback()
    discard()
    error = nil
    denied = false
    starting = true
    pending = true
    let token = generation
    let allowed = await AVAudioApplication.requestRecordPermission()
    guard generation == token else { return }
    starting = false
    guard allowed else {
      denied = true
      pending = false
      return
    }
    do {
      await cleanup?.value
      guard generation == token else { return }
      try await capture.start(token: token)
      guard generation == token else {
        _ = try? await capture.finish(token: token, keep: false)
        return
      }
      recording = true
      seconds = 0
      atLimit = false
      ticker = Task { [weak self] in
        while !Task.isCancelled {
          try? await Task.sleep(for: .milliseconds(200))
          guard !Task.isCancelled, let self else { return }
          let sample = await self.capture.sample()
          guard !Task.isCancelled else { return }
          self.seconds = min(120, Int(sample.0))
          self.level = sample.1
          if !sample.2 || sample.0 >= 120 {
            self.atLimit = self.seconds >= 119
            await self.stop()
            return
          }
        }
      }
    } catch {
      _ = try? await capture.finish(token: token, keep: false)
      guard generation == token else { return }
      pending = false
      self.error = String(localized: "Couldn't start recording. Try again or type your answer.")
    }
  }
  func stop() async {
    guard recording else { return }
    ticker?.cancel()
    ticker = nil
    recording = false
    let token = generation
    do {
      let data = try await capture.finish(token: token, keep: true)
      guard token == generation else { return }
      audio = data
      pending = false
      if data != nil { completedRecordings += 1 }
    } catch {
      guard generation == token else { return }
      pending = false
      self.error = String(localized: "That recording was empty or over 2 MB. Try a shorter answer.")
    }
  }
  func discard() {
    let token = generation
    generation += 1
    ticker?.cancel()
    ticker = nil
    recording = false
    starting = false
    audio = nil
    level = 0
    if pending {
      pending = false
      let capture = capture
      let previous = cleanup
      cleanup = Task {
        await previous?.value
        _ = try? await capture.finish(token: token, keep: false)
      }
    }
  }
  func speak(_ text: String) throws {
    stopPlayback()
    try playbackSession()
    let utterance = AVSpeechUtterance(string: text)
    utterance.voice = AVSpeechSynthesisVoice(language: Locale.current.identifier)
    playing = true
    speech.speak(utterance)
  }
  func play(_ data: Data, mediaType: String? = nil) throws {
    stopPlayback()
    try playbackSession()
    player = try AVAudioPlayer(
      data: data, fileTypeHint: mediaType.flatMap { UTType(mimeType: $0)?.identifier })
    player?.delegate = self
    guard player?.play() == true else { throw APIError.invalidResponse }
    playing = true
  }
  private func playbackSession() throws {
    let session = AVAudioSession.sharedInstance()
    try session.setCategory(.playback, mode: .spokenAudio)
    try session.setActive(true)
  }
  func stopPlayback() {
    player?.stop()
    player = nil
    speech.stopSpeaking(at: .immediate)
    playing = false
    // A pending recording still owns the session; deactivating here would block the main thread on it.
    if !recording && !starting && !pending {
      try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }
  }
  nonisolated func audioPlayerDidFinishPlaying(_ player: AVAudioPlayer, successfully flag: Bool) {
    Task { @MainActor in self.stopPlayback() }
  }
  nonisolated func speechSynthesizer(
    _ synthesizer: AVSpeechSynthesizer, didFinish utterance: AVSpeechUtterance
  ) {
    Task { @MainActor in self.stopPlayback() }
  }
}
