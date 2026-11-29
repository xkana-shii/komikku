# Komi-kun PR #116 integration audit

Audited on 2026-11-29 against upstream commit `34ad08dc1437585a86e0860805ac3ee6aa79faf7`
and the fork's pre-migration baseline `b64564fabeddd189247696c22773ec74e05e81e7`.
The local upstream diff contains 310 paths (271 modified, 31 added, four deleted, four renamed).
All paths were inventoried locally; the 41 existing Kotlin/Java paths whose upstream content
still differed were reviewed by implementation. This is a source audit, not proof of live-service
behavior.

| Upstream change | Fork implementation and disposition |
| --- | --- |
| Native Navigation 3 destinations, route ownership and result handling | Integrated in `mihon/core/navigation/`, `core/navigation/`, and screen ViewModels. No active Voyager bridge remains. Fork routes and nested local/genre search were corrected in this follow-up. |
| GitHub release APK SHA-256 metadata and download verification | Adapted to the fork's resumable updater and stable/preview repositories in `data/.../release/`, `core/common/.../NetworkHelper.kt`, and `app/.../updater/`. Digest, package ID and retry metadata now reach both update screens and the worker. |
| MangaDex login, refresh, concurrent/offline auth, logout, request headers and similar-title handling | Integrated in `exh/md/network/`, `exh/md/similar/`, `MangaDex.kt`, and their tests; inspected implementations match the upstream changes. Fork duplicate detection remains and now fails closed on lookup errors. |
| MangaDex user agent | Integrated in `core/common/.../MangaDexUserAgentInterceptor.kt` and its upstream test. |
| Cover metadata synchronization, cache, fetcher and original source URL | Integrated in `app/.../coil/`, domain cover model, data repositories, and tests. Fork custom cover and source URL handling remain. |
| Sync conflict handling and tracking | Upstream `SyncService` behavior adapted to the fork's hierarchical categories. Unified tracking, tracker metadata priority and per-manga preference remain; the preferred tracker UI now observes preference changes independently of track emissions. |
| Library update preflight and foreground cleanup | Previously partial. Corrected in `LibraryUpdateWorker.kt`, retaining fork category-run and webhook behavior. |
| Source browse duplicate check | Previously partial. Failed checks now show retry feedback without adding an unchecked manga. |
| Reader action bar landscape insets | Adapted around the fork's WebGPU action row and reader controls. |
| Cloudflare interceptor cleanup | Removed an unused attempt map; the fork's interactive challenge flow remains. |
| Source metadata, chapter continuation/history, extension UI, dependency and localization changes | Integrated or already present in the migrated branch. Base locale keys present upstream were compared with local base; no applicable upstream key is missing. Fork branding and translations remain. |
| Parent-only dictionary/OCR and orphaned-download UI/workers | Intentionally excluded: these flows were not in the fork's pre-migration baseline and are outside this integration. |
| Komi-kun name, application ID, icon, MAL OAuth client and nightly-only release model | Intentionally excluded: they conflict with this fork's identity, OAuth configuration and stable/preview release channels. |

The later upstream `2c0f5a259b` changes branding only and is excluded. The later
`f880a251a2` SyncYomi request-timeout fix is applicable and should be imported separately with
its original commit provenance.

## Fork baseline preservation

The baseline comparison included hierarchical categories, Smart Categories, library visibility
and refresh, unified tracking, bookmark colors and filtering, merged manga, chapter visibility,
reader controls, feeds, searches, duplicate detection, storage and backup, SQLDelight migrations,
SyncYomi and update channels. Four disconnected call paths were found and corrected: preferred
tracker state collection, manga duplicate incoming count, chapter bookmark-color filter arguments,
and nested local/genre search. Other inspected fork implementations remained connected.

## Validation scope

Validation of these follow-up edits must be recorded separately from the tests and emulator work
for `c464305cbd`. Authenticated MangaDex, trackers, update publishing, and SyncYomi servers need
live accounts or controlled fixtures before their external behavior can be claimed as verified.
