import Foundation
import Observation
import os

/// The live preview's render queue, as the web's: edits wait 250 ms, one render runs at a time, a newer edit replaces
/// the one waiting, and the last pages stay up until the next render is ready.
@MainActor @Observable
public final class PreviewModel {
	/// The latest finished render.
	public private(set) var pdf: Data?
	public private(set) var pageMap: ResumePageMap?
	/// Bumped per finished render, so the viewer knows to swap pages.
	public private(set) var revision = 0
	public private(set) var isRendering = false
	/// Characters no font could draw in the latest render.
	public private(set) var lostCharacters: [String]?
	/// The latest render's failure (fonts that couldn't be loaded offline, a core error); the old pages stay.
	public private(set) var failure: String?
	/// Render durations, newest last (timing report).
	public private(set) var durations: [Duration] = []

	@ObservationIgnored private let renderer: DocumentRenderer
	@ObservationIgnored private var waiting: RenderSource?
	@ObservationIgnored private var rendered: RenderSource?
	@ObservationIgnored private var debounce: Task<Void, Never>?
	@ObservationIgnored private var running = false

	static let log = Logger(subsystem: "me.rxresu", category: "preview")
	public static let delay: Duration = .milliseconds(250)

	public init(renderer: DocumentRenderer) {
		self.renderer = renderer
	}

	/// Asks for a render of `source` after the debounce (at once for the first render).
	public func request(_ source: RenderSource) {
		waiting = source
		debounce?.cancel()
		if pdf == nil, !running {
			Task { await pump() }
			return
		}
		debounce = Task { [weak self] in
			try? await Task.sleep(for: Self.delay)
			guard !Task.isCancelled else { return }
			await self?.pump()
		}
	}

	private func pump() async {
		guard !running else { return }
		running = true
		isRendering = true
		defer {
			running = false
			isRendering = false
		}
		while let next = waiting {
			waiting = nil
			if next == rendered, failure == nil { continue }
			let clock = ContinuousClock()
			let start = clock.now
			do {
				let result = try await renderer.render(next)
				let duration = clock.now - start
				durations.append(duration)
				Self.log.notice("render \(duration.milliseconds, privacy: .public) ms")
				rendered = next
				pdf = result.pdf
				pageMap = result.pageMap
				lostCharacters = result.lostCharacters
				failure = nil
				revision += 1
			} catch {
				failure = Self.message(error)
			}
		}
	}

	private static func message(_ error: any Error) -> String {
		if case NativeCoreError.failed(let message) = error {
			return message.split(separator: "\n").first.map(String.init) ?? message
		}
		return String(describing: error)
	}
}

extension Duration {
	public var milliseconds: Int {
		Int(components.seconds * 1000 + components.attoseconds / 1_000_000_000_000_000)
	}
}
