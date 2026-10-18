# Reactive Resume for iOS

Native SwiftUI app for iPhone and iPad. iOS 26.0+, Swift 6 language mode with complete strict concurrency, Swift Package Manager only. Packages: Apple's swift-openapi-generator 1.14.1 (build plugin), swift-openapi-runtime 1.13.1, swift-openapi-urlsession 1.3.2, swift-http-types and SwiftSoup 2.14.3.

## Build, run, test

Requires Xcode 26 or later (the iOS 26 SDK), and the native core built once (Rust + cbindgen 0.29.4, see
`packages/native-core/README.md`). `NativeCore.xcframework` is gitignored; without it the package stops with the command
to run. Its simulator library includes arm64 and x86_64; no architecture exclusion is needed.

```sh
# The native core (QuickJS + Forme): packages/native-core/dist/ios/NativeCore.xcframework
pnpm --filter @reactive-resume/native-core build:ios

# Logic tests (host, no simulator)
(cd apps/ios/Packages/ReactiveResumeKit && swift test)

# App build for a simulator (no signing needed). The OpenAPI generator is a build plugin: on the command line pass
# -skipPackagePluginValidation; in Xcode, trust and enable the plugin once when asked.
xcodebuild -project apps/ios/ReactiveResume.xcodeproj -scheme ReactiveResume \
  -destination 'generic/platform=iOS Simulator' -skipPackagePluginValidation CODE_SIGNING_ALLOWED=NO build

# What CI runs (.github/workflows/ios.yml): build app and test bundle without booting a simulator
xcodebuild build build-for-testing -project apps/ios/ReactiveResume.xcodeproj -scheme ReactiveResume \
  -destination 'generic/platform=iOS Simulator' -derivedDataPath apps/ios/build \
  -skipPackagePluginValidation CODE_SIGNING_ALLOWED=NO

# Install and launch on a booted simulator
xcrun simctl install booted <DerivedData>/Build/Products/Debug-iphonesimulator/ReactiveResume.app
xcrun simctl launch booted me.rxresu
```

DEBUG-only launch argument `-frame-monitor` logs frame pacing every 5 s (frames, hitches, longest frame) under
`log show --predicate 'subsystem == "me.rxresu" AND category == "frames"'`; preview render and core start times log
under category `preview`.

DEBUG-only launch argument: `-demo-account` shows the signed-in shell with a fake account and makes no network calls (used for screenshots). It is compiled out of Release builds.

Deep links on the simulator: `xcrun simctl openurl booted me.rxresu://someuser/someslug` (custom scheme) or `https://rxresu.me/someuser/someslug` (Universal Link; Safari offers "Open in Reactive Resume").

Local server without OAuth: DEBUG builds read `RR_DEBUG_SERVER` and `RR_DEBUG_API_KEY` from the environment and sign in with that server API key (`x-api-key`), so data screens can be tested against `pnpm dev`. Pass them through simctl: `SIMCTL_CHILD_RR_DEBUG_SERVER=http://localhost:3000 SIMCTL_CHILD_RR_DEBUG_API_KEY=… xcrun simctl launch booted me.rxresu`. Compiled out of Release builds.

Local dev server: DEBUG builds accept `http://localhost` / `http://127.0.0.1` servers. Sign-in then uses the `me.rxresu:/auth/native-callback` redirect, which the server only registers with `FLAG_ALLOW_UNSAFE_OAUTH_REDIRECT_URI=true`.

Licences (Settings → Licences) shows `ReactiveResume/Features/Settings/AppNotices.md`, the Swift packages linked into the app, and `packages/native-core/THIRD_PARTY_NOTICES.md`, which the project copies into the bundle. After changing Swift packages, run `node tooling/notices/ios.mjs` (needs the xcframework); CI fails when the file is stale.

## Structure

Paths below the Kit package refer to `Sources/ReactiveResumeKit/`.

```
ReactiveResume.xcodeproj    Synchronized folder group: adding a file never edits project.pbxproj.
ReactiveResume/             App target (UI only)
  App/                      Entry point, session model, router, tab shell, keyboard commands
  Features/Auth             Sign-in, server picker
  Features/Documents        Documents library: grid (first pages rendered on the device), search/filters, selection, card menus, Trash, New sheet
  Features/Builder          Write, Page, Design and Check; resume/letter editors, local preview/export, sharing and history
  Features/Applications     Tracker, forms, calendar/insights, CSV/ICS, document attachments and local reminders
  Features/Career           Today, Coach, Knowledge, Offers, schedules and voice practice
  Features/Assistant        Threads, streamed replies, attachments and reviewed document proposals
  Features/Settings         Profile/preferences, provider and web-access settings, account export and API keys;
                            security actions open browser settings
  Features/Public           Public resume text/PDF viewer, report/block actions
  Features/Templates        Template gallery
  Features/ATSChecker       Local PDF ATS checker
  Shared/                   Cached document/thread search, browser helpers, API error messages, frame monitor
  Assets.xcassets           AppIcon (light + dark), AccentColor, AppLogo
  Localizable.xcstrings     String Catalog (54 locales, English source); InfoPlist.xcstrings for app metadata
Packages/ReactiveResumeKit/ Non-UI logic, unit-tested with `swift test`
  Auth/                     OAuth 2.1 + PKCE + DCR, Keychain store, session actor (single-flight refresh)
  Server/                   Server origins, discovery, flags
  DeepLink/                 Link parsing
  HTTP/                     Request helpers and the transport seam
  API/                      Generated OpenAPI client (build plugin; `openapi.json` symlinks apps/server/openapi/app.json,
                            `openapi-generator-config.yaml` lists the operations), auth middleware, `APIError`
  Library/                  Document list model and filters, SwiftData read cache (one store per account), actions, import
  NativeCore/               NativeCore.xcframework binding: `NativeCoreEngine` (preview core plus lazy ATS core, each on its own 16 MB-stack thread),
                            font/picture disk cache, renderer (assets then render), live-preview queue, thumbnails
  Drafts/                   Documents as JSON, per-account SwiftData drafts, save/undo/conflict rules (web draft.ts),
                            replay on reconnect, foreground and background refresh (`me.rxresu.drafts.replay`)
  Applications/             Generated-client wrapper, records, account cache, tracker helpers and file exports
  Letters/                  Cover-letter model helpers
  Check/                    Native-core ATS checks and PDF text extraction
  Design/, Write/           Template/design data and resume editing helpers
  RichText/                 SwiftSoup normalization and native rich-text editor; unsupported markup is read-only
  Public/                   Public API/reflow models and account-scoped local blocking/reporting
  Search/                   Cached search ranking and thread index
```

