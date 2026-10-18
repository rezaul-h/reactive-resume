import PhotosUI
import ReactiveResumeKit
import SwiftUI

struct ProfileView: View {
  @State private var context: SettingsContext
  init(context: SettingsContext = SettingsContext()) { _context = State(initialValue: context) }
  var body: some View {
    SettingsPage<SettingsProfile, _>(title: "Profile", resource: .profile) {
      profile, api, reload in
      ProfileFields(profile: profile, api: api, reload: reload)
    }.environment(context)
  }
}
private struct ProfileFields: View {
  let profile: SettingsProfile
  let api: SettingsAPI
  let reload: () async -> Void
  @State private var name = ""
  @State private var username = ""
  @State private var photo: PhotosPickerItem?
  @State private var busy = false
  @State private var message: String?
  @State private var saved = false
  var body: some View {
    Section("Profile Photo") {
      if let image = profile.image, let url = URL(string: image) {
        AsyncImage(url: url) { image in
          image.resizable().scaledToFit()
        } placeholder: {
          ProgressView()
        }
        .frame(maxHeight: 100).accessibilityLabel("Profile photo")
      }
      PhotosPicker("Change Photo", selection: $photo, matching: .images).disabled(busy)
      if profile.image != nil {
        Button("Remove Photo", role: .destructive) { saveImage(nil) }.disabled(busy)
      }
    }
    Section {
      TextField("Name", text: $name).textContentType(.name)
      TextField("Username", text: $username).textContentType(.username).textInputAutocapitalization(
        .never
      ).autocorrectionDisabled()
      Button("Save Profile") { Task { await save() } }.disabled(busy)
      if busy { ProgressView() }
      if saved { Label("Saved", systemImage: "checkmark.circle") }
    } header: {
      Text("Profile")
    } footer: {
      Text(
        "Your username is part of every public link. Account photos do not change resume pictures.")
    }
    Section("Email") {
      Text(profile.email).textSelection(.enabled)
      LabeledContent("Verified", value: profile.emailVerified ? "Yes" : "No")
      SettingsWebLink(title: "Change Email or Resend Verification")
    }
    SettingsActionError(message: message)
      .task {
        name = profile.name
        username = profile.username
      }
      .onChange(of: photo) { _, next in
        guard let next else { return }
        Task {
          busy = true
          message = nil
          defer {
            busy = false
            photo = nil
          }
          do {
            guard let data = try await next.loadTransferable(type: Data.self) else {
              throw APIError.invalidResponse
            }
            let type = next.supportedContentTypes.first ?? .jpeg
            let image = try await api.uploadPhoto(
              data, contentType: type.preferredMIMEType ?? "image/jpeg",
              fileExtension: type.preferredFilenameExtension ?? "jpg")
            try await api.setProfileImage(image)
            await reload()
          } catch { message = APIError(error).message }
        }
      }
      .sensoryFeedback(.success, trigger: saved)
  }
  private func saveImage(_ image: String?) {
    Task {
      busy = true
      defer { busy = false }
      do {
        try await api.setProfileImage(image)
        await reload()
      } catch { message = APIError(error).message }
    }
  }
  private func save() async {
    let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
    guard (1...64).contains(trimmed.utf16.count), (3...64).contains(username.utf16.count),
      username.range(of: "^[a-z0-9._-]+$", options: .regularExpression) != nil
    else {
      message =
        "Enter a name up to 64 characters and a username with 3–64 lowercase letters, numbers, dots, hyphens or underscores."
      return
    }
    busy = true
    message = nil
    saved = false
    defer { busy = false }
    do {
      try await api.updateProfile(
        name: trimmed == profile.name ? nil : trimmed,
        username: username == profile.username ? nil : username)
      saved = true
      await reload()
    } catch { message = APIError(error).message }
  }
}

