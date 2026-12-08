# SDK 1 conventions

The complete, always-current reference is inside the app (Docs, and the Library in the editor): it is built from the functions actually registered. The in-app Library additionally includes installed applications, user aliases, profiles and declarative extension values.

## Authoring

```lua
local n = (storage.get("count") or 0) + 1
storage.set("count", n)
log.info(device.battery())

local result = http.request({
  url = "https://httpbin.org/get",
  method = http.Method.GET,
  query = {source = "Autom8"}
})
if result.ok then log.info(result.data) end
```

Grant Network in this flow's Access tab before making requests. Network errors, malformed JSON and permission failures raise Lua errors; use normal `pcall`/`xpcall` when recovery is appropriate. HTTP non-2xx status returns `ok = false` and the actual `status`, body and parsed data. There are no success-shaped stand-ins.

## Event callbacks

```lua
events.on(events.types.NotificationReceived, function(event)
  if event.app == apps.Discord and (event.text or ""):find("deploy", 1, true) then
    log.info(event.title)
  end
end)
```

Select Notification received in Flow and enable the flow. Enable Android notification access separately and grant Notification events to this flow. `event.type` is a registered event symbol; `event.time` is epoch milliseconds. Notification events include `app` (nil for undiscovered packages), raw `package` as an escape hatch, `title` and `text`. Self-notifications are excluded to prevent feedback loops. Notification updates with the same Android key/post time are coalesced. Android can redact sensitive notification contents.

Charger events supply `type` and `time`; `device.battery()` supplies current state. The enabled foreground monitor observes them with the editor/activity closed; Android force-stop still stops monitoring. The current delivery is also available as `event` or `events.current()` for visual workflows and top-level Lua. Scheduled events use `events.types.Scheduled` and WorkManager. Manual Run always delivers `events.types.Manual`; it does not pretend to deliver the configured trigger. That distinction makes tests and logs meaningful.

## Endpoint profiles

Create/edit JSON under Settings → Endpoint profiles:

```json
{
  "schema": 1,
  "name": "MyService",
  "description": "Reusable HTTPS operation",
  "url": "https://httpbin.org/post",
  "method": "POST",
  "secret": "my_api_key",
  "headers": {"Accept": "application/json"}
}
```

Store the value of `my_api_key` in Settings → Secrets. Grant both Network and Secrets, then:

```lua
local result = http.request({
  endpoint = endpoints.MyService,
  body = {message = "Hello"},
  contentType = http.ContentType.JSON
})
log.info(result.status)
```

A `secret` name configures bearer authentication. Caller options override profile method/URL and may supply query, headers and body. Secret-backed requests need Secrets even if the profile supplies the reference. Built-in profile validation rejects embedded URL credentials and common credential headers. Do not put credentials in custom headers or URLs. Profiles currently represent one named operation each, not a complete imported OpenAPI service.

Only HTTPS is permitted. Redirects and implicit retries are disabled, including for writes. Request/response payload limits are 1 MB; call timeout is 1–20 seconds within the overall run deadline. JSON, form and text request bodies are supported. JSON response parsing follows content type; malformed JSON fails the call.

## Applications and symbols

Use `apps.Chrome`, dynamically discovered names, or custom aliases from Settings. `apps.resolve("Chrome")` also accepts a registered canonical package identifier. It returns app symbol, package and installed status. Known uninstalled apps remain discoverable and have `available = false`; launching them fails clearly. Android package visibility means this is launcher-app discovery, not an unrestricted inventory.

`apps.launch` returns `requested = true` after issuing the intent. It cannot establish that another app reached a desired screen; Android may block background activity launches. No universal UI interaction is claimed.

## Local modules

Save a module name/source in Settings → Reusable Lua module, then `require("helpers")`. Only saved Lua source is loaded in the same restricted environment. Binary modules, package search paths, filesystem/process APIs, Java reflection and raw native Android objects are not exposed. SDK functions are the controlled integration boundary.

## Data and errors

Persistent variables are scoped to the automation identifier, with a 128 KB maximum encoded value. Duplicate/import creates a new namespace. Lua tables cross the bridge as bounded JSON-compatible data; cyclic tables, functions and excessive nesting are rejected. Symbolic values serialize as tagged paths and restore to interned symbols. Registered secrets are redacted from persisted diagnostics, including common encoded forms; redaction is not full information-flow tracking. Scripts with Network and Secrets access are trusted to use credentials appropriately.

Saved automations default to a 120-second deadline, configurable from 1 to 600 seconds. Each run also has a limit of 1,000 SDK calls, 500 log calls, depth 24, 4,096 entries per bridge table and a 16 MB soft Lua heap check at instruction hooks. `time.sleep` pauses one worker, at most 300 seconds within the run deadline. Instruction hooks interrupt Lua loops. Native C library work is not preempted inside a single long C call; these limits are not a hardened hostile-code container. Review imported code before granting sensitive capabilities.

## Completion and diagnostics

Completion uses the current namespace and registered expected symbolic type for event arguments and option fields. Descriptions include signatures and parameter information. Reference pages are generated from the same metadata. Static diagnostics check detectable registered-name, enum and literal-options mistakes; they do not prove arbitrary Lua dataflow correct. The Check control invokes the real native Lua compiler. Runtime validation remains authoritative for dynamic arguments and permissions.

## Shared persistent values

Create named typed values in Data. Names are stable Lua identifiers; values persist across automations and restarts. Grant Shared data access, then use:

```lua
local count = data.get(data.keys.Counter)
log.info(data.increment(data.keys.Counter, 1))
data.set(data.keys.Status, "Ready")
```

Declared types are enforced. Array tables normalize correctly, including empty arrays. Private storage remains scoped to the automation and is now browsable in Data; `storage.keys()`, `storage.delete(key)` and transactional `storage.increment(key, amount)` are also registered.

## System providers

Tools exposes setup for Android special access and Shizuku. Use native `audio`, `device`, `system`, `apps`, `notifications` APIs where permitted. Optional `ui` operations require accessibility enablement plus UI control access. Optional `shizuku` operations require a running/authorized provider and that automation's Shizuku grant. See the generated signatures for exact arguments and which results are verified versus merely requested. `shizuku.launchApp(apps.Chrome)` is the explicit privileged launch alternative when Android restricts ordinary background launches.
