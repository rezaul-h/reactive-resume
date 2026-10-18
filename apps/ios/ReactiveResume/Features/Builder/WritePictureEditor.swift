import ImageIO
import PhotosUI
import ReactiveResumeKit
import SwiftUI
import UniformTypeIdentifiers

struct WritePictureEditor: View {
	let draft: DraftSession
	var focus: [String] = []
	@Environment(SessionModel.self) private var session
	@State private var photo: PhotosPickerItem?
	@State private var cropData: Data?
	@State private var importing = false
	@State private var uploading = false
	@State private var error: String?
	@State private var confirmRemove = false
	private var field: WriteBinding { WriteBinding(draft: draft, path: ["picture"]) }
	var body: some View {
		Form {
			Section("Picture") {
				WriteTextField(title: "URL", field: field.child("url"), focus: focus == ["picture", "url"])
				Toggle("Hidden from PDF", isOn: field.child("hidden").bool)
				PhotosPicker(selection: $photo, matching: .images) { Label("Choose Photo", systemImage: "photo") }
				Button("Choose Image File", systemImage: "folder") { importing = true }
				if !(field.child("url").value?.string ?? "").isEmpty {
					Button("Crop Current Picture", systemImage: "crop") { loadCurrent() }
					Button("Remove Picture", role: .destructive) { confirmRemove = true }
				}
				if uploading { ProgressView("Uploading picture…") }
				if let error { Label(error, systemImage: "exclamationmark.triangle").font(.footnote).foregroundStyle(.red) }
			}
			Section("Frame") {
				Picker("Fit", selection: field.child("fit").choice(default: "cover")) { Text("Cover (crop overflow)").tag("cover"); Text("Contain (whole picture)").tag("contain") }
				number("Size (pt)", "size", 32...512, fallback: 80)
				number("Aspect Ratio", "aspectRatio", 0.5...2.5, fallback: 1)
				number("Border Radius (pt)", "borderRadius", 0...100)
				LabeledContent("Rotation", value: String(localized: "Not supported by PDF rendering"))
			}
			Section("Border") { number("Border Width (pt)", "borderWidth", 0...Double.greatestFiniteMagnitude); WriteColorField(title: "Border Color", field: field.child("borderColor")) }
			Section("Shadow") { number("Shadow Width (pt)", "shadowWidth", 0...Double.greatestFiniteMagnitude); WriteColorField(title: "Shadow Color", field: field.child("shadowColor")) }
		}
		.disabled(draft.isLocked || uploading)
		.navigationTitle("Picture")
		.onChange(of: photo) { _, item in
			Task {
				do {
					guard let data = try await item?.loadTransferable(type: Data.self) else { return }
					cropData = data; error = nil
				} catch { self.error = String(localized: "Couldn't load this picture. Choose another image.") }
			}
		}
		.fileImporter(isPresented: $importing, allowedContentTypes: [.image]) { result in
			Task {
				do {
					let url = try result.get()
					let data = try await Task.detached {
						let access = url.startAccessingSecurityScopedResource()
						defer { if access { url.stopAccessingSecurityScopedResource() } }
						return try Data(contentsOf: url)
					}.value
					cropData = data; error = nil
				} catch { self.error = String(localized: "Couldn't load this picture. Choose another image.") }
			}
		}
		.sheet(isPresented: Binding(get: { cropData != nil }, set: { if !$0 { cropData = nil } })) {
			if let cropData {
				WritePictureCrop(data: cropData, initialRatio: field.child("aspectRatio").value?.number ?? 1) { data, ratio in upload(data, ratio: ratio) }
			}
		}
		.confirmationDialog("Remove picture from this resume?", isPresented: $confirmRemove, titleVisibility: .visible) {
			Button("Remove Picture", role: .destructive) { field.child("url").set(.string(""), structural: true) }
		} message: { Text("You can restore it with Undo.") }
	}

	private func number(_ title: String, _ key: String, _ range: ClosedRange<Double>, fallback: Double = 0) -> some View {
		WriteNumberField(title: title, field: field.child(key), range: range, fallback: fallback)
	}

	private func loadCurrent() {
		guard let api = session.drafts?.api, let source = field.child("url").value?.string else { return }
		Task {
			do {
				var path = source
				if path.hasPrefix("/uploads/") { path = "/api" + path }
				guard let url = URL(string: path, relativeTo: URL(string: api.origin))?.absoluteURL else { throw APIError.invalidResponse }
				cropData = try await api.download(url)
			} catch { self.error = String(localized: "Couldn't download this picture. Try again when online.") }
		}
	}
	private func upload(_ data: Data, ratio: Double) {
		guard let api = session.drafts?.api else { return }
		cropData = nil; uploading = true; error = nil
		let before = field.child("url").value
		Task {
			do {
				let url = try await api.uploadPicture(data)
				// An undo or server refresh during upload must not be overwritten.
				guard field.child("url").value == before else { uploading = false; return }
				draft.update(newStep: true) { data in
					data[path: ["picture", "url"]] = .string(url)
					data[path: ["picture", "aspectRatio"]] = .number(ratio)
				}
			} catch { self.error = String(localized: "Couldn't upload this picture. Check your connection and choose it again.") }
			uploading = false
		}
	}
}

