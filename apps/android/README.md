# Reactive Resume for Android

Native Kotlin + Jetpack Compose application. Package `me.rxresu`, Android 10/API 29 minimum, Android 17/API 37 target. Version 1.1.0 (10).

## Build and run

JDK 17 and Android SDK required. Set `ANDROID_HOME` or an ignored `local.properties` with `sdk.dir`.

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

## Modules

- `:app`: platform activity, Compose theme, feature screens, adaptive shell, Navigation 3 stacks and Custom Tabs.
- `:core`: OAuth discovery/DCR/PKCE, strict callbacks, public link parsing, encrypted DataStore, account sessions, single-flight refresh and same-origin HTTP. Future generated API client, Room and JNI belong here.

Gradle version catalog pins dependencies. AGP 9.4.1 uses built-in Kotlin; Kotlin Compose/serialization plugins 2.4.21, Gradle 9.6.0, Compose BOM 2026.09.00, Material 3 1.5.0-beta01, Navigation 3 1.2.0. Material 3 beta is intentional: newest published release with required Expressive components.

## Design language

Stock Material 3 components, Material Symbols Rounded, system type. `MaterialExpressiveTheme` with `MotionScheme.expressive()`, dynamic colors on Android 12+, generated brand-seed (#2563EB) tonal schemes below. Screens use color roles and theme shapes, 4 dp spacing grid, scrollable text without fixed heights, start/end layout and accessible icon labels.

Documents, Applications, Career, Settings use `NavigationSuiteScaffold`: bottom bar on compact, rail on larger windows. Documents and Applications use list-detail pane scaffolds. Navigation 3 maintains a saved back stack per tab and platform predictive pop. Flexible large app bars collapse using stock scroll behavior. Search, buttons, loading indicators, forms, cards and empty states use stock components. At 150%+ font scale, compact navigation uses icons with full accessibility labels, preserving readable screen text without clamping fonts. Edge-to-edge insets flow through Scaffold. Material motion follows system animator scale.

Ctrl+F opens global search; Ctrl+1–4 changes tabs. Feature work adds builder controls, shared elements, New sheets and keyboard shortcuts as those actions become available.

## Authentication contract

HTTPS servers only. Discovery endpoints and issuer must stay on the selected origin and advertise `offline_access`. DCR uses public native clients, PKCE S256, scopes `openid profile email offline_access api:read api:write api:delete`, and `resource=<selected origin>`.

Every server redirects to **https://rxresu.me/auth/native-callback**, the app-associated host. The web callback's package-specific intent fallback also targets this HTTPS URI. The selected origin is not a dynamically associated domain. State, advertised issuer, query-only response, single-use code, and a ten-minute pending-attempt lifetime are enforced. Browser guest sign-in is offered only when the flags endpoint allows it; guest creation stays in the server browser flow.

DataStore values are AES-256-GCM encrypted using an Android Keystore key, unique IVs and storage-key AAD. Session key is SHA-256 of origin + NUL + user ID. Active-account reference, server, DCR cache and pending verifier are also encrypted; backup is disabled. Refresh is serialized, waiters reuse the winner's token, and a durable spent marker prevents reuse after interrupted rotation. A 401 permits one refresh and retry; a second rejection clears that account. Sign-out forgets locally before best-effort bounded revocation. HTTP redirects are disabled for credential-bearing requests.

App Links for `rxresu.me` are parsed in core; reserved application paths cannot become public resumes. Production association requires the server's assetlinks.json to contain the release signing certificate. Debug certificates are not production association proof.

## Foundation scope

Documents, Applications and Career currently show empty states. Profile, Preferences, licences, New and search results are explicit placeholders. Security/account actions and Donate use Custom Tabs. User identity comes from OAuth userinfo. Full API/data, offline editing, public rendering and settings forms follow in later tasks.

Auth JVM tests exercise RFC PKCE vectors, callback rejection, DCR invalidation/re-registration, concurrent refresh rotation and interrupted-refresh recovery. MockWebServer/TLS are test-only dependencies for the real HTTP auth boundary.

Material Symbols Rounded vector assets come from Google’s `material-design-icons` repository, licensed under Apache 2.0; see `licenses/material-symbols.txt`. Adaptive icon layers reuse this project’s original Android assets.
