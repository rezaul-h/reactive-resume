import Charts
import CoreImage.CIFilterBuiltins
import ReactiveResumeKit
import SwiftUI

/// Share, as the web's Link tab: the public switch, the address with its live check, visitor downloads, the password,
/// copy/share/open/QR, then views and downloads. Private is the default; turning the link off keeps the address.
/// Each change is saved at once through the draft (`serverWrite`), so the next edit doesn't read as a conflict.
struct SharePanel: View {
	let draft: DraftSession
	let api: DocumentAPI
	let username: String?
	@State private var slug = ""
	@State private var check: SlugCheck?
	@State private var failure: String?
	@State private var working = false
	@State private var passwordSheet = false
	@State private var confirmRemovePassword = false
	@State private var qr = false
	@State private var copied = false

	private var document: JSONValue { draft.document ?? .null }
	private var isPublic: Bool { document["isPublic"]?.bool ?? false }
	private var savedSlug: String { document["slug"]?.string ?? "" }
	private var hasPassword: Bool { document["hasPassword"]?.bool ?? false }
	private var host: String { URL(string: api.origin)?.host(percentEncoded: false).map { host in URL(string: api.origin)?.port.map { "\(host):\($0)" } ?? host } ?? api.origin }
	private var url: URL? { username.flatMap { URL(string: "\(api.origin)/\($0)/\(savedSlug)") } }
	private var wellFormed: Bool { slug.range(of: "^[a-z0-9]+(-[a-z0-9]+)*$", options: .regularExpression) != nil }
	private var changed: Bool { slug != savedSlug }

	var body: some View {
		Form {
			Section {
				Toggle("Public Link", isOn: Binding { isPublic } set: { value in
					write(["isPublic": .bool(value)])
				})
				.disabled(working || draft.isLocked)
			} footer: {
				Text(isPublic ? "On. Anyone with the link can view. It isn't listed or indexed by search engines." : "Off. Only you can see this resume.")
			}

			Section {
				LabeledContent {
					TextField("Address", text: $slug)
						.textInputAutocapitalization(.never)
						.autocorrectionDisabled()
						.keyboardType(.URL)
						.disabled(!isPublic || draft.isLocked)
				} label: {
					Text(verbatim: "\(host)/\(username ?? "…")/").foregroundStyle(.secondary).lineLimit(1).truncationMode(.head)
				}
				if isPublic, let url {
					ShareLink(item: url) { Label("Share Link", systemImage: "square.and.arrow.up") }
						.disabled(changed)
					Button(copied ? "Copied" : "Copy Link", systemImage: copied ? "checkmark" : "doc.on.doc") {
						UIPasteboard.general.url = url
						copied = true
					}
					.contentTransition(.symbolEffect(.replace))
					.disabled(changed)
					Link(destination: url) { Label("Open Public Page", systemImage: "safari") }
					Button("QR Code", systemImage: "qrcode") { qr = true }
				}
			} header: {
				Text("Address")
			} footer: {
				addressMessage
			}

			if isPublic {
				Section {
					Toggle("Visitors Can Download the PDF", isOn: Binding { document["showDownloadButtons"]?.bool != false } set: { value in
						write(["showDownloadButtons": .bool(value)])
					})
					Toggle("Require a Password", isOn: Binding { hasPassword } set: { on in
						if on { passwordSheet = true } else { confirmRemovePassword = true }
					})
				} footer: {
					if hasPassword { Text("Visitors enter it before they see the resume. Share it only with people you trust.") }
				}
				.disabled(working || draft.isLocked)
			}

			if let failure {
				Section { Label { Text(verbatim: failure) } icon: { Image(systemName: "exclamationmark.triangle") }.foregroundStyle(.red) }
			}

			StatisticsSection(api: api, resumeID: draft.id, isPublic: isPublic)
		}
		.onAppear { slug = savedSlug }
		.onChange(of: savedSlug) { old, new in if slug == old { slug = new } }
		.task(id: slug) { await checkSlug() }
		.sheet(isPresented: $passwordSheet) { PasswordSheet(draft: draft, api: api) }
		.sheet(isPresented: $qr) { if let url { QRCodeSheet(url: url) } }
		.confirmationDialog("Remove the password?", isPresented: $confirmRemovePassword, titleVisibility: .visible) {
			Button("Remove", role: .destructive) {
				run { try await draft.serverWrite { () throws(APIError) in try await api.removePassword(resumeID: draft.id); return nil } }
			}
		} message: {
			Text("Anyone with the link will be able to view your resume.")
		}
		.sensoryFeedback(.success, trigger: copied)
		.task(id: copied) {
			guard copied else { return }
			try? await Task.sleep(for: .seconds(2))
			copied = false
		}
	}

