import ReactiveResumeKit
import StoreKit
import SwiftUI

struct CompatibilityRoot<Content: View>: View {
	@Environment(SessionModel.self) private var session
	@Environment(\.scenePhase) private var phase
	@State private var answer: CompatibilityAnswer?
	@State private var picking = false
	@ViewBuilder var content: Content

	@State private var answerOrigin: String?
	private var currentAnswer: CompatibilityAnswer? { answerOrigin == session.server ? answer : nil }

	var body: some View {
		Group {
			if AppCompatibility.blocked(build: AppCompatibility.build, minimum: currentAnswer?.minimum) {
				UpdateGate {
					Task {
						await session.signOut(keepDrafts: true)
						picking = true
					}
				}
				.sheet(isPresented: $picking) {
					VStack(spacing: 0) {
						if currentAnswer?.serverTooOld == true { OldServerNotice() }
						ServerPickerView()
					}
				}
			} else {
				content.safeAreaInset(edge: .top) {
					if currentAnswer?.serverTooOld == true { OldServerNotice() }
				}
			}
		}
		.task(id: session.server) { await refresh() }
		.onChange(of: session.server) { _, _ in picking = false }
		.onChange(of: phase) { _, phase in if phase == .active { Task { await refresh() } } }
		.task {
			for await _ in NotificationCenter.default.notifications(named: .compatibilityChanged) {
				await loadAnswer(origin: session.server)
			}
		}
	}

	private func loadAnswer(origin: String) async {
		let next = await CompatibilityStore.shared.answer(origin: origin)
		guard session.server == origin else { return }
		answer = next
		answerOrigin = origin
	}

	private func refresh() async {
		let origin = session.server
		await loadAnswer(origin: origin)
		await CompatibilityStore.shared.refresh(origin: origin)
		await loadAnswer(origin: origin)
	}
}

private struct OldServerNotice: View {
	var body: some View {
		Label("This server runs an older Reactive Resume. Some features may not work.", systemImage: "exclamationmark.triangle")
			.font(.callout).padding().frame(maxWidth: .infinity).background(.background.secondary)
	}
}

private struct UpdateGate: View {
	let changeServer: () -> Void
	@State private var store = false
	var body: some View {
		ScrollView {
			VStack(spacing: 24) {
				Image(systemName: "arrow.down.app").font(.largeTitle).accessibilityHidden(true)
				Text("Update Reactive Resume").font(.largeTitle.bold()).accessibilityAddTraits(.isHeader)
				Text("Update the app to continue using this server.")
				Button("Update") { store = true }.buttonStyle(.borderedProminent).controlSize(.large)
				Button("Change server", action: changeServer).buttonStyle(.bordered).controlSize(.large)
			}
			.multilineTextAlignment(.center).padding(32).frame(maxWidth: 560).frame(maxWidth: .infinity)
		}
		.sheet(isPresented: $store) { StoreProduct() }
	}
}

private struct StoreProduct: UIViewControllerRepresentable {
	func makeCoordinator() -> Coordinator { Coordinator() }
	func makeUIViewController(context: Context) -> SKStoreProductViewController {
		let controller = SKStoreProductViewController()
		controller.delegate = context.coordinator
		controller.loadProduct(withParameters: [SKStoreProductParameterITunesItemIdentifier: "6823975835"]) { loaded, _ in
			if !loaded {
				Task { @MainActor in
					controller.dismiss(animated: true)
					UIApplication.shared.open(URL(string: "itms-apps://apps.apple.com/app/id6823975835")!)
				}
			}
		}
		return controller
	}
	func updateUIViewController(_ controller: SKStoreProductViewController, context: Context) {}
	final class Coordinator: NSObject, SKStoreProductViewControllerDelegate {
		func productViewControllerDidFinish(_ viewController: SKStoreProductViewController) { viewController.dismiss(animated: true) }
	}
}
