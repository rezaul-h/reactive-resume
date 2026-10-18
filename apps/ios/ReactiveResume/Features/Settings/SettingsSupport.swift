import AuthenticationServices
import ReactiveResumeKit
import SwiftUI

/// One lifetime per Settings root/account; no profile or credentials survive sign-out.
@MainActor @Observable final class SettingsContext {
  var api: SettingsAPI?
  var scope: String?
  var profile: SettingsProfile?
  func connect(_ session: SessionModel) {
    let next = session.state.server.map { "\($0)|\(session.user?.sub ?? "")" }
    guard next != scope else { return }
    scope = next
    #if DEBUG
      if let key = ProcessInfo.processInfo.environment["RR_DEBUG_API_KEY"] {
        api = try? SettingsAPI(origin: session.server, credential: .apiKey(key), accountScope: session.accountScope)
      } else {
        api = try? SettingsAPI(origin: session.server, credential: .session(session.auth), accountScope: session.accountScope)
      }
    #else
      api = try? SettingsAPI(origin: session.server, credential: .session(session.auth), accountScope: session.accountScope)
    #endif
  }
}

struct SettingsPage<Value: Decodable & Sendable, Content: View>: View {
  @Environment(SessionModel.self) private var session
  @Environment(SettingsContext.self) private var context
  let title: LocalizedStringKey
  let resource: SettingsResource
  @ViewBuilder let content: (Value, SettingsAPI, @escaping () async -> Void) -> Content
  @State private var value: Value?
  @State private var error: APIError?
  var body: some View {
    Group {
      if let value, let api = context.api {
        Form {
          if let error {
            Section {
              Label(
                error.message,
                systemImage: error.isOffline ? "wifi.slash" : "exclamationmark.triangle")
              Button("Try Again") { Task { await load() } }
            }
          }
          content(value, api, { await load() }).disabled(error?.isOffline == true)
        }
        .refreshable { await load() }
      } else if let error {
        ContentUnavailableView {
          Label("Couldn't Load Settings", systemImage: "exclamationmark.triangle")
        } description: {
          Text(error.message)
        } actions: {
          Button("Try Again") { Task { await load() } }
        }
      } else {
        ProgressView()
      }
    }
    .navigationTitle(title)
    .navigationBarTitleDisplayMode(.inline)
    .navigationSubtitle(error?.isOffline == true ? "Offline · Read Only" : "")
    .task {
      context.connect(session)
      await load()
    }
  }
  private func load() async {
    guard let api = context.api else { return }
    if value == nil, let data = await api.cached(resource) {
      value = try? JSONDecoder().decode(Value.self, from: data)
    }
    do {
      value = try JSONDecoder().decode(Value.self, from: await api.read(resource))
      error = nil
      if let profile = value as? SettingsProfile { context.profile = profile }
    } catch { self.error = APIError(error) }
  }
}

struct SettingsWebLink: View {
  @Environment(SessionModel.self) private var session
  @Environment(\.webAuthenticationSession) private var browser
  let title: LocalizedStringKey
  var path = "/dashboard/settings/account"
  var destructive = false
  var body: some View {
    Button(role: destructive ? .destructive : nil) {
      Task { await browser.browse(URL(string: session.server + path)!) }
    } label: {
      Label(title, systemImage: "arrow.up.forward.square")
    }.accessibilityHint("Opens in a browser sheet")
  }
}

struct SettingsActionError: View {
  let message: String?
  var body: some View {
    if let message {
      Section {
        Label(message, systemImage: "exclamationmark.triangle").foregroundStyle(.secondary)
      }
    }
  }
}