	@ViewBuilder private var addressMessage: some View {
		if !isPublic {
			Text("Turn on the link to choose an address.")
		} else if slug.isEmpty {
			Text("Add an address.").foregroundStyle(.red)
		} else if !wellFormed {
			Text("Use lowercase letters, numbers and single dashes.").foregroundStyle(.red)
		} else if !changed {
			Text("Live at \(host)/\(username ?? "")/\(savedSlug)")
		} else if let check, check.status == "taken" {
			VStack(alignment: .leading, spacing: 4) {
				Text(check.takenBy.map { "You already use this for “\($0)”." } ?? "Another of your resumes uses this address.").foregroundStyle(.red)
				if let suggestion = check.suggestion { Button("Try \(suggestion)") { slug = suggestion } }
			}
		} else if check?.status == "available" {
			Text("Saving \(host)/\(username ?? "")/\(slug)… Copy is available after saving.")
		} else {
			Text("Checking… Copy is available after saving.")
		}
	}

	/// The address as typed, checked after 300 ms; saved as soon as a new one checks out. Until then the current one
	/// keeps working.
	private func checkSlug() async {
		check = nil
		guard isPublic, changed, wellFormed else { return }
		try? await Task.sleep(for: .milliseconds(300))
		guard !Task.isCancelled, let result = try? await api.checkSlug(resumeID: draft.id, slug: slug), !Task.isCancelled else { return }
		check = result
		if result.status == "available" { write(["slug": .string(slug)]) }
	}

	private func write(_ fields: [String: JSONValue]) {
		run { try await draft.serverWrite { () throws(APIError) in try await api.updateSharing(resumeID: draft.id, fields) } }
	}

	private func run(_ action: @escaping () async throws -> Void) {
		working = true
		failure = nil
		Task {
			do { try await action() } catch { failure = APIError(error).message }
			working = false
		}
	}
}

/// "Protect your resume with a password": 6–64 characters, typed twice.
private struct PasswordSheet: View {
	let draft: DraftSession
	let api: DocumentAPI
	@State private var password = ""
	@State private var confirmation = ""
	@State private var failure: String?
	@State private var saving = false
	@Environment(\.dismiss) private var dismiss

	var body: some View {
		NavigationStack {
			Form {
				Section {
					SecureField("Password", text: $password).textContentType(.newPassword)
					SecureField("Confirm Password", text: $confirmation).textContentType(.newPassword)
				} footer: {
					if let failure {
						Text(verbatim: failure).foregroundStyle(.red)
					} else {
						Text("Anyone who opens the public link will need this password.")
					}
				}
			}
			.navigationTitle("Protect With a Password")
			.navigationBarTitleDisplayMode(.inline)
			.toolbar {
				ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
				ToolbarItem(placement: .confirmationAction) { Button("Save", action: save).disabled(saving || password.isEmpty) }
			}
		}
		.presentationDetents([.medium])
	}