Identity: bundle ID `me.rxresu`, team `654ASRW868`, associated domains `applinks:rxresu.me` and `webcredentials:rxresu.me`, custom scheme `me.rxresu`.

## Auth

- OAuth 2.1 authorization code + PKCE (S256) in `ASWebAuthenticationSession` (SwiftUI `webAuthenticationSession`), shared browser session.
- Discovery from `/.well-known/oauth-authorization-server`; the server must list `offline_access` and a registration endpoint, and the issuer and every endpoint must be on the chosen origin.
- Dynamic client registration once per origin; `client_id` cached in the Keychain and forgotten on `invalid_client`.
- Redirect `https://rxresu.me/auth/native-callback` for every https server (only the app's associated domain can complete an https callback). `resource=<origin>` on authorize, token and refresh.
- Callback checks: `state`, RFC 9207 `iss`, no repeated or fragment protocol parameters.
- Keychain service `me.rxresu.auth`: `server` (current origin), `client.<origin>`, `account.<origin>` (user id + tokens), `refreshing.<origin>` (marker while a refresh is out; a lost answer expires the session instead of replaying a rotated token).
- Single-flight refresh; a 401 refreshes once and retries, a second 401 ends the session (`expired`).
- Guest: when `allowGuestLogin` is on, "Continue as Guest" opens the same browser sign-in, whose page creates the guest account.

## Design language

Condensed from the coordinator's iOS design note. When it and the HIG disagree, follow the HIG.

- **System first.** Stock SwiftUI controls only; the system draws Liquid Glass for bars, tab bar, sheets, menus and toolbars. Custom glass (`glassEffect`, `.buttonStyle(.glass)`) only for floating builder/preview controls. No WebView screens, no custom chrome, no blur-material fakes.
- **Content is the brand.** No custom fonts. Colors only through the accent (`AccentColor`: `#337344` light, `#6FC082` dark, the web brand moss green, set once with `.tint`) and semantic colors.
- **Type and symbols.** SF Pro text styles only, `.monospacedDigit()` for counts and dates. SF Symbols, hierarchical rendering by default, symbol effects for state changes.
- **Spacing and shape.** System defaults; custom spacing on 4 pt multiples. Continuous corners; document thumbnails 12 pt with a hairline separator stroke.
- **Structure.** Root `TabView`: Documents, Applications, Career, Settings, plus `Tab(role: .search)`; `.tabBarMinimizeBehavior(.onScrollDown)`; `.tabViewStyle(.sidebarAdaptable)` on iPad. Each tab has its own `NavigationStack` with a typed `[Route]` path. Large titles on tab roots, inline below. iPad: `NavigationSplitView` in Documents and Applications; builder with `.inspector`. Sheets with `[.medium, .large]` detents.
- **Motion.** Zoom transitions from cards into the builder and thumbnails into the preview; `matchedGeometryEffect` for in-screen morphs; system springs (`.smooth`, `.snappy`, `.bouncy`). Haptics only: `.success` on save/export, `.selection` on reorder/picker, `.impact(.light)` on drag start. Respect Reduce Motion and Reduce Transparency.
- **States.** Loading: `ProgressView` only for a first load without cache; skeletons with `.redacted`. Empty: `ContentUnavailableView` with symbol, title, description, primary button. Errors: `ContentUnavailableView` + Retry for full-screen failures, inline `Label` for field errors, no alerts for recoverable network errors. Offline: small `wifi.slash` label, cached content stays readable. `.searchable` with scopes, `.refreshable` on server lists.
- **Lists and forms.** Documents: `LazyVGrid` of paper thumbnails (adaptive, min 150 pt) with context menus. Applications: `List` by stage on iPhone, board on iPad, swipe actions. Settings and editors: `Form`, `LabeledContent`, `Toggle`, menu `Picker`, compact `DatePicker`.
- **Accessibility.** Dynamic Type to AX5 (no fixed text heights; switch rows to stacks at accessibility sizes). VoiceOver labels on every icon-only button. Leading/trailing only (RTL). iPad keyboard: ⌘1–⌘4 tabs, ⌘F search, ⌘, settings, ⌘N/⌘S/⌘E/⌘W as features land. Check light and dark.

## Documentation and release verification

- [Native development](../../docs/contributing/native-development.mdx): prerequisites, generic builds, code generation and compatibility.
- [User guide](../../docs/guides/native-apps.mdx) and [self-hosted servers](../../docs/self-hosting/native-apps.mdx).
- [Release handoff](../../docs/contributing/mobile-release-handoff.md): submission gates and store build procedure.

The rebuild is not ready for store submission. Career, assistant, AI consent/reporting and voice recording, transcript review and playback are implemented in source. Microphone access requires permission; camera capture is not implemented. Local application reminders do not use remote push. Signed-device checks, accessibility walkthroughs and release screenshots remain release gates; build success alone does not prove device behavior.
