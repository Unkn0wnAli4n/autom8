# Architecture

## Boundaries

- `core/Registry.kt`: one registration framework for functions and symbolic values. Signatures, parameter types, access requirements, examples, availability, aliases, deprecation and version metadata live here. SDK expansion begins with registration.
- `core/Diagnostics.kt`: conservative lexical checks and expected-type inference. This is intentionally not a full Lua type checker. Native Lua compilation is authoritative for syntax.
- `core/Reference.kt`: generates Markdown documentation from registered metadata.
- `data/Database.kt`: versioned SQLite schema for definitions, runs, logs, namespaced variables, profiles, extensions and event receipts. Atomic row replacement, stable identifiers, bounded validated imports. No destructive migration fallback. Schema 2 adds shared data, deletion tombstones and execution deadlines through an explicit non-destructive schema-1 migration.
- `data/Secrets.kt`: AES-GCM credentials, random IV per write, non-exportable Android Keystore AES key. Ciphertext is separate from ordinary configuration. Android backup and device transfer are excluded to avoid mismatched key/ciphertext restoration. Redaction is applied to persisted logs and errors.
- `data/AppCatalog.kt`: launcher-visible installed applications plus a small known-app catalogue and user aliases. No unrestricted package queries. Package identifiers are canonical values, not the normal authoring interface.
- `runtime/Profiles.kt`: validated HTTPS profiles and versioned, declarative symbolic-value extensions. No executable extension code is loaded.
- `runtime/LuaEngine.kt` and `assets/sandbox.lua`: one native Lua VM per run, high-level host dispatch, central argument/access validation, local Lua modules, typed symbol identity, private host references, limits and cancellation. Android integration stays in the host, not user scripts.
- `runtime/Scheduler.kt`: WorkManager dispatch, per-flow overlap exclusion, stable delivery identifiers, cancellation and periodic work. UI is not the runtime owner.
- `runtime/RuntimeService.kt`: a user-enabled, visible special-use foreground service owns dynamic device receivers, connectivity callbacks and optional app-use observation. It is sticky and survives task removal; Android stop/battery policies still apply.
- `runtime/DeviceEvents.kt`: device event delivery and manifest boot recovery; notification events come from an optional Android-bound listener.
- `system/`: native Android operations, an optional accessibility adapter and a typed Shizuku UserService bridge. Both Android access and automation grants are enforced.
- `workflow/Workflow.kt`: a lossless source projection into editable actions/containers or preserved Lua blocks. The source remains the single execution representation.
- `ui/`: Compose navigation, saved automation management, Sora code editing, registry completion, reference, bounded visual generation, activity and connection/settings controls.

## Event and lifetime model

A saved automation has a selected event source. On delivery, WorkManager loads the current saved definition and creates a fresh Lua VM. The source registers `events.on(symbol, callback)` handlers; matching handlers receive that delivery. The VM is discarded after the run. Top-level code executes on every delivery, so put event-only side effects inside the callback. Variables that must survive runs belong in `storage`.

This avoids thousands of permanent interpreter threads. Each script's synchronous-looking operations occupy only its own IO worker. Other flows and the main thread remain independent. `time.sleep` and HTTPS support cooperative cancellation and an overall deadline. There is no promise-based or coroutine multiplexing API inside one script in SDK 1.

WorkManager persists periodic scheduling and handles reboot. A boot receiver also restores eligible schedules. Android force-stop suspends deliveries until the app is reopened. Charging, screen, battery and connectivity observation belong to the foreground monitor. Android may restart the sticky monitor after process death; force-stopping still suspends the app. Notification-listener lifetime is managed by Android after user approval. The ongoing service has a persistent notification and a user stop action; it is not claimed unstoppable.

## Reliability policies

Repeated deliveries with the same receipt key are deduplicated for 24 hours. WorkManager keeps one pending/running event execution per flow; overlapping deliveries are coalesced rather than queued without bounds. Independent flows may run concurrently. Scheduled runs also use per-flow exclusion. UI cancellation signals an active execution token and cancels queued one-off work; recurring schedules remain eligible for future runs.

Persisted `running` records become `interrupted` on process restart. A delivery that already has a run record is not replayed after interruption; there is no automatic retry of unknown side effects. There is no exactly-once claim. Event receipt and WorkManager enqueue are not a transactional outbox: a crash in between can drop an event. A running periodic job interrupted by the OS has the usual WorkManager rescheduling semantics. These are documented limits, not hidden guarantees.

## Symbol representation

Lua sees interned immutable proxy objects with `id`, `name`, and `available` fields. Each proxy is associated with private host-generated metadata. Registry namespace proxies reject unknown values and mutation. Equality uses the interned object. Host-bound options encode symbols as `{__symbol = "namespace.Value"}`; the host verifies the exact registry namespace, availability and grant before resolving the canonical identifier. Persistence and JSON use that tagged representation. Reading restores the current registered symbol, or produces an explicit unknown-symbol error. Shared data definitions supply `data.keys.Name` symbols whose canonical identifiers stay stable across value updates.

Fixed concepts use stable symbols; discovered apps and endpoint profiles use dynamic registry entries. Arbitrary URLs, names and message text remain ordinary strings. Aliases retain the same symbol identity and canonical representation. The registration interface supports deprecation and version metadata; the schema-2 upgrade preserves existing identifiers.

## Platform sources

- [LuaJava native Android integration](https://github.com/gudzpoz/luajava)
- [Sora Editor](https://github.com/Rosemoe/sora-editor)
- [Android broadcast limits](https://developer.android.com/about/versions/oreo/background)
- [Android periodic background work](https://developer.android.com/develop/background-work/background-tasks/persistent/getting-started/define-work)
- [Android backup exclusion rules](https://developer.android.com/identity/data/autobackup)
