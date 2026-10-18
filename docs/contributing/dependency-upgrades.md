# Dependency compatibility

Registry audit: October 18, 2026. Workspace npm dependencies, pnpm, Docker build pins and GitHub Actions were checked against current releases, including major versions. Rust crates were checked separately. Compatible npm and CI upgrades are applied; the following versions remain intentional holds.

| Dependency                         | Current                | Newer available        | Reason                                                                                                                                                                                       |
| ---------------------------------- | ---------------------- | ---------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Babel core                         | 7.29.7                 | 8.0.7                  | Babel 8 still silently skips React Compiler 1.0 for props with destructuring defaults. `apps/web/src/react-compiler.test.ts` guards this behavior; a comparison against 8.0.7 reproduced it. |
| Node.js                            | 24.22.0 LTS            | 26.12.0 Current        | Deployment/runtime contract remains Node 24 LTS.                                                                                                                                             |
| Forme Rust toolchain / Android NDK | 1.95.0 / 28.2.13676358 | 1.99.1 / 30.0.16248370 | Pinned by `packages/native-core`. Change them together with a native-core rebuild and its PDF parity check.                                                                                  |
| Rust `libc` (transitive)           | 0.2.190                | 0.2.191                | Include with the next native-core rebuild.                                                                                                                                                   |

Forme 0.28.0, `harfbuzz-sys` 0.8.0 and all direct Rust library dependencies were already current. Drizzle ORM/Kit remain on the latest normal `rc` tag, `1.0.0-rc.4`; their older npm `latest` tags are not upgrades.

Cosign CLI is updated to 3.1.3. Explicit legacy signing flags preserve the existing container signature format for Cosign 2 verifiers.

Local verification: frozen install, all workspace typechecks, 1,913 passing tests (76 skipped), production builds, peer checks, Knip, lint, formatting, boundaries and Actionlint. No new native build, physical-device check, GitHub CI run or deployment is claimed. Existing database-dependent test skips remain.
