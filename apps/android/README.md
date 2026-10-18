# Reactive Resume for Android

Native Kotlin + Jetpack Compose application. Package `me.rxresu`, Android 10/API 29 minimum, Android 17/API 37 target. Version 1.1.0 (10).

## Build and run

Run commands below from `apps/android`. JDK 17, Android SDK platform 37, NDK 28.2, Rust targets and cargo-ndk required; install workspace dependencies from the repository root first. Gradle builds and packages native-core automatically. Set `ANDROID_HOME` or an ignored `local.properties` with `sdk.dir`.

```sh
./gradlew assembleDebug testDebugUnitTest lint
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n me.rxresu/.MainActivity
```

Debug builds alone accept `--ez preview_account true` on the launch intent to show a synthetic account for shell screenshots. No preview account, extra parsing, or fake credentials are compiled into release builds.

```sh
adb shell am start -n me.rxresu/.MainActivity --ez preview_account true
adb shell am start -a android.intent.action.VIEW -d 'https://rxresu.me/someuser/someslug' me.rxresu
```

Release signing reads `RR_STORE_FILE`, `RR_STORE_PASSWORD`, `RR_KEY_ALIAS`, and `RR_KEY_PASSWORD` from Gradle properties or environment variables. Keep signing material outside this repository. An unconfigured release build is unsigned.

## Store releases

The manually dispatched **Android Release** workflow uses Gradle Play Publisher (Triple-T, `com.github.triplet.play` **4.1.1**) on `:app` to build and upload a signed AAB with `:app:publishReleaseBundle`. It creates an **internal-track draft**; review and roll out through Play Console. The protected `android-release` environment supplies the existing signing secrets and `PLAY_SERVICE_ACCOUNT_JSON`. The workflow writes the JSON only to runner temporary storage, passes its path through `RR_PLAY_CREDENTIALS_FILE`, and deletes both credential files on exit and in an `always()` step. Build number stays **100 + workflow run number**; dispatch a new run after a successful upload. The workflow retains the signed AAB as an Actions artifact for 7 days.

