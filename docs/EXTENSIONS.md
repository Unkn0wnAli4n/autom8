# Declarative extensions, SDK 1

Settings → Declarative extension validates and installs a JSON manifest into the local extension table. Compatibility must be explicit:

```json
{
  "schema": 1,
  "sdk": 1,
  "name": "Kitchen",
  "values": [
    {"name": "Ready", "id": "ready", "description": "Cooking is complete"},
    {"name": "Waiting", "id": "waiting", "description": "Waiting for the timer"}
  ]
}
```

This exposes `extensions.Kitchen.Ready` and `extensions.Kitchen.Waiting` to Lua and the library/completion systems. Values are immutable symbols, not snippets. SDK and manifest schema mismatches fail validation. Names must be Lua identifiers; duplicates and collisions fail; imports are bounded to 128 KB and 200 values. Installing a declarative extension grants no sensitive access.

Endpoint profiles use a separate versioned document format in Settings → Endpoint profiles; see [SDK conventions](SDK.md). Local reusable source modules use the same sandbox and grants as their calling automation.

## Adding built-in capabilities as a developer

1. Register a `Capability` and parameter definitions in `Registry.builtins()` (or a future trusted provider registrar). Use `symbol:Namespace` types for finite/discoverable options and a named capability grant where needed.
2. Implement its host dispatch in `LuaEngine`; the central validator must run before the host operation. Return JSON-compatible values; return symbols as `{"__symbol": "namespace.Name"}`. Throw understandable errors instead of fake successful responses.
3. Add runtime and registry coverage for valid arguments, incorrect symbols, unavailable capabilities and permission denial.
4. The existing Lua-wrapper generator, editor completion, reference UI, signature hints, runtime type validation and documentation exporter consume the registration automatically. Do not maintain parallel signature lists.

Executable third-party plugins, new native host handlers, dynamic event-source adapters and provider adapters are architectural follow-up work, not a working marketplace or public binary ABI. SDK 1 only accepts the declarative extension format above and sandboxed local Lua modules. The user-facing extension editor currently supports paste/edit/save; standalone extension package import/export is not yet implemented. Automation JSON import/export works through Android's document picker.