/// Stock Form controls choose a pixel crop; ImageIO performs orientation, crop and encoding off-main.
private struct WritePictureCrop: View {
	let data: Data
	let initialRatio: Double
	let upload: (Data, Double) -> Void
	@State private var ratio = 1.0
	@State private var zoom = 1.0
	@State private var horizontal = 0.5
	@State private var vertical = 0.5
	@State private var preview: Data?
	@State private var previewParameters: [Double]?
	@State private var failed = false
	@Environment(\.dismiss) private var dismiss
	private var parameters: [Double] { [ratio, zoom, horizontal, vertical] }
	var body: some View {
		NavigationStack {
			Form {
				Section {
					if let preview, let image = UIImage(data: preview) { Image(uiImage: image).resizable().scaledToFit().accessibilityLabel("Cropped picture preview") }
					else { ProgressView("Preparing picture…") }
				}
				Section("Crop") {
					Slider(value: $ratio, in: 0.5...2.5) { Text("Aspect Ratio") }
					LabeledContent("Aspect Ratio", value: ratio.formatted(.number.precision(.fractionLength(1))))
					Slider(value: $zoom, in: 1...4) { Text("Zoom") }
					Slider(value: $horizontal, in: 0...1) { Text("Horizontal Position") }
					Slider(value: $vertical, in: 0...1) { Text("Vertical Position") }
				}
				if failed { Label("Couldn't prepare this picture. Choose another image.", systemImage: "exclamationmark.triangle") }
			}
			.navigationTitle("Crop Picture")
			.toolbar {
				ToolbarItem(placement: .cancellationAction) { Button("Cancel", role: .cancel) { dismiss() } }
				ToolbarItem(placement: .confirmationAction) { Button("Upload") { if let preview { upload(preview, ratio) } }.disabled(preview == nil || failed || previewParameters != parameters) }
			}
		}
		.onAppear { ratio = initialRatio }
		.task(id: parameters) {
			let parameters = parameters
			do {
				let output = try await Task.detached(priority: .userInitiated) { try Self.crop(data, parameters: parameters) }.value
				guard !Task.isCancelled else { return }
				preview = output; previewParameters = parameters; failed = false
			} catch { if !Task.isCancelled { failed = true } }
		}
	}
	private nonisolated static func crop(_ data: Data, parameters: [Double]) throws -> Data {
		guard let source = CGImageSourceCreateWithData(data as CFData, nil), let image = CGImageSourceCreateThumbnailAtIndex(source, 0, [kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceCreateThumbnailWithTransform: true, kCGImageSourceThumbnailMaxPixelSize: 2048] as CFDictionary) else { throw APIError.invalidResponse }
		let ratio = parameters[0], zoom = parameters[1]
		let width = min(Double(image.width), Double(image.height) * ratio) / zoom
		let height = width / ratio
		let rect = CGRect(x: (Double(image.width) - width) * parameters[2], y: (Double(image.height) - height) * parameters[3], width: width, height: height).integral
		guard let cropped = image.cropping(to: rect) else { throw APIError.invalidResponse }
		let output = NSMutableData()
		guard let destination = CGImageDestinationCreateWithData(output, UTType.jpeg.identifier as CFString, 1, nil) else { throw APIError.invalidResponse }
		CGImageDestinationAddImage(destination, cropped, [kCGImageDestinationLossyCompressionQuality: 0.9] as CFDictionary)
		guard CGImageDestinationFinalize(destination), output.length <= 10 * 1024 * 1024 else { throw APIError.invalidResponse }
		return output as Data
	}
}

private struct WriteNumberField: View {
	let title: String
	let field: WriteBinding
	let range: ClosedRange<Double>
	let fallback: Double
	@State private var text = ""
	@State private var invalid = false
	@FocusState private var focused: Bool
	var body: some View {
		VStack(alignment: .leading) {
			LabeledContent(LocalizedStringKey(title)) {
				TextField(LocalizedStringKey(title), text: $text)
					.multilineTextAlignment(.trailing).keyboardType(.decimalPad).focused($focused)
			}
			if invalid { Label("Enter a number within the allowed range. The last valid value is kept.", systemImage: "exclamationmark.circle").font(.caption).foregroundStyle(.red) }
		}
		.onChange(of: field.value, initial: true) { _, value in
			if !focused { text = (value?.number ?? fallback).formatted(.number.precision(.significantDigits(1...15))) }
		}
		.onChange(of: text) { _, value in
			guard focused else { return }
			guard let number = try? Double(value, format: .number), number.isFinite, range.contains(number) else { invalid = true; return }
			invalid = false
			field.set(.number(number))
		}
	}
}