Ordinary `assembleDebug`, unit tests, lint and unsigned `bundleRelease` do not need Play credentials or call Play. Only explicit publishing tasks use the credentials file. No Play listing/metadata is managed by this build. GPP is build-only and does not ship in the app or its AboutLibraries notices. See the [release handoff](../../docs/contributing/mobile-release-handoff.md#releasing-a-new-version) for setup and owner gates.

## Modules

- `:app`: platform activity, Compose theme, feature screens, adaptive shell, Navigation 3 stacks and Custom Tabs.
- `:core`: OAuth discovery/DCR/PKCE, strict callbacks, public link parsing, encrypted DataStore, account sessions, single-flight refresh and same-origin HTTP. Build-generated OpenAPI client, typed API errors, account-scoped Room documents cache and repositories. JNI/native-core binding, local rendering and assets, draft replay and conflict handling also live here.

Gradle version catalog pins dependencies. AGP 9.4.1 uses built-in Kotlin; Kotlin Compose/serialization plugins 2.4.21, Gradle 9.6.0, Compose BOM 2026.09.00, Material 3 1.5.0-beta01, Navigation 3 1.2.0. Material 3 beta is intentional: newest published release with required Expressive components.

## Design language

Stock Material 3 components, Material Symbols Rounded, system type. `MaterialExpressiveTheme` with `MotionScheme.expressive()`, dynamic colors on Android 12+, generated brand-seed (#337344) tonal schemes below. Screens use color roles and theme shapes, 4 dp spacing grid, scrollable text without fixed heights, start/end layout and accessible icon labels.

Documents, Applications, Career, Settings use `NavigationSuiteScaffold`: bottom bar on compact, rail on larger windows. Documents and Applications use list-detail pane scaffolds. Navigation 3 maintains a saved back stack per tab and platform predictive pop. Flexible large app bars collapse using stock scroll behavior. Search, buttons, loading indicators, forms, cards and empty states use stock components. At 150%+ font scale, compact navigation uses icons with full accessibility labels, preserving readable screen text without clamping fonts. Edge-to-edge insets flow through Scaffold. Material motion follows system animator scale.

Ctrl+F opens global cached document search; Ctrl+1–4 changes tabs; Ctrl+N opens New. Esc closes sheets, selection or the current route. Document cards share their paper bounds with the builder.

## Authentication contract

HTTPS servers only. Discovery endpoints and issuer must stay on the selected origin and advertise `offline_access`. DCR uses public native clients, PKCE S256, scopes `openid profile email offline_access api:read api:write api:delete`, and `resource=<selected origin>`.

Every server redirects to **https://rxresu.me/auth/native-callback**, the app-associated host. The web callback's package-specific intent fallback also targets this HTTPS URI. The selected origin is not a dynamically associated domain. State, advertised issuer, query-only response, single-use code, and a ten-minute pending-attempt lifetime are enforced. Browser guest sign-in is offered only when the flags endpoint allows it; guest creation stays in the server browser flow.

DataStore values are AES-256-GCM encrypted using an Android Keystore key, unique IVs and storage-key AAD. Session key is SHA-256 of origin + NUL + user ID. Active-account reference, server, DCR cache and pending verifier are also encrypted; backup is disabled. Refresh is serialized, waiters reuse the winner's token, and a durable spent marker prevents reuse after interrupted rotation. A 401 permits one refresh and retry; a second rejection clears that account. Sign-out forgets locally before best-effort bounded revocation. HTTP redirects are disabled for credential-bearing requests.

App Links for `rxresu.me` are parsed in core; reserved application paths cannot become public resumes. Production association requires the server's assetlinks.json to contain the release signing certificate. Debug certificates are not production association proof.

## Structure

```text
app/src/main/kotlin/me/rxresu/
  navigation/               Adaptive shell, Navigation 3 routes, hard update gate
  feature/auth/             Browser sign-in and server picker
  feature/documents/        Cached library, trash, selection/actions and import
  feature/builder/          Resume/letter Write, Page, Design, Check, sharing, history and exports
  feature/applications/     Tracker, forms, calendar/insights, files, local reminders
    ai/                     Application workspaces and AI tools
  feature/assistant/        Threads, stream UI, proposals, writing improvement
  feature/career/           Today, Coach, Knowledge, Offers and schedules
  feature/settings/         Profile/preferences, providers, web access, account export, API keys
  feature/safety/           Per-operation consent, reports, blocked authors
  feature/public/           Shared-resume viewer and safety actions
  feature/search/           Cached document/thread search
  feature/templates/        Template gallery
  feature/ats/              Local PDF ATS checker
  ui/theme/                 Stock Material 3 Expressive theme and colors
core/src/main/kotlin/me/rxresu/core/
  *.kt                      Auth/transport, account caches, drafts, renderer, domain data helpers
  nativecore/               JNI binding; engine calls serialized off main thread
  applications/             Tracker repository, snapshots and file helpers
  agent/                    Agent repository and nested SSE decoding
  safety/                   AI consent transport gate, content reports and local blocking
  settings/                 Generated-client settings repository
  richtext/                 HTML normalization (unsupported markup stays read-only)
  search/                   Cached search ranking and thread index
```

## Current scope

Native documents, resume/letter builders, previews/exports, applications, Career, assistant, settings and public viewing are implemented in this checkout. Voice recording, transcript review and playback are implemented in source; recording requests microphone permission. Camera capture is not implemented. Profile pictures use the system picker. Reminders are local notifications, not remote push. The rebuild is not ready for store submission; signed-device checks, accessibility walkthroughs and release screenshots remain release gates.

Auth JVM tests exercise RFC PKCE vectors, callback rejection, DCR invalidation/re-registration, concurrent refresh rotation and interrupted-refresh recovery. MockWebServer/TLS are test-only dependencies for the real HTTP auth boundary.

Material Symbols Rounded vector assets come from Google’s `material-design-icons` repository, licensed under Apache 2.0; see `licenses/material-symbols.txt`. Settings → Open source licences lists the Gradle dependencies (collected at build time by the AboutLibraries plugin; extra entries such as Material Symbols live in `aboutlibraries/libraries`) and the native core's `THIRD_PARTY_NOTICES.md`, which `:core` packages as an asset. Adaptive icon layers reuse this project’s original Android assets.

## Documents and local development

`:core:openApiGenerate` runs OpenAPI Generator **7.26.0** against `apps/server/openapi/app.json` with the companion `kotlin.json` settings. Generated Kotlin lives under `core/build/generated/openapi`; do not commit it. The authenticated OkHttp stack binds each client to one sign-in and origin, attaches bearer credentials, refreshes once only for `UNAUTHORIZED`, and expires the session on a rejected retry. Password-related 401 errors pass through unchanged.

Documents opens its account database from `noBackupFilesDir`, displays the persisted snapshot, then refreshes live and trashed lists atomically. Pull to refresh retries. Sign-out/session rejection deletes that account database, including SQLite sidecars. Document editing uses account-scoped local drafts with replay on reconnect, foreground and scheduled work. Conflicts pause saves until the user chooses a resolution; other server mutations still need a connection.

Documents includes grid/list, title/tag/application search, all-tag and public filters, sort, contextual multi-selection, item actions, Trash, and New/import sheets. PDF and Word import needs a tested AI connection and explicit consent. JSON uses server validation without AI. Preview and PDF export render locally; offline rendering needs cached fonts and images. Ctrl+N opens New; Ctrl+F opens global cached document search; Esc closes the active sheet/selection or route.

Debug builds alone expose **Local test sign-in (debug)** beneath the server picker. Use a disposable local account and an API key; it enters the same repository/OkHttp stack. Cleartext is allowed only to `localhost`, `127.0.0.1` and emulator host `10.0.2.2`. If the host alias is unavailable, run `adb -s <serial> reverse tcp:3000 tcp:3000` and sign in to `http://localhost:3000`. Release source sets omit the form and sign-in implementation, and release networking forbids cleartext.

Temporary Android generator workarounds (remove after the shared projection/settings fix): application activity `anyOf` maps to `JsonObject`, arbitrary `AnyType` values map to `JsonElement`, and imported letter JSON retains its numeric format version as `JsonObject`. Outer application and import request envelopes stay generated and typed. Server validation remains authoritative.

## Documentation

- [Native development](../../docs/contributing/native-development.mdx): shared engine, build commands, API generation and compatibility.
- [User guide](../../docs/guides/native-apps.mdx) and [self-hosted servers](../../docs/self-hosting/native-apps.mdx).
- [Release handoff](../../docs/contributing/mobile-release-handoff.md): submission gates and store build procedure.