struct PreferencesView: View {
  @State private var context: SettingsContext
  init(context: SettingsContext = SettingsContext()) { _context = State(initialValue: context) }
  var body: some View {
    SettingsPage<SettingsProfile, _>(title: "Preferences", resource: .profile) {
      profile, api, reload in
      PreferenceFields(profile: profile, api: api, reload: reload)
    }.environment(context)
  }
}
private struct PreferenceFields: View {
  let profile: SettingsProfile
  let api: SettingsAPI
  let reload: () async -> Void
  @State private var message: String?
  @State private var busy = false
  @State private var theme = "system"
  var body: some View {
    Section {
      Picker("Appearance", selection: $theme) {
        Text("System").tag("system")
        Text("Light").tag("light")
        Text("Dark").tag("dark")
      }
      .task { theme = await SettingsAppearance.load() }
      .onChange(of: theme) { _, next in
        SettingsAppearance.apply(next)
        Task { await SettingsAppearance.save(next) }
      }
    } header: {
      Text("Appearance")
    } footer: {
      Text("Resumes always render on white paper, whatever the theme.")
    }
    Section {
      Link("Interface Language", destination: URL(string: UIApplication.openSettingsURLString)!)
      Link(
        "Help Translate", destination: URL(string: "https://crowdin.com/project/reactive-resume")!)
    } header: {
      Text("Language")
    } footer: {
      Text(
        "Interface only. Each resume sets its own language in Design. Available app languages follow iOS settings."
      )
    }
    Section {
      NavigationLink {
        TimezonePicker(selected: profile.timezone) { zone in await save(zone) }
      } label: {
        LabeledContent("Timezone", value: profile.timezone)
      }
      Button("Use Device Timezone (\(TimeZone.current.identifier))") {
        Task { await save(TimeZone.current.identifier) }
      }.disabled(busy)
      if busy { ProgressView() }
    } header: {
      Text("Timezone")
    } footer: {
      Text("Interview times, reminders and schedules in Career use it.")
    }
    SettingsActionError(message: message)
  }
  private func save(_ zone: String) async {
    busy = true
    message = nil
    defer { busy = false }
    do {
      try await api.updateProfile(timezone: zone)
      await reload()
    } catch { message = APIError(error).message }
  }
}
private struct TimezonePicker: View {
  let selected: String
  let save: (String) async -> Void
  @Environment(\.dismiss) private var dismiss
  @State private var query = ""
  @State private var busy = false
  private var zones: [String] {
    (["UTC"] + TimeZone.knownTimeZoneIdentifiers).filter {
      query.isEmpty || $0.localizedCaseInsensitiveContains(query)
    }
  }
  var body: some View {
    List(zones, id: \.self) { zone in
      Button {
        Task {
          busy = true
          await save(zone)
          busy = false
          dismiss()
        }
      } label: {
        HStack {
          Text(zone)
          if selected == zone { Image(systemName: "checkmark").accessibilityLabel("Selected") }
        }
      }.disabled(busy)
    }.searchable(text: $query, prompt: "Search Timezones").navigationTitle("Timezone")
  }
}

/// App appearance is device-local, matching the web's device-local theme.
enum SettingsAppearance {
  static func apply(_ theme: String) {
    for scene in UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }) {
      for window in scene.windows {
        window.overrideUserInterfaceStyle =
          theme == "dark" ? .dark : theme == "light" ? .light : .unspecified
      }
    }
  }
  nonisolated private static let storage = SettingsAppearanceStorage()
  nonisolated static func load() async -> String { await storage.load() }
  nonisolated static func save(_ theme: String) async { await storage.save(theme) }
}

private actor SettingsAppearanceStorage {
  private var file: URL {
    URL.applicationSupportDirectory.appending(path: "settings-appearance.txt")
  }
  func load() -> String {
    guard let data = try? Data(contentsOf: file), let value = String(data: data, encoding: .utf8),
      ["system", "light", "dark"].contains(value)
    else { return "system" }
    return value
  }
  func save(_ theme: String) {
    try? FileManager.default.createDirectory(
      at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
    try? Data(theme.utf8).write(to: file, options: .atomic)
  }
}
