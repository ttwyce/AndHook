# AndHook

> Android **Frida capability manager** — config-driven hooks, Frida script repository, dual injection sources, persistence, and a **built-in MCP control plane**.
> Flutter UI · Kotlin engine (frida-core via JNI) · GitHub Actions builds.

## Status

🚧 **Design stage** — see [`docs/DESIGN.md`](docs/DESIGN.md) (v0.2).

## What it is

| | SimpleHook | AndHook |
|---|---|---|
| Config-driven Java hooks | ✅ | ✅ (same 12-field config, 11 modes) |
| Extension switches (crypto / dialogs / env / …) | ✅ | ✅ (aligned, subset in v1) |
| Native hooks | ❌ | ✅ Frida scripts |
| Frida script management | ❌ (export only) | ✅ multi-script repo, hot reload, logs |
| Injection source | LSPosed framework | external frida-server / built-in frida-server |
| Persistence | framework scope | + auto re-attach, fuse, boot autostart |
| **MCP control plane** | ❌ | ✅ built-in streamable-http MCP (~42 tools) |
| UI | Kotlin + Compose | **Flutter** |

## Architecture

- **Flutter** — UI only (Riverpod, go_router, freezed).
- **Kotlin foreground service** — engine: `FridaEngine` (JNI → `libfrida-core.so`), `ServerManager` (external / built-in frida-server), `TargetWatcher`, `ScriptManager`, `RecordSink` (SQLite), `McpServer` (streamable-http, Bearer, `127.0.0.1:18082/mcp`).
- **MCP** — every UI action has a tool; every tool mutates the same `HookFacade`. See `docs/DESIGN.md` §5 for the full tool surface.

## Build

GitHub Actions builds release APKs on push of tags like `v1.0.0`. See `.github/workflows/release.yml`.

## License

Apache-2.0
