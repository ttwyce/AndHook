# AndHook

> Android **Frida capability manager** — config-driven Java hooks, a hot-reloadable Frida script repository, dual injection sources, persistent records, and a **built-in MCP control plane**.
> Flutter UI · Kotlin foreground-service engine (frida-core 17.32.1 via JNI) · GitHub Actions builds.

Version **v0.2.28** · design doc: [`docs/DESIGN.md`](docs/DESIGN.md) · MCP reference: [`docs/MCP.md`](docs/MCP.md) · changes: [`CHANGELOG.md`](CHANGELOG.md)

## What it is

| | SimpleHook | AndHook |
|---|---|---|
| Config-driven Java hooks | ✅ | ✅ (same 12-field config, 11 modes) |
| Extension switches (crypto / dialogs / env / …) | ✅ | ✅ (catalog-driven, subset implemented in v0.2) |
| Native hooks | ❌ | ✅ Frida scripts |
| Frida script management | ❌ (export only) | ✅ multi-script repo, templates, file/clipboard import, hot reload, logs |
| Injection source | LSPosed framework | external frida-server (default `127.0.0.1:8848`) / built-in frida-server (`27042`, needs root) |
| Persistence | framework scope | ✅ per-app JSON config, auto-attach, crash/exit audit records, boot autostart |
| **MCP control plane** | ❌ | ✅ built-in streamable-http MCP, **56 tools**, `http://127.0.0.1:18082/mcp` |
| UI | Kotlin + Compose | **Flutter** (Riverpod + go_router) |

## Feature map