	private func save() {
		guard (6...64).contains(password.utf16.count) else { failure = String(localized: "Use 6 to 64 characters."); return }
		guard password == confirmation else { failure = String(localized: "The passwords don't match."); return }
		saving = true
		Task {
			do {
				try await draft.serverWrite { () throws(APIError) in
					try await api.setPassword(resumeID: draft.id, password: password)
					return nil
				}
				dismiss()
			} catch {
				failure = APIError(error).message
			}
			saving = false
		}
	}
}

private struct QRCodeSheet: View {
	let url: URL
	@Environment(\.dismiss) private var dismiss

	var body: some View {
		NavigationStack {
			VStack(spacing: 16) {
				if let image = Self.image(url.absoluteString) {
					Image(uiImage: image)
						.interpolation(.none)
						.resizable()
						.scaledToFit()
						.frame(maxWidth: 240)
						.padding()
						.background(.white, in: .rect(cornerRadius: 12, style: .continuous))
						.accessibilityLabel(Text("QR code for \(url.absoluteString)"))
				}
				Text(verbatim: url.absoluteString).font(.footnote).foregroundStyle(.secondary).textSelection(.enabled)
			}
			.padding()
			.navigationTitle("QR Code")
			.navigationBarTitleDisplayMode(.inline)
			.toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
		}
		.presentationDetents([.medium])
	}

	static func image(_ text: String) -> UIImage? {
		let filter = CIFilter.qrCodeGenerator()
		filter.message = Data(text.utf8)
		filter.correctionLevel = "M"
		guard let output = filter.outputImage, let cg = CIContext().createCGImage(output, from: output.extent) else { return nil }
		return UIImage(cgImage: cg)
	}
}

/// Views and downloads over the last 30 days; only the owner sees these.
private struct StatisticsSection: View {
	let api: DocumentAPI
	let resumeID: String
	let isPublic: Bool
	@State private var daily: [DailyStatistic] = []
	@State private var lastViewed: Date?
	@State private var loaded = false

	var body: some View {
		Section {
			if isPublic {
				ViewThatFits(in: .horizontal) {
					HStack(alignment: .top) { stats }
					VStack(alignment: .leading, spacing: 8) { stats }
				}
				if loaded {
					Chart(daily, id: \.date) { day in
						BarMark(x: .value("Day", day.date), y: .value("Views", day.views))
							.foregroundStyle(.tint)
					}
					.chartXAxis(.hidden)
					.frame(height: 80)
					.accessibilityLabel(Text("Daily views over 30 days, peak \(daily.map(\.views).max() ?? 0)"))
				}
			} else {
				Text("Turn on the public link to count views and downloads. Counts are anonymous.").foregroundStyle(.secondary)
			}
		} header: {
			HStack {
				Text("Views and Downloads")
				Spacer()
				Text("Only you see these").textCase(nil)
			}
		} footer: {
			Text("Download totals can include repeat clicks.")
		}
		.task(id: isPublic) { await load() }
	}

	@ViewBuilder private var stats: some View {
		stat("\(daily.suffix(30).reduce(0) { $0 + $1.views })", "views · 30 days")
		stat("\(daily.suffix(30).reduce(0) { $0 + $1.downloads })", "downloads")
		stat(lastViewed.map { $0.formatted(.relative(presentation: .numeric, unitsStyle: .narrow)) } ?? "—", "since last view")
	}

	private func stat(_ value: String, _ label: LocalizedStringKey) -> some View {
		VStack(alignment: .leading) {
			Text(verbatim: value).font(.title2.weight(.semibold)).monospacedDigit()
			Text(label).font(.caption).foregroundStyle(.secondary)
		}
		.frame(maxWidth: .infinity, alignment: .leading)
		.accessibilityElement(children: .combine)
	}

	private func load() async {
		guard isPublic else { return }
		async let days = try? api.dailyStatistics(resumeID: resumeID)
		async let viewed = try? api.lastViewed(resumeID: resumeID)
		daily = await days ?? []
		lastViewed = await viewed ?? nil
		loaded = true
	}
}
