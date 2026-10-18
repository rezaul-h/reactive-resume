import SwiftUI
import UIKit

/// Keep segmented choices readable at accessibility text sizes without constraining Dynamic Type.
private struct AccessiblePickerStyle: ViewModifier {
	@Environment(\.dynamicTypeSize) private var typeSize

	func body(content: Content) -> some View {
		if typeSize.isAccessibilitySize {
			content.pickerStyle(.menu)
		} else {
			content.pickerStyle(.segmented)
		}
	}
}

extension View {
	func accessiblePickerStyle() -> some View { modifier(AccessiblePickerStyle()) }

	/// Announce discrete status changes, never every token or timer tick.
	func announceChanges(_ message: String) -> some View {
		onChange(of: message) { _, value in
			guard !value.isEmpty else { return }
			UIAccessibility.post(notification: .announcement, argument: value)
		}
	}
}
