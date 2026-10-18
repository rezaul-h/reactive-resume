import ReactiveResumeKit
import SwiftUI

/// Chooses the server for the next sign-in: the official one, or a self-hosted origin checked through its OAuth metadata.
struct ServerPickerView: View {
	@Environment(SessionModel.self) private var session
	@Environment(\.dismiss) private var dismiss
	@State private var address = ""
	@State private var check = Check.idle

	enum Check: Equatable {
		case idle
		case checking(String)
		case ready(String)
		case failed(String)
	}

	var body: some View {
		NavigationStack {
			Form {
				Section {
					Button { choose(ServerConfig.defaultOrigin) } label: {
						HStack {
							VStack(alignment: .leading, spacing: 2) {
								Text(verbatim: ServerConfig.displayHost(ServerConfig.defaultOrigin))
								Text("The official server").font(.footnote).foregroundStyle(.secondary)
							}
							Spacer()
							if session.targetServer == ServerConfig.defaultOrigin {
								Image(systemName: "checkmark").foregroundStyle(.tint).accessibilityLabel("Selected")
							}
						}
					}
					.tint(.primary)
				}

				Section {
					TextField("resume.example.org", text: $address)
						.keyboardType(.URL)
						.textContentType(.URL)
						.textInputAutocapitalization(.never)
						.autocorrectionDisabled()
						.submitLabel(.go)
						.onSubmit { Task { await verify() } }
					status
				} header: {
					Text("Self-Hosted Server")
				} footer: {
					Text("Enter the address you open Reactive Resume at in a browser. The app checks that the server allows app sign-in.")
				}
			}
			.navigationTitle("Server")
			.navigationBarTitleDisplayMode(.inline)
			.toolbar {
				ToolbarItem(placement: .cancellationAction) {
					Button("Cancel", role: .cancel) { dismiss() }
				}
				ToolbarItem(placement: .confirmationAction) {
					Button("Use Server") {
						if case let .ready(origin) = check { choose(origin) }
					}
					.disabled(!isReady)
				}
			}
			.task(id: address) {
				// Check once typing pauses.
				check = .idle
				guard !address.trimmingCharacters(in: .whitespaces).isEmpty else { return }
				try? await Task.sleep(for: .milliseconds(600))
				guard !Task.isCancelled else { return }
				await verify()
			}
			.onAppear {
				if session.targetServer != ServerConfig.defaultOrigin {
					address = ServerConfig.displayHost(session.targetServer)
				}
			}
		}
	}

	private var isReady: Bool {
		if case .ready = check { true } else { false }
	}

	@ViewBuilder private var status: some View {
		switch check {
		case .idle:
			EmptyView()
		case let .checking(origin):
			HStack(spacing: 8) {
				ProgressView()
				Text("Checking \(ServerConfig.displayHost(origin))…").foregroundStyle(.secondary)
			}
		case .ready:
			Label {
				Text("Ready for sign-in")
			} icon: {
				Image(systemName: "checkmark.circle.fill").symbolRenderingMode(.multicolor)
			}
		case let .failed(message):
			Label {
				Text(verbatim: message)
			} icon: {
				Image(systemName: "exclamationmark.triangle.fill").symbolRenderingMode(.multicolor)
			}
		}
	}

	private func verify() async {
		guard let origin = ServerConfig.origin(from: address) else {
			check = .failed(String(localized: "Enter an address like resume.example.org."))
			return
		}
		guard ServerConfig.isAllowed(origin) else {
			check = .failed(String(localized: "This server uses http. The app needs https."))
			return
		}
		check = .checking(origin)
		do {
			_ = try await session.auth.discover(origin: origin)
			if case .checking(origin) = check { check = .ready(origin) }
		} catch {
			guard case .checking(origin) = check else { return }
			check = .failed((error as? ServerError ?? .unreachable).message)
		}
	}

	private func choose(_ origin: String) {
		session.targetServer = origin
		dismiss()
	}
}
