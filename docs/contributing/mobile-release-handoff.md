# Mobile release handoff

Last updated: **2026-10-18**. **Not ready for store submission.** The Expo / React Native app was removed. The apps are being rebuilt natively: SwiftUI in `apps/ios` and Kotlin + Jetpack Compose in `apps/android`, with the shared offline PDF engine in `packages/native-core`. Store records, identifiers, server configuration and safety operations below carry over unchanged.

This is the operational handoff. See [mobile-store-review.md](./mobile-store-review.md) for policy sources, verification history, report-queue SQL and issue triage. The old store metadata source (`apps/mobile/store/`) is in Git history at `b242aadcf`.

## Finish these gates before submission

- [ ] Build signed native binaries from `apps/ios` and `apps/android` (see [Releasing a new version](#releasing-a-new-version)). The earlier Expo uploads (iOS build 4, Android version code 5) are superseded; the new builds must use higher build numbers.
- [ ] Owner merges and deploys matching server/web changes to the Frankfurt Docker Swarm installation. Publish the privacy policy and acceptable-use terms on the documentation site too.
- [ ] Configure production association and Apple sign-in environment below. Verify actual association JSON, browser-to-native callbacks, clean Apple/GitHub login and reviewer sign-in after deployment.
- [ ] Configure testers, distribute through TestFlight and Play internal testing, and install both from the stores.
- [ ] Complete the signed-device matrix below. Record device/OS, build, result and any remaining failure. A successful upload or simulator run does not close this gate.
- [ ] Capture release-build screenshots of the new native UI for every supported device slot and requested locale. Review translations with native-language readers, especially RTL and script shaping.
- [ ] Test real AI/provider behavior with fictional data and adversarial prompts. Verify disclosure/decline, output reporting, moderation receipt and chosen providers' retention/data-use practices. Keep reviewer AI access usable without personal API keys.
- [ ] Inspect the final iOS archive privacy report and both apps’ bundled licence notices; see [Privacy archive check](#privacy-archive-check) and [Licences review](#licences-review).
- [ ] Recheck Apple/Google declarations against the deployed behavior, selected providers and final screenshots. Retest private reviewer credentials immediately before submitting.
- [ ] Resolve console validation errors and pre-launch/device failures. Only then send for review.

## Already prepared

| Area                 | Recorded state                                                                                                                                                                                                       |
| -------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Safety/account flows | Per-operation AI consent at transport boundary; private AI/public-resume reports; local shared-author blocking; direct browser account-deletion confirmation; bounded Apple token-revocation attempt                 |
| Branding             | Icon/splash artwork and PWA icons; iOS Donate row hidden as a conservative first-release choice                                                                                                                      |
| Localization         | Titles/descriptions saved and reread in both stores for English, Spanish, French, German, Brazilian Portuguese, Simplified Chinese, Japanese, Korean, Hindi, Arabic, and Indonesian                                  |
| Artwork              | Play icon and all 11 localized feature graphics saved; full reload confirmed distinct persisted graphics. No phone/tablet screenshot panels uploaded                                                                 |
| Apple forms          | Privacy responses published, Content Rights saved with owner affirmation, age 13+ override, free price, 175 regions on manual release; private reviewer credentials saved per owner                                  |
| Google forms         | Sign-in access, no ads, category/support details, target ages 13–15/16–17/18+, IARC, Advertising ID No, and Data safety saved. App content page reported no outstanding declarations; changes still await submission |
| Reviewer account     | Owner created account; browser login succeeded; fictional resume, cover letter, and saved job application seeded. Owner confirms credentials saved privately in both stores                                          |

Brand is **Reactive Resume**, `rxresume`, or `reactive-resume`. The official domain `rxresu.me`, scheme/package `me.rxresu`, and registered Apple Services ID are existing technical identifiers; do not rename them casually.

## Production deployment and quirks

Owner controls merge/deployment. Backend runs on a VPS in Frankfurt, Germany, using Docker Swarm. Do not infer deployment from a Git push or a successful image build.

### Image publishing is not automatic Swarm deployment

The checked-in `.github/workflows/docker-build.yml` currently behaves as follows:

- Push to `main`: builds native AMD64/ARM64 images and publishes SHA/nightly aliases; **does not run the SSH redeploy step**.
- Manual dispatch with `release=false`: builds a canary/SHA image; no production deployment.
- Stable release tag or dispatch with `release=true`: promotes an existing full-SHA image; stable release mode can run SSH redeploy and cache purge when their secrets are configured.
- SSH requires `SSH_KEY`, `SSH_HOST`, and `SSH_USER`; cache purge requires its Cloudflare secrets. Missing integration secrets cause those integrations to be skipped.
- Current SSH command runs `cd docker` then `./manage_stack.sh up reactive_resume`. Verify the actual VPS script pulls the intended image and updates every replica.
- GHCR is primary; Docker Hub is a best-effort mirror. A successful workflow may still have failed mirror steps. Confirm the registry/tag/digest consumed by Swarm.

Before invoking a promotion, follow [container publishing](../agents/container-publishing.md). Pushing this feature branch alone does not build or deploy the production Docker image. Do not assume an unrelated external pull trigger follows the same rules; verify its actual execution and the running image digest.

### No over-the-air updates

Every app change ships as a new store build. Old binaries stay installed for weeks, so keep API changes backward compatible and deploy the backend before releasing app builds that depend on it.

### Database and web release

- Include migration `migrations/20261017135047_clammy_the_enforcers/` for `ai_content_report`; normal server startup applies migrations. Back up production before deployment and inspect migration logs. Do not reset the database or delete volumes.
- Deploy server and web together. New app calls need the new backend; the direct account-deletion query parameter needs the new web code. During a rolling update, old replicas can still serve old behavior; verify after rollout completes.
- Keep `APP_URL=https://rxresu.me`. Preserve existing `AUTH_SECRET` and `ENCRYPTION_SECRET`; rotating these casually can invalidate sessions or make saved provider credentials unreadable.
- Swarm service environment/secrets must be updated separately from pulling a new image. The application expects actual environment values, not an assumed `*_FILE` convention.
- Documentation hosting may have an independent deployment. Source changes to `docs/legal/privacy-policy.mdx` and `docs/legal/terms-of-service.mdx` are not proof that public policies changed.
- PWA icon changes need the web deployment and browser/service-worker cache refresh. An installed PWA may retain old artwork until refreshed or reinstalled.

### Required mobile environment

```dotenv
MOBILE_IOS_APP_IDS=654ASRW868.me.rxresu
MOBILE_ANDROID_PACKAGES=me.rxresu
MOBILE_ANDROID_CERT_SHA256=3E:8A:8B:56:BB:3D:B6:55:C6:04:F3:85:99:A8:4B:B0:4F:B7:E1:72:60:0A:95:8C:41:CD:59:D7:04:82:25:81
APPLE_CLIENT_ID=me.rxresu.web
APPLE_CLIENT_SECRET=<supply protected deployment value; never commit it>
```

The Android fingerprint was read from **Play App Signing → Digital Asset Links JSON**, not the upload certificate. Never use the local inspection APK's debug certificate in production. If Play rotates signing keys, update the supported fingerprint list from Play Console and retest links on affected Android versions.

Apple setup is registered for domain `rxresu.me` and callback `https://rxresu.me/api/auth/callback/apple`, associated with primary app `654ASRW868.me.rxresu`. Associated Domains and Sign in with Apple capabilities were enabled. These settings do not replace the runtime client ID/secret.

Protected Apple deployment values are local at `/Users/amruth/.config/rxresu/apple-sign-in.env`, mode 600; the authentication `.p8` key is outside the repository. **Client-secret JWT expires 2027-04-15T15:13:47Z; rotate before expiry.** Upload/signing API keys and the Sign in with Apple authentication key have different purposes. Do not copy any private key, JWT, reviewer password, or service-account JSON into this branch, logs, screenshots, or issue comments.

### Post-deploy acceptance

- [ ] `/api/health` reports healthy and the running image matches the intended commit/digest.
- [ ] `/.well-known/apple-app-site-association` returns valid JSON with the expected team/app association.
- [ ] `/.well-known/assetlinks.json` returns valid JSON containing package and Play signing fingerprint above. At the last live check on 2026-10-17, **both association URLs returned plain `OK`**, so HTTP 200 alone is insufficient.
- [ ] A fresh store-installed app completes browser login and opens `/auth/native-callback` in the app; test cancellation and an expired session too.
- [ ] Repeat Android browser login with **Open supported links** disabled. The callback page targets package `me.rxresu` through an Android intent while retaining the registered HTTPS callback and its OAuth query. If the browser blocks automatic opening, **Try opening the app again** must finish the handoff with a tap. This web fallback also supports existing store binaries; native sign-in still validates state, issuer and PKCE.
- [ ] Private reports persist in production and are visible to the authorized operator. Verify export includes the account's reports.
- [ ] Test erasure with a separately created disposable account, including attachments/provider tokens and report cascade. Keep the primary reviewer account available.
- [ ] Public support/privacy/deletion URLs show the final instructions, retention details, contact information, and shared-content policy.

## Releasing a new version

1. Deploy the matching backend first. Do not raise either server minimum build until the required binaries are live and downloadable in their respective stores.
2. Set marketing versions in their single sources: iOS `apps/ios/Version.xcconfig` (`MARKETING_VERSION`), Android `apps/android/app/build.gradle.kts` (`versionName`). Debug and Release share these values. Local builds default to build 10, above the superseded iOS 4 / Android 5 uploads. iOS needs a new marketing version after a version is released.
3. Create GitHub environments `ios-release` and `android-release`. Restrict allowed branches to the reviewed release branch and configure required reviewers. Add these environment secrets; never put their values in source, workflow inputs or logs:

   | Environment       | Secret                      | Value/purpose                                                    |
   | ----------------- | --------------------------- | ---------------------------------------------------------------- |
   | `ios-release`     | `ASC_KEY_ID`                | App Store Connect **team API key** ID                            |
   | `ios-release`     | `ASC_ISSUER_ID`             | Team API issuer UUID                                             |
   | `ios-release`     | `ASC_PRIVATE_KEY`           | Complete PEM `.p8` contents, with real newlines                  |
   | `android-release` | `ANDROID_KEYSTORE_BASE64`   | Base64 of existing Play **upload** keystore, not app-signing key |
   | `android-release` | `ANDROID_STORE_PASSWORD`    | Upload keystore password                                         |
   | `android-release` | `ANDROID_KEY_ALIAS`         | Upload key alias                                                 |
   | `android-release` | `ANDROID_KEY_PASSWORD`      | Upload key password                                              |
   | `android-release` | `PLAY_SERVICE_ACCOUNT_JSON` | Complete service-account JSON authorized for this Play app       |

   Apple: enable App Store Connect API access; grant the key App Manager access to app `6823975835`, and cloud-managed certificate/provisioning access for Team `654ASRW868`. Keep the existing App ID/capabilities. This key is separate from the web Sign in with Apple key. Google: enable Android Publisher API and grant the service account access to `me.rxresu` with testing-track release permissions. The app/store record and initial console setup must already exist. Confirm the upload certificate matches Play Console.

4. In Actions, select **iOS Release** (`ios-release.yml`) or **Android Release** (`android-release.yml`), choose the reviewed branch/ref, then **Run workflow**. These workflows run only through manual dispatch, never PRs. They fail before building when a required secret is absent. Both build native-core from source.
   - iOS: archives Release for generic iOS, then `xcodebuild -exportArchive` uses `apps/ios/ExportOptions.plist` (`app-store-connect`, destination `upload`) with API-key automatic signing and cloud-managed certificates. This uploads to App Store Connect/TestFlight; no fastlane or local signing credentials required.
   - Android: uses Gradle Play Publisher (Triple-T, `com.github.triplet.play` 4.1.1, pinned in the Android version catalog) to build and upload a signed AAB with `:app:publishReleaseBundle` using existing `RR_STORE_*` / `RR_KEY_*` Gradle inputs, supplied as `ORG_GRADLE_PROJECT_*` environment properties. GPP creates an **internal-track draft**. No listing/metadata is managed. Normal builds, tests and lint need no Play credentials. Open Play Console to review and roll it out to internal testers.
   - Signing files and the Play service-account JSON exist only in runner temporary storage (`RR_PLAY_CREDENTIALS_FILE` supplies the JSON path to GPP) and are deleted on exit and in an `always()` cleanup step. No store binaries are attached to GitHub Releases. The Android workflow retains its signed AAB as an Actions artifact for 7 days after a successful upload; iOS does not upload an Actions artifact.
5. Each platform workflow sets its build number to **100 + `github.run_number`**, overriding iOS `CURRENT_PROJECT_VERSION` or Android `-PRR_BUILD_NUMBER`. Xcode automatic version management is disabled during export so the uploaded number stays identical to the archive. Workflow concurrency serializes uploads per platform. **Use a new dispatch after any successful upload, not “Re-run jobs”** (a rerun keeps the same number). Never rename/recreate the workflows or upload manually with a competing number without first increasing the offset above every uploaded number. Run numbers are independent between platforms; they need not match.
6. **App Store Connect:** wait for processing, inspect validation/privacy warnings, distribute through TestFlight, create the app version, attach the build and write “What's New”. **Play Console:** inspect the internal draft and roll out to testers. Upload success is not installation or production approval.
7. Run the [signed-device test matrix](#signed-device-test-matrix) on store-installed builds. Only after acceptance submit for App Review / promote Play to production, with a staged rollout where appropriate. Raise the server minimum only after each required build is available to its users; see [Raising the native minimum build](#raising-the-native-minimum-build).

### Licences review

Before archiving, regenerate engine and SwiftPM notices following [native development](./native-development.mdx#licences-localization-and-accessibility). Native Core and iOS CI check their generated notices for drift; Android collects dependencies through AboutLibraries during its build. This covers bundled Rust, HarfBuzz and JavaScript dependencies as well as native app libraries.

In each final store-installed build, open **Settings → Licences** (iOS) or **Settings → Open source licences** (Android). Read both the app and PDF/document-engine sections, including pdf.js and bundled helper notices. Missing or empty resources are release failures even if a source notice file exists. The owner must check the packaged resources and licence obligations after dependency changes.

### Privacy archive check

`apps/ios/ReactiveResume/PrivacyInfo.xcprivacy` joins the app target through its synchronized folder group. It declares no tracking, account-linked account information and user-submitted content for app functionality. No analytics/crash diagnostic collection is enabled in the app. UserDefaults uses `CA92.1` for app-private preferences; file timestamps use `C617.1` for the app-private asset-cache eviction order. Native-core uses Rust `Instant` (Darwin monotonic clock) to measure local Forme/HarfBuzz execution intervals, covered by system boot time reason `35F9.1`; these intervals are not uploaded as diagnostics. The source audit found no disk-space API use; do not add speculative reasons. Re-audit when native code or SDKs change.

Inspect the final archive's privacy report and dependency resources before submission. The pinned SPM checkouts currently contain no upstream privacy manifests; the runtime Swift-source audit found no required-reason API calls there. NativeCore timing is covered by the app manifest above. Recheck this inventory on dependency updates: third-party manifests, where supplied, must appear in their resource bundles, and the app manifest does not replace SDK obligations. Store privacy labels/Data safety answers remain separate owner declarations and must match actual deployed server/provider behavior.

The app has no native Sign in with Apple entitlement: Apple sign-in runs through the web flow with Services ID `me.rxresu.web`, which uses App ID `me.rxresu` as its primary app. Manage capabilities manually in the Apple developer console and never turn Sign in with Apple off for `me.rxresu`.

Distribution is store-only. No IPA, AAB or APK is attached to GitHub Releases. A sideloaded APK would need a separate signing key, could not upgrade a Play install, and its certificate fingerprint would need adding to `MOBILE_ANDROID_CERT_SHA256` for App Links and native sign-in to work.

## Store records and signing

| Field        | iOS                               | Android                                       |
| ------------ | --------------------------------- | --------------------------------------------- |
| Identifier   | `me.rxresu`, Team `654ASRW868`    | `me.rxresu`                                   |
| Store record | App `6823975835`                  | App `4975481521325019096`                     |
| Last upload  | 1.0.0 (4), Expo build, superseded | 1.0.0, version code 5, Expo build, superseded |

Never commit credential files (`.p8`, `.p12`, keystores, service-account JSON). Play App Signing holds the app signing key; local and CI builds sign with the upload key only.

## Signed-device test matrix

Test through TestFlight/Play internal testing with fictional documents, not only debug builds:

- iPhone/iPad and Android phone/tablet; minimum supported and current OS; Android 16 KB environment; cold launch, background/restore, rotation and safe areas.
- Clean reviewer login; Apple and GitHub OAuth; canceled login, callback reopening, session expiry, account/server switching, sign-out, and cross-account cache isolation.
- Create/import/edit resume and cover letter; save, force-close/relaunch, preview PDF, export/share, offline/interrupted saves and conflict recovery. Inspect actual exported files.
- Deny/revoke microphone and notification permissions and cancel system photo/document pickers. Unrelated workflows must remain usable. Confirm no camera permission is requested.
- Large text, font/density changes, VoiceOver/TalkBack focus/labels/card actions and save/reply announcements, preview zoom actions, keyboard, reduced motion, light/dark themes, RTL and Arabic/CJK/Devanagari fonts. Host PDF parity does not establish device accessibility or translation quality.
- Reopen assistant conversations after force-close and interrupted sends; unsent text and attachment references must remain scoped to the exact server/account/thread. Verify newer edits survive reply completion. Exercise offer comparison with different currencies/pay periods and Career Undo actions.
- AI consent with accept/decline/cancel and changed provider/account; ensure declined operations never transmit. Report generated content and a shared resume; test block/relaunch/unblock and report receipt.
- Account deletion via Settings → Account opens a browser confirmation; it does not silently erase on navigation. Test separately with disposable credentials and Apple-linked account revocation/fallback where applicable.

## Listings, screenshots, and review access

Design sources live in [Figma](https://www.figma.com/design/paEvXcSQes7pnrGtnLS73a?node-id=16-1958) and the owner's Penpot workspace. ZIP archives, editable `.fig` source, and exported listing directories are deliberately excluded from Git. Only runtime icon artwork and required PWA icons are committed.

All 264 supplied listing PNGs passed decoding/dimension/no-alpha checks: per language, 5 large iPhone (1320×2868), 5 medium iPhone (1206×2622), 5 Android phone (1080×1920), 4 iPad (2064×2752), 4 Android tablet (1920×1080), and 1 Play feature graphic (1024×500). Check active store slots again before upload. Dimension checks do not prove screenshot fidelity. They show the old app and must be replaced with captures of the native UI.

The metadata source was `apps/mobile/store/metadata.json` (Git history, `b242aadcf`). Name remains **Reactive Resume** (30-character store limit); the longer free/open-source phrase belongs in descriptions. All 11 locales are saved in both stores, but native-language review is not established.

Reviewer account has fictional resume, letter, and saved application; email/username and password are in private store review-access fields. Owner confirms both stores saved them. No 2FA, QR code, membership, location, or biometric restriction is required. Default server is `https://rxresu.me`. Do not delete this primary account or paste its password into chat/source. A real provider is not configured for this account yet; resolve how reviewers exercise advertised AI tools without exposing personal keys.

Apple access fields: App Store Connect → Reactive Resume → Distribution → iOS App 1.0.0 → App Review Information → Sign-in required. Google: App content → Sign in details. Retest access immediately before review and keep backend/sample content available throughout review.

Apple Silicon Mac and Vision Pro availability defaults remain enabled but untested. Test these targets or explicitly choose supported availability before submission; do not click compatibility verification without testing. Play Data safety's no-sharing answer relies on explicit user-initiated/consented transfers and service-provider exemptions; review actual providers before final submission. IARC Everyone/PEGI 3 is a content rating, distinct from the intended audience of ages 13+.

## Safety operations and unresolved issues

Owner committed to daily monitoring and prompt action. Reports share `ai_content_report`; query `reviewed_at IS NULL` through restricted DB access and mark reviewed only after actual triage. There are **no email alerts or operator dashboard**. Public-resume blocking is device-local, account/server-scoped, and username-based; changing username bypasses that address block. It is not a server-wide ban. Operators must disable abusive public sharing/remove offending content when warranted; live operational verification remains necessary.

Do not close these five issues based only on source checks:

| Issue                                                                                     | Remaining evidence                                                                     |
| ----------------------------------------------------------------------------------------- | -------------------------------------------------------------------------------------- |
| [#2897 GitHub OAuth](https://github.com/reactive-resume/reactive-resume/issues/2897)      | Clean production account/login round trip; capture sanitized server errors if it fails |
| [#3275 RTL resumes](https://github.com/reactive-resume/reactive-resume/issues/3275)       | Final signed-build Arabic/Hebrew/Persian preview/export fixtures                       |
| [#3147 keyword clipping](https://github.com/reactive-resume/reactive-resume/issues/3147)  | Exact sanitized reporter fixture still absent; test narrow sidebar/wrapped keywords    |
| [#2812 Onyx header](https://github.com/reactive-resume/reactive-resume/issues/2812)       | Current renderer/header/profile placement against reported layout                      |
| [#2794 square-image crop](https://github.com/reactive-resume/reactive-resume/issues/2794) | Original fixture absent; square image with edge markers in preview and exported PDF    |

Prior local checks recorded in the audit passed: API 399 unit and 71 isolated real-DB integration cases; auth 33; PDF 361; AI 7; web account 4; real report/export/deletion browser E2E; relevant typechecks, boundaries, production builds, lint/format. These results do not establish production migration, provider behavior, device coverage, or store approval. Do not run destructive smoke fixtures against personal production accounts.

## Raising the native minimum build

Deploy additive backend changes first. Release the required iOS and Android builds,
then verify both builds are live and downloadable in their stores before raising either
minimum. Use iOS `CURRENT_PROJECT_VERSION` and Android `versionCode`, not marketing
versions. Update defaults in `packages/api/src/compatibility.ts` in a server release,
or set positive-integer `MOBILE_IOS_MIN_BUILD` / `MOBILE_ANDROID_MIN_BUILD` and restart
or redeploy. Unset an override to return to the compiled default; lower it explicitly
when rolling back a mistaken gate.

Verify public `/api/openapi/flags` reports expected `minimumAppBuild` and `serverVersion`.
An outdated `X-Client` must receive `426 APP_UPDATE_REQUIRED` on document calls;
flags, health and authentication must remain reachable. Confirm launch/foreground and
mid-session 426 handling on both apps, including Update / Change server and offline
last-known status. Server checks alone do not prove the app gate works.

The app-spec CI compares against main with `oasdiff breaking --fail-on ERR`.
Intentional breaks require a `breaking-api` PR label and a documented rollout;
that label never authorizes raising minima before both store releases are live.