- **Home** — installed-app list with real app icons (search / only-configured / only-running; enabled apps sorted to the top), global enable switch, engine status card with **Root activation status** (su detection, authorization state, Magisk/KernelSU/APatch manager, one-tap re-check), add app by package name.
- **Back-key guard** — system Back on the Home tab only exits after a second press within 2 seconds (first press shows “再按一次返回键退出 AndHook”); Back on 记录 / 脚本 / 设置 returns to Home instead of exiting. Sub-pages keep normal Back navigation. Toggle **返回键防误触** in Settings → Behavior (on by default) restores immediate exit when off.
- **App detail** — 5 tabs: Hooks · Scripts · Extensions · Records · Logs; attach / detach / relaunch / auto-attach; **注入时机** settings (auto-attach delay 0–300 s and optional process-name filter with `*` wildcard); per-script **运行状态** (运行中 / 未加载 / 加载失败 / 运行报错, PID, last error, log & record counters), one-tap **查看日志**, and a **session-oriented Logs tab**: every attach/spawn opens a log session with PID, process, start/end time, end type (`RUNNING/EXIT/CRASH/DETACHED/SERVICE_RESTART`), scripts and level counts; legacy rows (`session_id=0`) appear in a “历史日志（未关联会话）” bucket. Logs use five normalized levels (`debug/info/warn/error/fatal`) with distinct colors, icons and badges; filter by session, script, source, level and keyword; follow new logs or pause with an unseen counter; open log detail; export the selected session or filtered/all logs as TXT or JSONL through the system share sheet; delete a session or filtered logs, or clear an app's logs (running sessions stay selectable, and `CRASH/EXIT` records are never deleted). On the **记录** and **日志** tabs the top layout **collapses while scrolling**: the status/action card shrinks into a compact status bar (tap 展开 to restore), and the Logs toolbar collapses into a one-row compact toolbar with session/level/search/filter/follow/more; scroll back to top or tap expand to restore. Deep links support `/app/<pkg>?tab=records|logs&script=<name>&crashRecordId=<id>`.
- **Hook editor** — 12-field `HookConfig`, 11 hook modes, value syntax (`string/int/boolean/null/class(...)`), validation, save → auto generate JS.
- **Script workbench** — one flat, cross-app view of every user script backed by a single `scriptOverview` request: stats/filter chips (全部 / 有问题 / 运行中 / 已停用), search by script/app/package, app filter chips, issue-first ordering, inline enable switch, per-script menu (编辑 / 热重载 / 查看日志 / 复制代码 / 删除), inline error/last-log/PID/counters, and a collapsed **自动生成的脚本** section for `__generated__.js`. New/import/template actions auto-select the currently injected app or the most recently updated app instead of asking for a package first; built-in templates, file/clipboard import, hot reload and per-script enable remain. Bottom-nav badge shows failed-script count.
- **Script editor checks** — **语法预检** (dependency-free JS scanner for unbalanced brackets / unterminated strings, templates, comments, regex with line & column; save warns on failure with override) and **一键试跑** (temporarily loads unsaved editor code into the live target, attaches first if needed, captures console/send/runtime errors for ~0.7 s and unloads without saving).
- **Extension catalog** — metadata-driven switches (base64, messageDigest, hmac, cipher, recordToast/Dialog/Signature, guiseSign, filterClipboard, exitConfig, fileMonitor, detectVpn, blockAdb) compiled into the generated JS.
- **Records & global audit center** — SQLite ring buffer (per-package cap + global cap). The 记录 tab is a **global audit center**: summary strip (未读 / CRASH / EXIT / ERROR), default 审计 filter (`CRASH,EXIT,ERROR`), quick chips (审计/全部/Hook/扩展/网络/LOG), keyword search, advanced filters (app / script / 1h·24h·7d / unread·marked), date-grouped cards with highlighted crash/exit reasons and **查看会话日志** deep links, tap-to-read detail, long-press multi-select batch read/mark/delete, filtered JSON/JSONL export via the system share sheet, and filtered clear with confirmation. The bottom-nav 记录 icon shows an unread audit badge. **CRASH / EXIT audit records**: every unexpected session detach writes a dedicated `CRASH` or `EXIT` record + engine log with Frida detach reason, crash summary/report/PID/process name/parameters, session uptime, scripts loaded before the crash and their age/last error, best-effort target-alive check, and `logcat -b crash` snapshot. There is **no fuse / circuit breaker** and no crash-based pause: hooking anti-debug apps crashes regularly, so injection is never blocked by crash history.
- **Memory DEX dump (脱壳)** — App detail **脱壳** entry (also from DEX Browser's app bar): ensures the target is injected, then collects DEX files still present in `BaseDexClassLoader` paths and scans readable memory ranges (`Process.enumerateRanges` + chunked `Memory.scanSync`) for standard DEX magic (`dex\n035`–`041`). A second deep-search pass looks for DEX headers whose magic was wiped or damaged by a packer (header-size + endian signature), attempts header repair (magic, file size, endian tag, table offsets, SHA-1/Adler-32), and validates everything with `DexParser`. Injects the Java-bridge prelude into the dump script so classloader path discovery works on Frida 17, also enumerates custom `BaseDexClassLoader` subclasses, scans the app's own files/cache dirs for decrypted `*.dex` files and mapped `.dex` mappings, retries damaged Bangcle hits through `DexHeaderRepair`, and caps each scan range at 16 GB within a 40 s scan budget (partial results are still saved on timeout). DEX bytes stream back as binary Frida messages; limits are 50 DEX / 128 MB per run, 64 MB per DEX; up to 8 batches are stored per app. Dumped DEX files open in the DEX Browser (search classes, one-tap Hook creation) and a batch can be exported/share as a ZIP. UI shows a result summary even for zero-result runs, and full scan stats are written to the in-app log. **Packer profiles (脱壳分类)**: the dump page auto-detects common packers from APK libs/Manifest (`libDexHelper.so` / `libSecShell.so` → 梆梆, `libjiagu*` → 360, `libshell*`/`libtup.so` → 腾讯乐固, `libexecmain.so`/`ijiami.*` → 爱加密, `libchaosvmp.so`/`libddog.so` → 娜迦) and lets the user pick 自动 / 梆梆 / 360 / 腾讯乐固 / 爱加密 / 娜迦 / 自研; the Bangcle profile (first enhanced profile) prioritizes anonymous/memfd/`.vdex`/`.odex`/app-data ranges, adds a 48 s budget and a corrupted-magic pass (`dex\n`, catches wiped version bytes), and flags suspected shell DEX files and methods whose code was extracted (`code_off=0`).
- **DEX browser & Smali** — pure-Kotlin `classes*.dex` parser (classes / methods / fields, paging), smali text parser, one-tap "create hook" from a class/method.
- **Network capture** — built-in OkHttp / HttpURLConnection / URL hook generator, body chunked read (256 KB cap, 500 entries), MCP `net_*` tools.
- **Settings** — injection source, frida-server host/port, embedded server (start/stop), MCP port/LAN/token/start/stop/rotate, diagnostics, config export/import (merge | replace), device info. Optional features (boot start, MCP server, record helpers, extension switches) are **off by default**; **auto-attach is on by default but only acts on apps you explicitly enable** (and can be turned off globally). Existing installs are migrated once.
- **In-app logs & diagnostics export** — a dedicated **软件内日志** page (home bug icon + Settings → Tools) shows engine logs with the same five-level colors/badges and has a one-tap **一键导出并分享** button that builds a redacted diagnostics bundle (device/version, root/injection status, diagnostics, app/process matching, recent processes, engine logs, script logs and errors — **no MCP token**) and opens the Android share sheet.
- **Stable release signing** — CI signs release APKs with a persistent project keystore from GitHub Actions secrets (`ANDROID_KEYSTORE_BASE64`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`, `ANDROID_STORE_PASSWORD`), so newer builds install directly over older ones without uninstalling.
- **Defaults** — no auto-start / MCP / recording helpers / extension switches unless explicitly enabled; auto-attach only targets explicitly enabled apps.

## Architecture

```
┌──────────────────────── Flutter UI (lib/) ────────────────────────┐
│ pages → Riverpod providers → CoreBridge (MethodChannel)           │
└───────────────────────────────┬────────────────────────────────────┘
                                │  invoke(method, args) / event stream
┌─────────────────────────── Kotlin (android/) ─────────────────────┐
│ MainActivity → HookCoreService (foreground)                       │
│ HookFacade ── single serialized mutation/query API for UI + MCP   │
│  ├─ ServerManager ── external / embedded frida-server (su+xz)     │
│  ├─ RuntimeManager ── TargetWatcher polling, attach, crash records│
│  ├─ ScriptManager ── scripts/<pkg>/*.js, templates, prelude       │
│  ├─ HookSource ── JsGenerator + ExtensionJs + NetCaptureJs        │
│  ├─ RecordSink ── records/andhook.db (SQLite) + logs              │
│  └─ McpServer ── McpRouter → McpTools (56 tools), Bearer, 127.0.0.1│
│ FridaEngine → FridaNative (JNI) → libfrida-core.a (static, arm64) │
└───────────────────────────────────────────────────────────────────┘
```

- **frida-core / frida-server are pinned to `17.32.1`** (client/server major must match). JNI is a thin C shim (`android/app/src/main/cpp/frida_jni.c`) linked against `libfrida-core.a`; `assets/prelude/java_bridge.js` is the frida-java-bridge IIFE prepended to scripts.
- **Storage** (all local, nothing uploaded): `filesDir/config/apps/<pkg>.json`, `config/settings.json`, `scripts/<pkg>/<name>.js`, `records/andhook.db`, `logs/engine-<date>.log`, root files under `/data/local/tmp/andhook/`.
- **Security**: engines serialize per package; MCP listens on `127.0.0.1` only by default, 48-hex Bearer token (constant-time compare, fingerprint only in status), auth failure rate-limit (10/min/IP → 429), 1 MB body cap, dangerous tools require `confirm: true`, no arbitrary shell tool. The app ships **no** target-specific hook configs.

## Build

Requirements: Flutter 3.50.3 (Dart 3.14), JDK 17, Android SDK 36, NDK `28.2.13676358`, CMake `3.22.1` (all preinstalled on the CI runners).

```bash
flutter pub get
./scripts/fetch_frida.sh      # downloads + SHA-256 verifies frida-core 17.32.1 devkit & frida-server (cached in .cache/frida)
flutter analyze
flutter test
flutter build apk --release   # → build/app/outputs/flutter-apk/app-release.apk (arm64-v8a only)
```

`scripts/fetch_frida.sh` places `frida-core.h` + `libfrida-core.a` into `android/app/src/main/jniLibs/arm64-v8a/` and the compressed `frida-server-arm64.xz` into `android/app/src/main/assets/frida/`. These binaries are gitignored; override `FRIDA_VERSION` with matching `FRIDA_DEVKIT_SHA256` / `FRIDA_SERVER_SHA256` to bump.

### CI & releases

- `.github/workflows/ci.yml` — on push/PR to `main`: analyze, Flutter tests, debug APK build (compiles Kotlin + JNI), Kotlin JVM unit tests, uploads debug APK.
- `.github/workflows/release.yml` — on tag `v*` (or manual dispatch): builds release APK, signs with secrets `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`, `ANDROID_STORE_PASSWORD` when present (otherwise debug signing), builds a debug APK as well, and publishes a GitHub Release with `AndHook-<tag>-arm64-v8a.apk` and `AndHook-<tag>-debug-arm64-v8a.apk` (plus `.sha256` files). The debug build uses application id `com.andhook.app.debug` and label **AndHook Debug**, so it can be installed side by side with the release build for on-device debugging.

## MCP quick start

1. Settings → MCP → start server (enabled by default on `127.0.0.1:18082`); copy the token from Settings (only shown locally; the API returns just a fingerprint).
2. Call it:

```bash
curl -s http://127.0.0.1:18082/mcp \
  -H "Authorization: Bearer $ANDHOOK_MCP_TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"jsonrpc":"2.0","id":1,"method":"tools/list"}'
```

Full transport, error codes, tool schemas and examples: [`docs/MCP.md`](docs/MCP.md).

## Tests

- **Kotlin** (`android/app/src/test`, 170 JVM tests): hook value syntax / Smali / JS generation / extension JS / DEX parser / Frida compat / root commands / crash & exit record builder / detach reason classification / record SQL / record query / session log SQL & filtering / log level normalization & TXT/JSONL export / script log / JS syntax pre-check / injection delay & process-name filter matching / MCP protocol (real socket end-to-end: initialize, tools/list, tools/call, 401, 429 rate-limit, chunked, 413, bind failure) / diagnostics report redaction / engine log export / UID+label process matching for renamed app processes.
- **Flutter** (`test`, 54 tests): model parsing, descriptor helpers, script import helpers, editor pre-check/test-run & app-detail status/log-filter/timing widgets, session log session-picker/level-filter/export widget test, HomePage widget test with a fake bridge, enabled-apps-first ordering, shared event stream identity, status-triggered reload, LogsPage export action, DEX dump/browser pages, global audit center / script workbench / nav badges / app-detail collapse and deep links (`workbench_test.dart`), and performance/UI regressions.

## License

Apache-2.0
