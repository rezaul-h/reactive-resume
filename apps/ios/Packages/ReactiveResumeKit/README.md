# ReactiveResumeKit API notes

Use the generated `Client` through feature wrappers such as `SettingsAPI`. The shared
middleware owns authentication, refresh, localized errors and transport behavior.

## Explicit null in PATCH bodies

Swift OpenAPI Generator collapses optional nullable fields to `Optional` and omits
`nil` while encoding. Absence means "leave unchanged" on PATCH endpoints; JSON
`null` means "clear". Use the existing client and scope explicit-null keys to one call:

```swift
try await ExplicitNulls.$keys.withValue(["image"]) {
    try await client.updateProfile(body: .json(.init()))
}
```

`ExplicitNullMiddleware` only inserts absent top-level keys into JSON objects.
Existing values (including existing nulls), non-object JSON and non-JSON uploads
stay unchanged. Task-local scope prevents concurrent calls from sharing keys.
Use the same mechanism for nullable application/career PATCH fields; do not change
the server contract or encode placeholder strings.
