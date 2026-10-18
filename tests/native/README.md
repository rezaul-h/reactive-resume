# Native host live contracts

These tests mutate a **disposable localhost account**. They skip unless
`RR_LIVE_SERVER` is set; `RR_LIVE_API_KEY` must then contain a full-access API key.
Use the local stack recipe in `tests/e2e/README.md`, isolated Postgres/storage,
ports 4000/4001, and minimum app builds greater than 1 (defaults are 10).
Do not use a personal account. Tests create, trash and permanently delete only
their own resume. They do not change server minimums or create credentials.

Prerequisites (from repository root):

```sh
pnpm install --frozen-lockfile
pnpm --filter @reactive-resume/native-core build:ios
cargo build --manifest-path packages/native-core/rust/Cargo.toml --release --example parity
```

Export `RR_LIVE_SERVER=http://localhost:4000` and `RR_LIVE_API_KEY` privately,
then run:

```sh
swift test --package-path apps/ios/Packages/ReactiveResumeKit --filter LiveContractTests
cd apps/android
./gradlew :core:testDebugUnitTest --tests me.rxresu.core.LiveContractTest --rerun-tasks
```

Android needs JDK 17 and `ANDROID_HOME`. `--rerun-tasks` prevents Gradle from
reusing a previous skipped test result when opting in. No device is used. Neither
platform's default CI supplies these variables.

Each platform uses its generated documents/create/read client and production
HTTP/error transport, then the same lossless draft save path used by the app.
A second write with the old version must map to the app's conflict classifier.
Build 1 must receive 426 and populate the shared compatibility gate. Swift's
host test has no app bundle build, so a test transport overrides only X-Client
at the final HTTP boundary; production auth middleware observes the response.

`render-live-resume.py` sends the fetched JSON through the existing Rust parity
runner's C ABI (`pdf.assets`, then `pdf.render`). It asserts a PDF header and a
nonempty page map. This covers actual native-core/schema integration, **not**
mobile Swift/JNI bindings: those binaries cannot run in macOS Swift/JVM tests.
Python 3 is required. Fonts use matching bundled files where available and
otherwise download the exact asset URL from fonts.gstatic.com. Render inputs and
outputs are temporary and deleted. Optional `RR_NATIVE_CORE_RUNNER` selects an
already-built host runner.

The E2E AI stub handles `/chat/completions` only; transcription and speech
requests receive 404. No fake successful transcription contract is asserted.

## Shared real SSE fixtures

Canonical bytes: `apps/android/core/src/test/resources/agent/captured-*.sse`.
Both Swift and Kotlin parser tests read these same files. `reply.sse` remains a
synthetic edge-case fixture (Unicode, data replacement, reasoning); it is not a
live capture.

Captured 2026-10-18 against base `e4c650358`, real local Hono/oRPC server,
E2E `startAiStub` with openai-compatible provider/model `stub`, disposable account
`LIVE1 Tester`, and isolated Redis. Bytes are unchanged, including comments,
JSON-string framing, generated IDs, and absence of outer `done`:

- `captured-reply`: document thread, summary `Built accessible tools for twelve
  teams.`, user `Tighten this passage.`; read_resume, propose_edits, final text.
- `captured-question`: fresh thread, `Ask a question first.`; unanswered tool call.
- `captured-stop`: fresh thread, `Reply slowly.`; DELETE its `/run` after word4.
- `captured-resume`: GET that active thread's `/stream` after word0, before stop;
  initial replay arrives grouped inside one outer message. Same partial text and
  abort as original reader. Thread refetch confirmed partial content persisted.
- `captured-empty-resume`: GET `/stream` after stopped run; comment-only EOF.

To recapture, start the E2E stub (`tests/e2e/fixtures/ai-stub.ts`), create/test its
provider through `/ai-providers`, create the blank resume and summary above,
then fresh document threads through `/agent/threads`. Capture response bodies
from POST `.../{id}/messages`, concurrent GET `.../{id}/stream`, and explicit
DELETE `.../{id}/run`. Preserve bytes; never capture headers, keys, or personal
content. Empty EOF succeeds only for resume; partial or empty send stays an
interruption. SSE errors remain errors.
