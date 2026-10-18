# Native API

Native clients use `<server>/api/openapi` with committed
[`apps/server/openapi/app.json`](https://github.com/reactive-resume/reactive-resume/blob/main/apps/server/openapi/app.json).
`pnpm docs:gen` regenerates it and [Kotlin settings](https://github.com/reactive-resume/reactive-resume/blob/main/apps/server/openapi/kotlin.json)
from the same contracts used by the running handler. `GET /api/openapi/spec.json?scope=app`
returns the instance-specific app document. `/openapi.json` and `/api/openapi/spec.json`
retain the full public OpenAPI 3.1 document ([snapshot](../spec.json)).
Override the production server URL in the snapshot with the selected server URL at runtime.
Operation IDs are explicit and stable. Both documents describe the same API and authentication.

## Client generation

Verified with Swift OpenAPI Generator **1.14.1**, runtime **1.13.1**, URLSession **1.3.2**,
and OpenAPI Generator **7.26.0** (Kotlin **2.4.0**, Gradle **8.14.5**, Java **17**).
Run generation in temporary packages, or wire the equivalent settings into native builds:

```sh
swift run swift-openapi-generator generate --mode types --mode client \
  --output-directory Sources/NativeAPI /absolute/repo/apps/server/openapi/app.json
swift build

npx @openapitools/openapi-generator-cli generate \
  -i /absolute/repo/apps/server/openapi/app.json \
  -g kotlin --library jvm-okhttp4 \
  -c /absolute/repo/apps/server/openapi/kotlin.json -o /tmp/native-api-kotlin
cd /tmp/native-api-kotlin
./gradlew compileKotlin
```

Pin the OpenAPI Generator JAR version to 7.26.0 in the native build configuration; the npm launcher
does not pin it by itself. Swift generation above uses default internal access within its package target.
The throwaway Swift package needs generator, runtime and URLSession package dependencies.
Compilation verifies generated code, not network connectivity or platform UI behavior.

The app document uses OpenAPI **3.0.3** nullable/constant/numeric syntax, omits undefined-only
optional properties, and records compound defaults as `x-server-default` rather than invalid Kotlin
constructor expressions. Property-name constraints remain in `x-json-schema-propertyNames`;
server validators still enforce them. Kotlin settings use uppercase enum members to avoid the
`name` enum collision and map open objects to `JsonObject`, arbitrary values to `JsonElement`.
In particular, open resume-data objects and AI message parts must retain every JSON field when
round-tripped; do not replace them with partial native structs. Complete field schemas remain in the spec.
Ordinary closed models stay typed. Do not generate Kotlin without the companion settings.

## Authentication

Discover OAuth through `/.well-known/oauth-protected-resource`. Use dynamic client registration,
authorization code + PKCE, `resource=<server origin>`, and `offline_access` for refresh tokens.
Send `Authorization: Bearer <access token>` on API requests, streams and private downloads.
Use `Accept-Language` for localized responses. Store tokens securely; serialize refreshes and bind
requests, caches and drafts to the selected server and user.

Explicit scopes enforce `api:read` for GET, `api:delete` for DELETE and delete/purge operations,
and `api:write` for other mutations. Existing identity-only grants retain account-wide permissions.
API keys (`x-api-key`) and same-origin browser sessions also work; native apps should send only
their bearer credential. `trustedClient` is the server-resolved IP for rate limits, not authentication.
A 403 with `WWW-Authenticate: Bearer error="insufficient_scope", scope="api:delete"` needs a new
grant, not a refresh loop. Refresh once on authentication 401 (`code: UNAUTHORIZED`);
document-password errors such as `NEED_PASSWORD` need user input instead.

Password, 2FA, passkeys, linked accounts, email changes, API-key creation and account deletion
belong in browser settings. API-key list/delete and profile updates support bearer auth.
Guest sign-in, when `/flags` allows it, uses Better Auth `/api/auth`, not OpenAPI.

## Coverage and files

The spec covers documents/trash, resumes and versions/sharing/statistics, cover letters and versions,
applications/interviews/timeline, career knowledge/offers/workspaces/schedules/voice, assistant threads,
AI providers, integrations, profile/API-key metadata, flags, imports, checks and document exports.
Public resumes use `/resumes/{username}/{slug}`; private operations retain ownership checks.

Only three source procedures have the `Internal` tag:

| Procedure            | Native access   | Reason                                                                                            |
| -------------------- | --------------- | ------------------------------------------------------------------------------------------------- |
| `storage.uploadFile` | `POST /files`   | Existing multipart adapter calls the protected upload procedure, preserving limits and ownership. |
| `storage.deleteFile` | `DELETE /files` | Existing alias retains delete scope and owner-prefix validation.                                  |
| `resume.getRoot`     | Hidden          | Instance homepage resolution, not document lookup. Use public resume lookup instead.              |

Original `/storage/uploadFile`, `/storage/deleteFile` and `/resume/getRoot` paths remain hidden.
No admin or scheduler-secret endpoints are exposed by these procedures. `GET /api/health` remains
a separate, intentionally public endpoint described in the spec.

Use multipart `file` for `POST /files` (10 MiB maximum). Images become public profile pictures;
other files require owner authentication. Output is `{url, path, contentType}`. Delete using
`DELETE /files` with JSON `{filename: path}`. Do not infer public access from a returned URL.
The app document selects JSON application writes: upload attachments through `/files`, then pass
returned `url` and filename as `resumeFileUrl`/`resumeFileName` or `coverLetterUrl`/`coverLetterName`.
The public API still accepts multipart application writes with `resumeFile`/`coverLetterFile`;
the app projection omits that alternative because both generators mishandle its nested unions.
Imports and PDF checks retain their multipart contracts. Follow the spec for each field.
Agent attachments use `POST /agent/attachments` with `{threadId, filename, mediaType, data}`:
`data` is base64, maximum 25 MiB before encoding; thread limits also apply. Send returned IDs
with the message. OpenAPI has a 40 MiB body limit; hosting ingress can impose a smaller limit.
The web staged-body endpoint accepts `/api/rpc` only; it is not an OpenAPI upload workaround.

## JSON, pagination and errors

Dates are ISO 8601 strings. Optional fields may be omitted; nullable fields may explicitly be null.
Open-ended AI message parts and metadata preserve arbitrary JSON because tool/provider payloads evolve.
Decode the stable envelope (`id`, `role`, `parts[].type`), dispatch by type, and retain unknown fields.
Account exports likewise preserve historical tool JSON. These are intentional JSON values.

Lists with `limit`/`offset` return arrays, not page objects. `limit` is 1–100; `offset` is zero-based.
Omitting both returns the complete legacy list. Offset alone implies limit 20. Read `X-Total-Count`,
`X-Limit` and `X-Offset` headers when present. Other lists have no pagination contract.

Errors use the HTTP status plus this JSON envelope:

```json
{
  "defined": true,
  "code": "RESUME_VERSION_CONFLICT",
  "status": 409,
  "message": "…",
  "data": { "updatedAt": "2026-10-18T10:00:00.000Z" }
}
```

`defined` says whether the procedure declared that error; it does not indicate success. Branch on
`code`/`status`, never localized message text. `data` is optional and error-specific. Common errors:
400 validation, 401 authentication, 403 scope/ownership, 404 missing resource, 429 rate limit.
Void successes have no JSON body. Downloads can return binary data; use declared content types.

Resume saves can send `expectedUpdatedAt`; stale writes return `RESUME_VERSION_CONFLICT` with
`data.updatedAt`. Letter mutations send `expectedRevision`; stale writes return `CONFLICT` (409).
Refetch before presenting keep mine / take theirs / save a copy. Mutations do not implement
`Idempotency-Key`: after a timeout, read server state before retrying, especially creation/import/send.

## Assistant, coach and agent streams

All three UIs share agent threads. Create `POST /agent/threads` with `scope: "document"` and
exactly one of `resumeId`/`coverLetterId`, `scope: "application"` with `applicationId`, or
`scope: "career"` without document/application IDs. `aiProviderId` is optional.
List/get/update/delete threads through `/agent/threads[/{id}]`.

Paths below are relative to `/api/openapi`; prefer these resource-oriented aliases:

| Action             | Endpoint                                                     | Input                                 |
| ------------------ | ------------------------------------------------------------ | ------------------------------------- |
| Send               | `POST /agent/threads/{threadId}/messages`                    | `{message, attachmentIds?, context?}` |
| Resume             | `GET /agent/threads/{threadId}/stream`                       | Thread ID in path                     |
| Stop               | `DELETE /agent/threads/{threadId}/run`                       | No body needed                        |
| Proposal decisions | `PATCH /agent/threads/{threadId}/messages/{messageId}/edits` | `{toolCallId, edits:[{id,status}]}`   |

Original endpoints remain: `POST /agent/messages/send` (body includes `threadId`),
`GET /agent/messages/resume?threadId=…`, `POST /agent/messages/stop` (`{threadId}`).
A user message is `{id:"<client-generated id>",role:"user",parts:[{type:"text",text:"…"}]}`.
Context fields include `document`, `posting`, `application`, `memory`, `web`, `tab`, `offerIds`
and `applicationId`; preserve the user's context-chip choices rather than sharing all context implicitly.

Send/resume return `text/event-stream`. **There are two framing layers:**

1. Outer oRPC SSE events: `message`, `done`, `error`. JSON-decode each `message.data` as a **string**.
   Feed that string incrementally into the inner SSE parser: chunk boundaries need not coincide with
   lines or JSON objects. `done` terminates the stream; `error` carries an API error and terminates it.
   Ignore SSE comments/keepalives.
2. Inner AI SDK SSE: `data: {"type":"…",…}` frames, ending with `data: [DONE]`.
   Dispatch JSON by `type`: `start`, `start-step`/`finish-step`, `text-start`/`text-delta`/`text-end`,
   reasoning variants, tool-input/tool-output variants, source/file/data parts, `message-metadata`,
   `finish`, `abort`, `error`. Text deltas use `id`/`delta`; tool chunks use `toolCallId`.
   Preserve unknown types and tool payloads. Proposals do not authorize document mutations.

Example outer frame:

```text
event: message
data: "data: {\"type\":\"text-delta\",\"id\":\"text-1\",\"delta\":\"Hello\"}\n\n"

```

Do not pass the outer response directly to an AI SDK parser. The web unwraps the event iterator,
then parses the inner stream in `apps/web/src/features/assistant/chat.ts`.
Errors before streaming starts use the HTTP JSON envelope; after headers are sent, handle stream
errors even with HTTP 200. Treat network EOF without a terminal event as interruption.

Disconnecting the reader is not stop. Call stop explicitly; the server persists partial content.
Resume requires Redis and an active resumable stream; otherwise it returns an empty iterator.
Resume may replay content; reconcile by message/part IDs instead of appending duplicate transcripts.
Refetch the thread after finish/stop/reconnect for authoritative messages and active-run state.
There is no native cursor/Last-Event-ID contract. Never resend a message merely to resume its reply.

Other streams: `POST /cover-letters/{id}/drafts` (also `/draft`) returns outer oRPC SSE with
JSON-string plain text deltas, no inner AI SDK framing, and no resume endpoint.
`GET /resumes/{id}/updates` returns outer SSE JSON object invalidations (`type: "resume.updated"`);
refetch the resume. Neither stream is an agent conversation.

## Native compatibility gate

Send `X-Client: ios/1.0.0 (10)` or `X-Client: android/1.0.0 (10)` on API calls.
The marketing version is SemVer; the positive integer in parentheses is iOS
`CURRENT_PROJECT_VERSION` or Android `versionCode`. Absent or malformed headers
are ignored, preserving web and MCP access. This header is a compatibility hint,
not authentication or an authorization boundary.

Public `GET /api/openapi/flags` (RPC `/api/rpc/flags/get`) includes:

```json
{
  "minimumAppBuild": { "ios": 10, "android": 10 },
  "serverVersion": "6.0.4"
}
```

These fields supplement existing flags. `serverVersion` reuses the running app version
reported by health. Minima default to constants in `packages/api/src/compatibility.ts`;
positive-integer `MOBILE_IOS_MIN_BUILD` and `MOBILE_ANDROID_MIN_BUILD` override them.
Test tasks already include `MOBILE_*` in their environment hashes.

Shared server middleware checks `/api/openapi/*` and `/api/rpc[/…]` before procedure
dispatch. Below-minimum builds receive HTTP **426 Upgrade Required**, uncached:

```json
{
  "defined": true,
  "code": "APP_UPDATE_REQUIRED",
  "status": 426,
  "message": "Update the app to continue using this server.",
  "data": { "minimumBuild": 10, "platform": "ios" }
}
```

Handle 426 from any call, including streams before they start. Fetch flags directly,
not inside an RPC batch: direct flags, spec discovery, health, auth/OAuth and well-known
routes remain accessible to outdated apps. An RPC batch is gated as one request.
Check flags on launch and foreground against the connected server. Unknown/offline
answers must not newly block users; retain the last known compatibility result.

`GET /documents` includes nullable `template`: the resume template ID for local
thumbnail selection, or null for cover letters. It needs no per-document resume fetch.

## Breaking-change CI

`Native API Compatibility` checks PR changes to `apps/server/openapi/app.json`
against `main` with pinned `tufin/oasdiff:v1.11.7`:

```sh
oasdiff breaking --fail-on ERR /tmp/main-app.json apps/server/openapi/app.json
```

ERR-level breaks fail CI. Adding the **`breaking-api`** PR label explicitly bypasses
this check; adding/removing the label reruns it. Explain the intentional break and
store rollout in the PR. When main has no app spec yet, the workflow reports that
it is establishing the initial contract instead of inventing a baseline.

Prefer additive contracts. **Raise the minimum build only after the new app build is
live in both stores.** Deploy compatible backend additions first; publish both apps;
verify store availability, then raise release constants or deployment overrides.
See [mobile release handoff](https://github.com/reactive-resume/reactive-resume/blob/main/docs/contributing/mobile-release-handoff.md).
