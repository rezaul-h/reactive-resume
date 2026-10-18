# Native core

Shared engine for the native iOS (SwiftUI) and Android (Compose) apps. One Rust crate (`rust/`, library `native_core`) embeds QuickJS-ng (through `rquickjs`), the Forme PDF renderer (`forme-pdf = "=0.28.0"`) and HarfBuzz font subsetting. It runs `core.js`, a bundle of `src/index.ts`, so the apps render resumes and run domain helpers with the same TypeScript as the web app, offline. The PDFs are byte-identical to the web's (see [Parity](#parity)).

Design: plan 017 §2.3.

## Build

```sh
pnpm --filter @reactive-resume/native-core build          # dist/core.js (esbuild, QuickJS target)
bash packages/native-core/rust/build.sh                   # dist/ios + dist/android (needs dist/core.js)
pnpm --filter @reactive-resume/native-core build:native   # both
pnpm --filter @reactive-resume/native-core build:ios      # core.js + xcframework (no Android NDK)
```

- `scripts/build.mjs` bundles `src/index.ts` with esbuild and freezes Node's ICU month names and full-date patterns for the `Intl.DateTimeFormat` shim (checked against ICU for every resume locale and every day, 1900–2100).
- `rust/build.rs` compiles `dist/core.js` to QuickJS bytecode (little-endian, source stripped) and embeds it in the library. It also builds HarfBuzz's subsetter from the `rust/harfbuzz` submodule (HarfBuzz 14.6.0's `harfbuzz-subset.cc` amalgamation), pinned to the commit the web's harfbuzzjs pins and built with harfbuzzjs's flags (`HB_TINY` plus `rust/hb-config-override.h`), so font subsets match the web byte for byte. A missing submodule is checked out on the first build (`git submodule update --init --depth 1`). To upgrade, move the submodule to the commit of `harfbuzzjs`'s own `harfbuzz` submodule for the version `packages/pdf` depends on.
- `rust/build.sh` writes (both gitignored):
  - `dist/ios/NativeCore.xcframework`: static library for device arm64 and a universal simulator library (arm64 + x86_64, combined with `lipo`), with `native_core.h` and a `module.modulemap`, so Swift can `import NativeCore` (add it as an SPM `binaryTarget`; it links `libc++`).
  - `dist/android/{arm64-v8a,armeabi-v7a,x86_64}/libnative_core.so`: API 29, 16 KB page aligned, stripped. Load with `System.loadLibrary("native_core")`.
- Generic simulator builds need no `ARCHS` or `EXCLUDED_ARCHS` overrides. `build-ios.sh` delegates to `build.sh ios`, keeping both entry points on the same slice-building path.
- Toolchain: `rust/rust-toolchain.toml` pins Rust and the targets. Android needs the NDK (28.2) and `cargo-ndk`; the header needs `cbindgen` 0.29.4. The mobile targets generate QuickJS bindings with `bindgen` (libclang from Xcode).
- `node packages/native-core/scripts/notices.mjs` regenerates `THIRD_PARTY_NOTICES.md` after Cargo or npm dependency changes. It lists the Rust crates (`cargo metadata`) and every npm package with bytes in `core.js` (the esbuild metafile `dist/meta.json`, so build `core.js` first), with full licence texts. Both apps bundle the file for their Licences screens (iOS as a resource, Android as a `:core` asset); CI fails when it is stale.

## C ABI (`native_core.h`)

```c
typedef struct rr_blob { const char *name; const uint8_t *data; size_t len; } rr_blob;
typedef struct rr_call_result {
  const uint8_t *json; size_t json_len;     // UTF-8 JSON on success
  const rr_blob *blobs; size_t blob_count;  // named output buffers (e.g. "pdf")
  const char *error;                        // NUL-terminated message on failure, else NULL
} rr_call_result;  // not rr_result: Darwin's netinet/icmp6.h already defines that struct

rr_core   *rr_core_new(void);                       // starts QuickJS, loads the bytecode; NULL on failure
rr_call_result *rr_core_call(rr_core *, const char *method,
                        const uint8_t *json, size_t json_len,
                        const rr_blob *blobs, size_t blob_count);  // never NULL
void       rr_result_free(rr_call_result *);
void       rr_core_free(rr_core *);
```

Inputs are borrowed for the call only. Copy what you need from a result, then free it once. Errors carry the JavaScript message and stack.

## Android (JNI)

The library exports JNI entry points for this Kotlin class; add it to the app exactly as written (package and names must match):

```kotlin
package me.rxresu.core.nativecore

class NativeCore {
    companion object {
        init { System.loadLibrary("native_core") }

        /** 0 when the engine fails to start. */
        @JvmStatic external fun nativeNew(): Long

        /** Returns [json: ByteArray?, error: String?, name0: String, data0: ByteArray, name1, data1, …]. */
        @JvmStatic external fun nativeCall(
            handle: Long,
            method: String,
            json: ByteArray,
            blobNames: Array<String>,
            blobData: Array<ByteArray>,
        ): Array<Any?>

        @JvmStatic external fun nativeFree(handle: Long)
    }
}
```

## Threading

