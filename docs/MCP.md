# AndHook MCP Control Plane

AndHook embeds a local [Model Context Protocol](https://modelcontextprotocol.io) server inside the Kotlin foreground service. Every UI action talks to the same `HookFacade` as the MCP tools, so anything you can do in the app can be automated from an MCP client.

- **Version:** `0.2.27`
- **Endpoint:** `http://127.0.0.1:18082/mcp` (default; change port / enable LAN in Settings → MCP)
- **Transport:** streamable HTTP, JSON-RPC 2.0 over `POST /mcp` (stateless; no SSE stream, no `Mcp-Session-Id` required)
- **Protocol versions:** `2025-03-26` (preferred), compatible with `2025-06-18` and `2024-11-05` (negotiated from `initialize.params.protocolVersion`)
- **Auth:** `Authorization: Bearer <48-hex token>`
- **Tools:** 56

## Enabling & token

MCP is enabled by default (`mcpEnabled: true`) and binds to `127.0.0.1` unless LAN mode is turned on (LAN mode binds `0.0.0.0` — only use it on trusted networks).

The Bearer token is a 48-character random hex string generated on first launch and stored locally in `settings.json`. The UI Settings page lets you view/copy it, rotate it (`mcpResetToken`), or paste a custom one. **MCP responses and `mcp_info` only ever return a SHA-256 fingerprint (first 12 hex chars) and counters — never the token.**

In CI/automation, read it from the app's Settings → MCP panel and pass it as `$ANDHOOK_MCP_TOKEN`.

## HTTP surface

| Method | Path | Auth | Behavior |
|---|---|---|---|
| `POST` | `/mcp` | Bearer | JSON-RPC request or batch; returns JSON-RPC response (`application/json`). Notifications → `202 Accepted` with empty body. |
| `GET` | `/mcp` | Bearer | `405 Method Not Allowed` — SSE streaming is not supported; use POST. |
| `DELETE` | `/mcp` | Bearer | `200` stateless session-termination acknowledgement. |
| `OPTIONS` | `/mcp` | — | `204 No Content` (CORS preflight headers). |
| `GET` | `/health` | — | `200 {"status":"ok","version":"0.2.27"}` liveness probe. |

Every response includes `Connection: close`. Limits and protections:

| Condition | Result |
|---|---|
| Missing/invalid Bearer token | `401 Unauthorized` + `WWW-Authenticate: Bearer realm="andhook-mcp"` |
| ≥10 failed auth attempts from one IP within 60 s | `429 Too Many Requests` + `Retry-After: 60` |
| Request body > 1 MiB (`Content-Length` or chunked) | `413 Payload Too Large` |
| Body exceeds read limit while streaming | `413` |
| Unknown path | `404` |
| Port already in use at start | facade returns `CoreException("MCP_BIND_FAILED")`; status shows running=false + last error |

Bodies may be `Content-Length` or `Transfer-Encoding: chunked`. Request `Content-Type` should be `application/json`.

### JSON-RPC methods

| Method | Notes |
|---|---|
| `initialize` | Returns `protocolVersion`, `capabilities` (`tools`, `resources`, `prompts`), `serverInfo {name:"andhook-mcp", version}` and usage `instructions`. Unknown requested versions fall back to `2025-03-26`. |
| `notifications/initialized` (any `notifications/*`) | No response. |
| `ping` | `{}` |
| `tools/list` | `{tools:[{name,title,description,inputSchema}]}` for all 56 tools. |
| `tools/call` | `params: {name, arguments}` → result below. Unknown tool → JSON-RPC `-32602`. |
| `resources/list`, `resources/templates/list`, `prompts/list` | Empty arrays (declared for client compatibility). |
| anything else | `-32601 Method not found` |

JSON-RPC batches (arrays) are supported; `notifications/*` inside a batch are dropped. Standard error codes: `-32700` parse error, `-32600` invalid request, `-32601` method not found, `-32602` invalid params, `-32603` internal error.

### Tool result envelope

Successful `tools/call` returns:

```json
{
  "jsonrpc": "2.0",
  "id": 1,
  "result": {
    "content": [{"type": "text", "text": "{\"ok\":true,\"data\":…}"}],
    "structuredContent": {"ok": true, "data": {"...": "..."}},
    "isError": false
  }
}
```

Failures are **not** JSON-RPC errors — they are returned as a result with `isError: true` and an envelope:

```json
{
  "ok": false,
  "error": {"code": "INVALID_ARGUMENT", "message": "pkg is required", "hint": "…"}
}
```

Common envelope error codes: `INVALID_ARGUMENT` (schema validation: required / type / min / max / enum), `NOT_FOUND`, `CONFIRM_REQUIRED`, `TOO_MANY_AFFECTED`, `APP_NOT_FOUND`, `SU_UNAVAILABLE`, `EMBEDDED_ASSET_MISSING`, `MCP_BIND_FAILED`, `INTERNAL`.

- **Dangerous tools** require `confirm: true`: `script_delete`, `record_clear`, `config_import` with `mode: "replace"`. `script_test_run` loads code temporarily on the live target and unloads it immediately after the observation window; it never persists the script.
- **Bounded delete**: `record_delete` with ids > 500 or a filter hitting more than `maxAffected` (default 500, max 500) fails with `TOO_MANY_AFFECTED`.
- **Pagination**: list tools return `items`, `total`, `hasMore` and the appropriate cursor (`nextAfterId` for records, `nextBeforeId` for logs where applicable). Record cursors: `beforeId` = id < N (older, default DESC order); `afterId` = id > N (forward).

## Example session

```bash
TOKEN=... # from Settings → MCP
URL=http://127.0.0.1:18082/mcp

# 1. initialize
curl -s $URL -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -d '{
  "jsonrpc":"2.0","id":1,"method":"initialize",
  "params":{"protocolVersion":"2025-03-26","capabilities":{},"clientInfo":{"name":"curl","version":"1"}}}'

# 2. list tools
curl -s $URL -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -d '{
  "jsonrpc":"2.0","id":2,"method":"tools/list"}'

# 3. list installed apps
curl -s $URL -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -d '{
  "jsonrpc":"2.0","id":3,"method":"tools/call",
  "params":{"name":"app_list","arguments":{"query":"settings"}}}'

# 4. add a hook config (JS is generated automatically)
curl -s $URL -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -d '{
  "jsonrpc":"2.0","id":4,"method":"tools/call",
  "params":{"name":"hook_add","arguments":{"pkg":"com.example.app","config":{
    "className":"com.example.app.MainActivity","methodName":"onCreate",
    "mode":"before","results":"String"}}}}'

# 5. enable the app (triggers attach when frida-server is connected)
curl -s $URL -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -d '{
  "jsonrpc":"2.0","id":5,"method":"tools/call",
  "params":{"name":"app_set_enabled","arguments":{"pkg":"com.example.app","enabled":true}}}'
```

## Tool reference (56)

Params are passed as `arguments`. Paths and types below mirror each tool's `inputSchema`; use `tools/list` for the authoritative machine-readable schema.

### A. Server & device (7)

| Tool | Description | Key arguments |
|---|---|---|
| `server_status` | Service/engine versions, injection source connection, injected apps, MCP status | — |
| `server_start` | Start/switch injection source and connect | `mode: "external" \| "embedded"` |
| `server_stop` | Disconnect frida-server and detach all sessions | — |
| `embedded_status` | Built-in frida-server state / pid / port / version | — |
| `embedded_start` | Start built-in frida-server (needs `su`) | `port?` |
| `embedded_stop` | Stop built-in frida-server | — |
| `device_info` | Device model, Android version, ABI, root/`su` availability | — |

### B. Apps & injection (9)

| Tool | Description | Key arguments |
|---|---|---|
| `app_list` | Installed apps with label, version, configured/enabled/injected state, pid (icons omitted) | `query?`, `onlyConfigured?`, `limit?` (default 20, max 100), `offset?` |
| `app_get` | One app's `AppConfig` + runtime state + scripts | `pkg` |
| `app_set_enabled` | Master switch; enabling attaches (or waits `injectDelaySec` when configured), disabling detaches & unloads | `pkg`, `enabled` |
| `app_set_auto_attach` | Auto re-attach on process start/restart | `pkg`, `enabled` |
| `app_set_inject_timing` | Per-app injection timing: auto-attach delay seconds (0–300) and optional process-name filter (comma-separated, `*` wildcard; empty = default package match) | `pkg`, `delaySec?`, `processFilter?` |
| `app_attach` | Attach to the target process now | `pkg` |
| `app_detach` | Detach all sessions of the package | `pkg` |
| `app_relaunch` | force-stop then relaunch (prefers root shell) | `pkg` |
| `app_pid` | Main + child PIDs of the package | `pkg` |

### C. Scripts (10)

| Tool | Description | Key arguments |
|---|---|---|
| `script_list` | Scripts for an app incl. generated script status | `pkg` |
| `script_get` | Full script source (`__generated__.js` returns generated JS) | `pkg`, `name` |
| `script_import` | Create or update a script; hot-reloads when enabled (UI: 应用详情脚本标签 / 脚本仓库 → 导入，支持系统文件选择多选与剪贴板) | `pkg`, `name`, `code`, `enabled?` |
| `script_delete` | Delete a script — **requires `confirm: true`** | `pkg`, `name`, `confirm` |
| `script_set_enabled` | Enable (load) / disable (unload) without restarting target | `pkg`, `name`, `enabled` |
| `script_reload` | Reload all scripts or one script | `pkg`, `name?` |
| `script_check` | Static JS pre-flight check (brackets, strings/templates/comments/regex, line/column) | `code` |
| `script_test_run` | One-shot trial run on live target sessions without saving; captures logs/errors, requires no manual save | `pkg`, `code`, `name?`, `holdMs?` |
| `script_status` | Per-script runtime state: status, loaded PIDs, last error, log/record counters, last log | `pkg`, `name?` |
| `script_templates` | Built-in templates (empty / Java / Native / SSL pinning) | — |

### D. Hooks (7)

| Tool | Description | Key arguments |
|---|---|---|
| `hook_list` | List `HookConfig`s for an app | `pkg` |
| `hook_get` | Read one `HookConfig` | `pkg`, `id` |
| `hook_add` | Add a `HookConfig` (returns new id; regenerates JS) | `pkg`, `config` |
| `hook_update` | Patch a `HookConfig` | `pkg`, `id`, `config` |
| `hook_delete` | Delete a `HookConfig` | `pkg`, `id` |
| `hook_toggle` | Enable/disable one `HookConfig` | `pkg`, `id`, `enabled` |
| `hook_export_js` | Export generated Frida JS (one hook or all) | `pkg`, `id?` |

### E. Extensions (3)

| Tool | Description | Key arguments |
|---|---|---|
| `extension_get` | Read normalized `ExtensionConfig` + catalog metadata + generated JS | `pkg` |
| `extension_patch` | Deep-merge patch into `ExtensionConfig` | `pkg`, `patch` |
| `extension_options` | Catalog metadata (key, group, title, description, implemented, default) | — |

### F. Records & logs (11)

| Tool | Description | Key arguments |
|---|---|---|
| `record_list` | Record summaries (filters + cursors) | `pkg?`, `type?`, `keyword?`, `script?`, `since?`, `beforeId?`, `afterId?`, `limit?` (≤100) |
| `record_get` | Full record detail (params/result/stack/extra) | `id` |
| `record_stats` | Counts by package / type / marked, DB size | `pkg?` |
| `record_set_state` | Batch set `read` / `marked` | `ids[]`, `field: "read"\|"marked"`, `value` |
| `record_delete` | Delete by ids or by filter, bounded to 500 per call | `ids?` or `pkg?`/`type?`/`beforeId?`, `maxAffected?` |
| `record_clear` | Clear records — **requires `confirm: true`** | `pkg?`, `confirm` |
| `log_list` | Session/script/engine logs, newest first; `total` ignores the `beforeId` cursor. Returns `items`, `total`, `hasMore` | `pkg?`, `sessionId?`, `script?`, `source?` (`session`\|`script`\|`engine`), `level?` (`debug`\|`info`\|`warn`\|`error`\|`fatal`), `keyword?`, `since?`, `beforeId?`, `limit?` (default 20, max 100) |
| `log_sessions` | Injection sessions for an app: PID, process, start/end time, end type/reason, crash record id, scripts and per-level counts; includes a synthetic `id:0` legacy bucket | `pkg`, `limit?` (default 50, max 500) |
| `log_export` | Export a session or filtered app logs as TXT or JSONL text; never opens the system share sheet from MCP (`share:false`) | `pkg`, `sessionId?`, `script?`, `source?`, `level?`, `keyword?`, `format?` (`txt`\|`jsonl`) |
| `log_delete` | Delete logs by app/session/filter or ids — **requires `confirm: true`**; does not touch `CRASH`/`EXIT` records | `pkg`, `sessionId?`, `script?`, `source?`, `level?`, `keyword?`, `beforeId?`, `ids?`, `confirm` |
| `log_session_delete` | Delete a finished session and its logs — **requires `confirm: true`**; running sessions are rejected and `CRASH`/`EXIT` records are untouched | `pkg`, `sessionId`, `confirm` |

### G. Network capture (4)

| Tool | Description | Key arguments |
|---|---|---|
| `net_capture_start` | Enable built-in network hook collector (OkHttp / HttpURLConnection / URL) | `pkg` |
| `net_capture_stop` | Stop collector for one app or all | `pkg?` |
| `net_list` | Captured traffic list (`sessionId` is the package name), `afterId` cursor | `sessionId`, `afterId?`, `limit?` |
| `net_body` | Chunked body read via `offset`/`length` | `id`, `offset?`, `length?` |

### H. Config, export & MCP info (4)

| Tool | Description | Key arguments |
|---|---|---|
| `config_export` | Export JSON config (one package or all) | `pkg?` |
| `config_import` | Import JSON config (`replace` needs **`confirm: true`**) | `json`, `mode: "merge"\|"replace"`, `confirm?` |
| `record_export` | Export records to a JSON/JSONL file, returns path + sha/size/count | `pkg?`, `format: "json"\|"jsonl"`, `limit?` |
| `mcp_info` | MCP version, token fingerprint, port, tool count, request counters, protocol versions | — |

### I. Diagnostics (1)

| Tool | Description | Key arguments |
|---|---|---|
| `diag_run` | Run a diagnostic check | `check: "server"\|"su"\|"frida_version"\|"conflicts"` |

## Notes & limitations

- **Stateless transport:** each `POST /mcp` is independent. There is no server-initiated SSE stream, no `Mcp-Session-Id`, and no sampling/roots support (clients should treat `capabilities.resources/prompts` as empty).
- **No arbitrary shell tool.** Root operations are restricted to a fixed whitelist in `RootCommands` (frida-server start/stop, force-stop/start app, chmod, ps, dumpsys).
- **`server_start` with `mode: "embedded"`** requires root and the bundled `frida-server-arm64.xz` asset (present in release builds produced by `scripts/fetch_frida.sh`).
- **Token rotation** invalidates existing clients immediately. Prefer keeping LAN mode off; if you need remote access, tunnel the loopback port (e.g. `adb forward tcp:18082 tcp:18082`).
