import AVFoundation
import CryptoKit
import ReactiveResumeKit
import SwiftUI
import UniformTypeIdentifiers

struct CareerVoiceControls: View {
  let applicationID: String
  let question: String
  @Binding var answer: String
  @Binding var spoken: Bool
  @Binding var transcriptID: String?
  @Binding var working: Bool
  @Environment(SessionModel.self) private var session
  @Environment(\.scenePhase) private var scenePhase
  @State private var voice = CareerVoiceSession()
  @State private var providers: [JSONValue] = []
  @State private var transcriber = ""
  @State private var transcriptionModel = ""
  @State private var reader = ""
  @State private var speechModel = ""
  @State private var keep = false
  @State private var operation: Task<Void, Never>?
  @State private var operationID = UUID()
  @State private var busy = false
  @State private var error: String?
  @State private var importing = false
  @State private var mediaType = "audio/mp4"
  @State private var audioFilename = "practice-answer.m4a"
  @State private var exportRecording = false
  @State private var exportData = Data()
  private func capable(_ speech: Bool) -> [JSONValue] {
    providers.filter {
      !CareerVoiceModels.models(provider: $0["provider"]?.string ?? "", speech: speech).isEmpty
    }
  }
  private func models(_ id: String, speech: Bool) -> [String] {
    CareerVoiceModels.models(
      provider: providers.first { $0["id"]?.string == id }?["provider"]?.string ?? "",
      speech: speech)
  }
  var body: some View {
    Group {
      Picker("Answer Mode", selection: $spoken) {
        Text("Typed").tag(false)
        Text("Spoken").tag(true)
      }.disabled(busy || voice.recording || voice.starting)
      if spoken {
        recordingControls
        connectionPicker(speech: false)
        if capable(false).isEmpty {
          Text(
            "Add a tested connection with transcription in AI Providers, or type using keyboard dictation."
          ).foregroundStyle(.secondary)
          AIProviderLink()
        }
      }
      if !question.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
        connectionPicker(speech: true)
        Button(
          voice.playing || busy ? "Stop Audio" : "Hear Question",
          systemImage: voice.playing || busy ? "stop.fill" : "speaker.wave.2"
        ) {
          if voice.playing || busy {
            cancelOperation()
            voice.stopPlayback()
          } else {
            hear()
          }
        }.disabled(voice.recording || voice.starting || question.utf16.count > 2000)
        if question.utf16.count > 2000 {
          Text("Read aloud supports questions up to 2,000 characters.").font(.caption)
        }
      }
      if let error = error ?? voice.error { Text(error).foregroundStyle(.red) }
    }
    .task(id: session.accountScope) { await loadProviders() }
    .onChange(of: voice.recording) { _, recording in
      updateWorking()
      AccessibilityNotification.Announcement(
        recording
          ? String(localized: "Recording started")
          : String(localized: "Recording stopped at \(voice.seconds) seconds")
      ).post()
    }
    .onChange(of: voice.completedRecordings) { _, _ in
      guard spoken, let audio = voice.audio, !voice.recording, !busy else { return }
      // Transcription still goes through the existing per-operation consent middleware before upload.
      transcribe(audio)
    }
    .onChange(of: voice.starting) { _, _ in updateWorking() }
    .onChange(of: busy) { _, _ in updateWorking() }
    .onChange(of: voice.seconds) { _, seconds in
      if voice.recording && seconds > 0 && seconds % 30 == 0 {
        AccessibilityNotification.Announcement(String(localized: "Recorded \(seconds) seconds"))
          .post()
      }
    }
    .onChange(of: scenePhase) { _, phase in
      // Permission prompts temporarily make the scene inactive; keep only that pending prompt.
      if phase == .background || phase == .inactive && !voice.starting { stopAll() }
    }
    .onReceive(NotificationCenter.default.publisher(for: AVAudioSession.interruptionNotification)) {
      _ in stopAll()
    }
    .onChange(of: question) { _, _ in
      cancelOperation()
      voice.stopPlayback()
    }
    .onChange(of: spoken) { _, value in
      if !value {
        voice.discard()
        transcriptID = nil
      }
    }
    .onChange(of: [transcriber, transcriptionModel, reader, speechModel]) { _, _ in
      savePreferences()
    }
    .onChange(of: keep) { _, _ in savePreferences() }
    .fileImporter(isPresented: $importing, allowedContentTypes: [.audio]) { result in
      if case .success(let url) = result {
        importAudio(url)
      } else if case .failure(let failure) = result {
        error = AIErrorText.describe(failure)
      }
    }
    .fileExporter(
      isPresented: $exportRecording, document: CareerRecordingDocument(data: exportData),
      contentType: UTType(mimeType: mediaType) ?? .audio, defaultFilename: audioFilename
    ) { result in
      if case .failure(let failure) = result { error = AIErrorText.describe(failure) }
      exportData = Data()
    }
    .onDisappear { stopAll() }
  }
  private var recordingControls: some View {
    Group {
      Text(
        "Record up to 2 minutes. When recording stops, transcription asks for your consent before uploading. The server keeps transcripts, never recordings."
      ).font(.footnote)
      if voice.denied {
        Text("Microphone access is off. Enable it in Settings, or keep typing.")
        Link(
          "Open Microphone Settings", destination: URL(string: UIApplication.openSettingsURLString)!
        )
      }
      if voice.recording {
        Text("Recorded \(voice.seconds) seconds of 120")
          .monospacedDigit().accessibilityAddTraits(.updatesFrequently)
        ProgressView(value: Double(voice.level)).accessibilityLabel("Microphone Level")
        Button("Stop Recording", systemImage: "stop.circle.fill") { Task { await voice.stop() } }
        Button("Cancel Recording", role: .cancel) { voice.discard() }
      } else {
        Button("Choose Audio File", systemImage: "doc") { importing = true }.disabled(
          busy || voice.starting)
        Button("Record Your Answer", systemImage: "mic.circle") {
          mediaType = "audio/mp4"
          audioFilename = "practice-answer.m4a"
          Task { await voice.start() }
        }
        .disabled(busy || voice.starting)
        if voice.starting { ProgressView("Starting Recorder") }
      }
      if voice.atLimit {
        Text("Two-minute limit reached. Review your transcript or retry transcription.").font(
          .caption)
      }
      if let audio = voice.audio {
        Button(
          voice.playing ? "Stop Audio" : "Play Recording",
          systemImage: voice.playing ? "stop.circle" : "play.circle"
        ) {
          do {
            if voice.playing { voice.stopPlayback() } else { try voice.play(audio) }
          } catch { self.error = AIErrorText.describe(error) }
        }.disabled(busy || voice.recording)
        Toggle("Keep Recording Until I Leave", isOn: $keep).disabled(busy)
        if keep {
          Button("Save Recording", systemImage: "square.and.arrow.up") {
            exportData = audio
            exportRecording = true
          }.disabled(busy || voice.recording)
        }
        Button("Transcribe Recording", systemImage: "text.bubble") { transcribe(audio) }
          .disabled(busy || transcriber.isEmpty || transcriptionModel.isEmpty || voice.recording)
        Button("Discard Recording", role: .destructive) {
          voice.discard()
          voice.stopPlayback()
        }.disabled(busy)
      }
      if busy {
        ProgressView("Processing Audio")
        Button("Cancel Voice Request", role: .cancel) { cancelOperation() }
      }
      Button("Type Instead") { spoken = false }
      if transcriptID != nil {
        Button("Write Numbers as Digits") { answer = TranscriptNumbers.digits(answer) }.disabled(
          busy)
        Text(
          "Review and edit your transcript before getting feedback. Changes are saved with that transcript."
        ).font(.caption)
      }
    }
  }
  private func connectionPicker(speech: Bool) -> some View {
    Group {
      Picker(
        speech ? "Read Aloud With" : "Transcribe With", selection: speech ? $reader : $transcriber
      ) {
        if speech {
          Text("System Voice (On Device)").tag("")
        } else {
          Text("Choose Connection").tag("")
        }
        ForEach(Array(capable(speech).enumerated()), id: \.offset) { _, provider in
          Text(provider["label"]?.string ?? "AI").tag(provider["id"]?.string ?? "")
        }
      }.disabled(busy || voice.recording || voice.starting)
        .onChange(of: speech ? reader : transcriber) { _, id in
          if speech {
            if !models(id, speech: true).contains(speechModel) {
              speechModel = models(id, speech: true).first ?? ""
            }
          } else if !models(id, speech: false).contains(transcriptionModel) {
            transcriptionModel = models(id, speech: false).first ?? ""
          }
        }
      let id = speech ? reader : transcriber
      if !id.isEmpty {
        Picker("Voice Model", selection: speech ? $speechModel : $transcriptionModel) {
          ForEach(models(id, speech: speech), id: \.self) { Text($0).tag($0) }
        }.disabled(busy || voice.recording || voice.starting)
      }
    }
  }
  private func updateWorking() { working = busy || voice.recording || voice.starting }
  private func cancelOperation() {
    operationID = UUID()
    operation?.cancel()
    operation = nil
    busy = false
  }
  private func stopAll() {
    cancelOperation()
    // Before discard: a pending recorder's cleanup, not the main thread, releases the audio session.
    voice.stopPlayback()
    voice.discard()
    working = false
  }
  private func importAudio(_ url: URL) {
    cancelOperation()
    voice.discard()
    voice.stopPlayback()
    busy = true
    let token = operationID
    operation = Task {
      defer { if operationID == token { busy = false } }
      do {
        let (data, type) = try await Task.detached {
          let access = url.startAccessingSecurityScopedResource()
          defer { if access { url.stopAccessingSecurityScopedResource() } }
          let values = try url.resourceValues(forKeys: [.fileSizeKey, .contentTypeKey])
          let size = values.fileSize ?? 0
          var type = values.contentType?.preferredMIMEType ?? ""
          if ["audio/x-m4a", "audio/m4a"].contains(type) { type = "audio/mp4" }
          if type == "audio/x-wav" { type = "audio/wav" }
          guard size > 0, size <= 2 * 1024 * 1024,
            ["audio/webm", "audio/mp4", "audio/mpeg", "audio/mp3", "audio/wav", "audio/ogg"]
              .contains(type)
          else { throw APIError.invalidResponse }
          let data = try Data(contentsOf: url)
          guard !data.isEmpty, data.count <= 2 * 1024 * 1024 else { throw APIError.invalidResponse }
          return (data, type)
        }.value
        try Task.checkCancellation()
        guard token == operationID else { return }
        mediaType = type
        audioFilename = "practice-answer." + (url.pathExtension.isEmpty ? "m4a" : url.pathExtension)
        voice.audio = data
        error = nil
      } catch {
        if token == operationID {
          self.error = String(
            localized: "Choose a supported audio file up to 2 MB: M4A, MP3, WAV, Ogg or WebM.")
        }
      }
    }
  }
  private func transcribe(_ audio: Data) {
    guard let api = session.aiAPI else { return }
    cancelOperation()
    voice.stopPlayback()
    busy = true
    error = nil
    let token = operationID
    let provider = transcriber
    let model = transcriptionModel
    let type = mediaType
    let filename = audioFilename
    operation = Task {
      defer { if operationID == token { busy = false } }
      do {
        let result = try await api.transcribeCareerAnswer(
          audio: audio, providerID: provider, model: model, applicationID: applicationID,
          mediaType: type, filename: filename)
        try Task.checkCancellation()
        guard token == operationID, let text = result["text"]?.string, let id = result["id"]?.string
        else { return }
        answer = text
        transcriptID = id
        if !keep { voice.audio = nil }
      } catch {
        guard token == operationID else { return }
        self.error =
          String(
            localized:
              "Couldn't transcribe. Your recording is still here. Retry or type your answer.") + " "
          + AIErrorText.describe(error)
      }
    }
  }
  private func hear() {
    if reader.isEmpty {
      do { try voice.speak(question) } catch { self.error = AIErrorText.describe(error) }
      return
    }
    guard let api = session.aiAPI else { return }
    cancelOperation()
    error = nil
    busy = true
    let token = operationID
    let provider = reader
    let model = speechModel
    let text = question
    operation = Task {
      defer { if operationID == token { busy = false } }
      do {
        let result = try await api.json(
          "POST", "/career/voice/speak",
          body: .object([
            "providerId": .string(provider), "model": .string(model), "text": .string(text),
          ]))
        try Task.checkCancellation()
        guard token == operationID else { return }
        let audio = await Task.detached { Data(base64Encoded: result["audio"]?.string ?? "") }.value
        guard let audio, !audio.isEmpty else { throw APIError.invalidResponse }
        try Task.checkCancellation()
        guard token == operationID else { return }
        try voice.play(audio, mediaType: result["mediaType"]?.string)
      } catch {
        guard token == operationID else { return }
        self.error = AIErrorText.describe(error)
      }
    }
  }
  private var preferencesKey: String {
    "me.rxresu.voice."
      + SHA256.hash(data: Data((session.accountScope ?? "").utf8)).map {
        String(format: "%02x", $0)
      }.joined()
  }
  private func savePreferences() {
    guard !providers.isEmpty else { return }
    UserDefaults.standard.set(
      [
        "transcriber": transcriber, "transcriptionModel": transcriptionModel, "reader": reader,
        "speechModel": speechModel, "keep": keep,
      ] as [String: Any], forKey: preferencesKey)
  }
  private func loadProviders() async {
    stopAll()
    guard let api = session.aiAPI else { return }
    do {
      providers =
        try await api.json("GET", "/ai-providers").array?.filter {
          $0["enabled"]?.bool == true && $0["testStatus"]?.string == "success"
        } ?? []
      let preferences = UserDefaults.standard.dictionary(forKey: preferencesKey) ?? [:]
      let savedTranscriber = preferences["transcriber"] as? String ?? ""
      let savedReader = preferences["reader"] as? String
      transcriber =
        capable(false).first { $0["id"]?.string == savedTranscriber }?["id"]?.string ?? capable(
          false
        ).first?["id"]?.string ?? ""
      reader =
        savedReader == ""
        ? ""
        : capable(true).first { $0["id"]?.string == savedReader }?["id"]?.string ?? capable(true)
          .first?["id"]?.string ?? ""
      let savedTranscriptionModel = preferences["transcriptionModel"] as? String ?? ""
      let savedSpeechModel = preferences["speechModel"] as? String ?? ""
      transcriptionModel =
        models(transcriber, speech: false).contains(savedTranscriptionModel)
        ? savedTranscriptionModel : models(transcriber, speech: false).first ?? ""
      speechModel =
        models(reader, speech: true).contains(savedSpeechModel)
        ? savedSpeechModel : models(reader, speech: true).first ?? ""
      keep = preferences["keep"] as? Bool ?? false
    } catch { self.error = AIErrorText.describe(error) }
  }
}

