import ReactiveResumeKit
import SwiftUI

/// Open-source licences: the Swift packages linked into the app (`AppNotices.md`, from tooling/notices/ios.mjs) and
/// what the native core bundles (`THIRD_PARTY_NOTICES.md` from packages/native-core: Rust crates and core.js packages).
struct LicencesView: View {
	@State private var notices: (app: [ThirdPartyNotice], engine: [ThirdPartyNotice])?
	@State private var query = ""

	var body: some View {
		Group {
			if let notices {
				List {
					section("App", notices.app)
					section("PDF and Document Engine", notices.engine)
				}
				.searchable(text: $query)
			} else {
				ProgressView()
			}
		}
		.navigationTitle("Licences")
		.navigationBarTitleDisplayMode(.inline)
		.task {
			notices = await Task.detached(priority: .userInitiated) {
				func load(_ name: String) -> [ThirdPartyNotice] {
					guard let url = Bundle.main.url(forResource: name, withExtension: "md"),
						let text = try? String(contentsOf: url, encoding: .utf8) else { return [] }
					return ThirdPartyNotice.parse(text)
				}
				return (load("AppNotices") + ThirdPartyNotice.parse(CSSNamedColors.notice), load("THIRD_PARTY_NOTICES"))
			}.value
		}
	}

	@ViewBuilder private func section(_ title: LocalizedStringKey, _ all: [ThirdPartyNotice]) -> some View {
		let shown = all.filter { query.isEmpty || $0.title.localizedStandardContains(query) }
		if !shown.isEmpty {
			Section(title) {
				ForEach(shown) { notice in
					NavigationLink {
						LicenceDetailView(notice: notice)
					} label: {
						VStack(alignment: .leading) {
							Text(verbatim: notice.title)
							Text(verbatim: notice.licence).font(.footnote).foregroundStyle(.secondary)
						}
					}
				}
			}
		}
	}
}

private struct LicenceDetailView: View {
	let notice: ThirdPartyNotice

	var body: some View {
		ScrollView {
			Text(verbatim: notice.text)
				.font(.footnote.monospaced())
				.textSelection(.enabled)
				.frame(maxWidth: .infinity, alignment: .leading)
				.padding()
		}
		.navigationTitle(Text(verbatim: notice.title))
		.navigationBarTitleDisplayMode(.inline)
	}
}