- One core instance per worker thread, created once at app start, off the main thread (start takes tens of milliseconds). Never call it on the main thread.
- The apps keep two instances, each on its own thread: one for previews, exports and quick methods, and one for PDF checks (`ats.checkPdf`, `ats.extractPdf`, `ats.parse`), started on first use and freed after a minute idle. A check can't be interrupted, so on one shared instance it would hold up every preview render behind it.
- Calls on one instance must never overlap. A serial queue (iOS) or single-thread dispatcher (Android) is enough: the core updates QuickJS's stack bounds on each call, so the thread may change between calls.
- Give that thread a large stack (8 MB or more; iOS secondary threads default to 512 KB). Template rendering and Forme layout recurse deeply.
- Fonts read by `pdf.render` stay in the core's memory for its life, so later renders need no font blobs. Free and recreate the core to release them.

## Methods (`core.js`)

Every method takes a JSON object and returns JSON. Each is a thin wrapper over the package function the web app runs.

| Method                            | Input                                                             | Output                                                                                                                             |
| --------------------------------- | ----------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------- |
| `pdf.assets`                      | `{ data, template?, renderOptions? }`                             | `{ fonts: string[], images: string[] }`: font URLs this core hasn't read yet, and picture sources other than data URIs             |
| `pdf.render`                      | same, plus blobs                                                  | JSON `{ pageMap, lostCharacters }`, blob `pdf`                                                                                     |
| `letter.words`                    | `{ locale }`                                                      | Lingui greeting template (`{name}`), teamGreeting, hiringTeam, signOff; exact locale → language → en-US                            |
| `letter.framing`                  | `{ letter, words? }`                                              | default greeting and signOff (includes sender name), from shared cover-letter helpers                                              |
| `letter.compose`                  | `{ letter, words? }`                                              | the letter as resume data (sender header, recipient, greeting, body, sign-off)                                                     |
| `letter.assets` / `letter.render` | `{ letter, words? }` (+ blobs)                                    | as `pdf.*`, printed with the letter header                                                                                         |
| `resume.parse`                    | `{ data }`                                                        | validated, upgraded resume data (`parseResumeData`)                                                                                |
| `resume.defaults`                 | `{}`                                                              | `defaultResumeData`                                                                                                                |
| `resume.exportData`               | `{ data, target: "resume" \| "cover-letter" }`                    | `getResumeExportData`                                                                                                              |
| `resume.sectionTitle`             | `{ data, sectionId }`                                             | the title as the PDF prints it                                                                                                     |
| `resume.sortByPeriod`             | `{ items, locale }`                                               | `sortSectionItemsByPeriod`                                                                                                         |
| `resume.semanticTree`             | `{ data, template, page, pageNumber, showHeader }`                | `{ tree, showHeader }` (public reflow)                                                                                             |
| `resume.markdown`                 | `{ data }`                                                        | Markdown string                                                                                                                    |
| `export.docx` / `export.odt`      | `{ data }`                                                        | blob `file`                                                                                                                        |
| `dates.format`                    | `{ dates, options }`                                              | `formatResumeDates`                                                                                                                |
| `dates.formatYearMonth`           | `{ value, options }`                                              | `formatYearMonth`                                                                                                                  |
| `dates.presentLabel`              | `{ locale }`                                                      | "Present" in the locale                                                                                                            |
| `dates.read`                      | `{ value, locale? }`                                              | `readSingleDate`                                                                                                                   |
| `dates.sync`                      | `{ data }`                                                        | data with entry date text rewritten (`syncResumeDates`)                                                                            |
| `proposals.state`                 | `{ data, proposals }`                                             | state per proposal                                                                                                                 |
| `proposals.apply`                 | `{ data, proposal }`                                              | `{ applied, data }`                                                                                                                |
| `proposals.splitBlocks`           | `{ html }`                                                        | `splitBlocks`                                                                                                                      |
| `proposals.stateIn`               | `{ value, proposals }`                                            | state per proposal for a letter body                                                                                               |
| `proposals.applyTo`               | `{ value, proposal }`                                             | `{ value }` (null when it no longer applies)                                                                                       |
| `proposals.passages`              | `{ data, summary, bullet, paragraph }`                            | passages a review may rewrite (`{n}` in labels)                                                                                    |
| `proposals.fromReview`            | `{ passages, suggestions }`                                       | `{ proposals, notes }` (web `mapWritingReview`)                                                                                    |
| `proposals.replaceBlockText`      | `{ block, text }`                                                 | the block with its text replaced (Improve)                                                                                         |
| `ats.lint`                        | `{ data, now? }`                                                  | `lintResumeForAts` report                                                                                                          |
| `ats.match`                       | `{ jobDescription, resumeText, … }`                               | `matchJobDescription` report                                                                                                       |
| `ats.surfaceForms`                | `{ term }`                                                        | `surfaceFormsOf`                                                                                                                   |
| `ats.parse`                       | `{ raw, now? }` (`RawExtraction` from `ats.extractPdf`)           | what a parser reads: `{ charCount, columns, lines, contact, headings, dates }` (Check parser view)                                 |
| `ats.checkPdf`                    | blob `pdf`; `{ name?, jobDescription?, now?, operatorBudgetMs? }` | the web checker's `{ report, fullText }` (`runAtsCheck`: pdf.js, `harvestPdfDocument`, `analyzePdfResume`), or `{ error }` (below) |
| `ats.extractPdf`                  | blob `pdf`; `{ name?, operatorBudgetMs? }`                        | pdf.js `RawExtraction` (input for `ats.parse`; the parser view passes `operatorBudgetMs: 0`), or `{ error }`                       |
| `stylesheet.compile`              | `{ languageVersion, text }`                                       | compile result plus `fatal`                                                                                                        |