/// Career and Knowledge keep the exact chosen application/story when entering spoken practice.
struct CareerSpokenPracticeEntry: View {
  var story: JSONValue? = nil
  @Environment(SessionModel.self) private var session
  private var applications: [ApplicationRecord] {
    let all = session.applications?.applications ?? []
    if let id = story?["applicationId"]?.string { return all.filter { $0.id == id } }
    return all
  }
  var body: some View {
    List {
      if applications.isEmpty {
        Text("Add an application before practising an answer.").foregroundStyle(.secondary)
      }
      ForEach(applications) { application in
        NavigationLink(application.company + " · " + application.role) {
          ApplicationAIView(
            application: application, tab: "Practise", initialQuestion: question,
            initialStory: story?["id"]?.string ?? "", initiallySpoken: true)
        }
      }
    }.navigationTitle("Choose Application").task { await session.applications?.start() }
  }
  private var question: String {
    guard let title = story?["title"]?.string else { return "" }
    return String(
      localized: "Tell me about “\(title)”. What was your part, what did you do, and what changed?")
  }
}

private struct CareerRecordingDocument: FileDocument {
  static var readableContentTypes: [UTType] { [.audio] }
  let data: Data
  init(data: Data) { self.data = data }
  init(configuration: ReadConfiguration) throws {
    data = configuration.file.regularFileContents ?? Data()
  }
  func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
    FileWrapper(regularFileWithContents: data)
  }
}
