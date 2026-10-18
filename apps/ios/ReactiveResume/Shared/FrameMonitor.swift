#if DEBUG
	import os
	import QuartzCore

	/// DEBUG builds with `-frame-monitor`: logs frame pacing every 5 s (frames, hitches over 1.5 frame intervals,
	/// the longest frame), for the builder's typing-while-rendering measurement. Read with
	/// `log show --predicate 'subsystem == "me.rxresu" AND category == "frames"'`.
	@MainActor final class FrameMonitor: NSObject {
		static let shared = FrameMonitor()
		private let log = Logger(subsystem: "me.rxresu", category: "frames")
		private var link: CADisplayLink?
		private var last: CFTimeInterval = 0
		private var windowStart: CFTimeInterval = 0
		private var frames = 0
		private var hitches = 0
		private var longest: CFTimeInterval = 0

		func start() {
			guard link == nil else { return }
			let link = CADisplayLink(target: self, selector: #selector(tick))
			link.add(to: .main, forMode: .common)
			self.link = link
		}

		@objc private func tick(_ link: CADisplayLink) {
			let now = link.timestamp
			let interval = link.targetTimestamp - link.timestamp
			if last > 0 {
				let frame = now - last
				frames += 1
				longest = max(longest, frame)
				if frame > interval * 1.5 { hitches += 1 }
			} else {
				windowStart = now
			}
			last = now
			if now - windowStart >= 5 {
				log.notice("frames \(self.frames, privacy: .public) hitches \(self.hitches, privacy: .public) longest \(Int(self.longest * 1000), privacy: .public) ms")
				frames = 0
				hitches = 0
				longest = 0
				windowStart = now
			}
		}
	}
#endif