`ats.checkPdf` and `ats.extractPdf` run pdf.js (`pdfjs-dist` legacy build, the web's version) with its main-thread fake worker, loaded on first use. Limits are the web's: 25 MB and 30 pages (the report says when it stopped). A file that can't be checked returns `{ error }` instead of throwing: `too-large`, `unreadable` (not a PDF), `password`, or `invalid` (pdf.js could not parse it). A thrown error means the engine itself failed. The call can't be interrupted; an app that cancels discards the result. The apps run these on a separate core instance (see [Threading](#threading)).

`letter.*` accepts optional `words`: `{ greeting: "Dear {name},", teamGreeting, hiringTeam, signOff, date? }`, in the letter's language; `date` overrides the letter date as it prints; without it the core prints `letterDate` with `formatLetterDate` (`packages/resume/src/cover-letter.ts`), exactly as the web does, in the letter's locale. The apps send no `date`. Omitted word fields use the generated Lingui catalog from `packages/resume/src/letter-words.json` (regenerate with `pnpm pdf:translations`).

Simple mappings (labels, enums, colours, template lists, locale lists) stay native; do not route them through the engine.

### Blob names

- Fonts: the font URL exactly as `pdf.assets` lists it (a Google Fonts or mirror URL). Pass the file's bytes (TTF, OTF or WOFF).
- Pictures: the source exactly as listed (often a server-relative path such as `/uploads/…/pictures/….jpg`); the app resolves it against the server and passes the bytes. A missing picture is left out with a warning, as on the web.
- Outputs: `pdf` from the render methods, `file` from the exports.

Rendering in two steps, with no callbacks into Swift or Kotlin: call `pdf.assets`, load what it lists (disk cache or network), then call `pdf.render` with those bytes. When `pdf.assets` lists nothing, render directly.

## Runtime notes

QuickJS-ng lacks some web APIs the packages use. `src/polyfills.ts` adds `setTimeout` (virtual time: the host runs due timers whenever no promise job is pending), `TextEncoder`/`TextDecoder`, `structuredClone`, `Blob`, `URL` (parsed by the Rust `url` crate, WHATWG-conformant; read-only, no `searchParams`) and `Intl.DateTimeFormat` for month names and `{ day: "numeric", month: "long", year: "numeric" }` dates, including fa-IR's Persian calendar and native digits (`src/intl.ts`). `structuredClone` follows the structured clone algorithm for plain data, typed arrays (a transferred buffer is handed over), Map, Set, Date, RegExp and errors. For pdf.js only, `src/pdfjs-env.ts` adds `ReadableStream` (`web-streams-polyfill`), a minimal `AbortController`/`AbortSignal`, an empty `Response` class and a silent `console`; pdf.js gets no canvas, `DOMMatrix` or `Path2D` because the text and operator path doesn't draw. There is no `Intl` beyond that: `localeCompare` compares code points, and `toLocaleUpperCase` ignores the locale.

## Parity

`pnpm --filter @reactive-resume/native-core test:parity` renders 3 sample resumes × every template, a two-page resume, two cover letters, and a resume and a letter each in Japanese, Simplified Chinese, Korean, Arabic, Hebrew, Hindi, Tamil, Thai and with emoji (75 cases) through Node (the web's engine: `@formepdf/core` with the browser's harfbuzzjs font preparer) and through the C ABI (`rust/examples/parity.rs`), with the same font and picture files, and requires byte-identical PDFs, identical page maps, and `pdf.assets` listing exactly what the render read. Latin cases use `apps/web/public/fonts` (faces the repo doesn't ship get a stand-in, the same on both sides). The complex-script cases use the real Google Fonts faces the web resolves, script fallbacks included (Noto CJK, Arabic, Hebrew, Thai, Devanagari, Tamil, Emoji, Symbols); the first run downloads them into `rust/target/parity-fonts` (about 120 MB) and every run checks them against the SHA-256 sums pinned in `src/parity.test.ts`.

The run also prints a letter date through `letter.compose` for every resume locale (55) on the core and on Node's ICU, and requires the same composed letter.

The same run checks 6 PDFs (three Forme renders, two with a job posting, and the three hand-made fixtures in `packages/pdf/fixtures/ats`) with `ats.checkPdf` and with the web's pipeline on Node's pdf.js, and requires identical report JSON.

Benchmark: `rust/target/release/examples/parity bench rust/target/parity/two-page` prints core start and render times (p50/p95); `bench rust/target/parity-ats/two-page` times `ats.checkPdf`.
