# AndHook

[![CI](https://github.com/ttwyce/AndHook/actions/workflows/ci.yml/badge.svg)](https://github.com/ttwyce/AndHook/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/ttwyce/AndHook?sort=semver)](https://github.com/ttwyce/AndHook/releases)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
![Platform](https://img.shields.io/badge/Android-8.0%2B%20%C2%B7%20arm64--v8a-3DDC84)
![Flutter](https://img.shields.io/badge/UI-Flutter-02569B)

**AndHook** 是面向 Android 平台的 Frida 能力管理与动态分析工作台，提供配置化 Java Hook、跨应用 Frida 脚本管理、双注入源、详细崩溃/退出审计、会话日志、内存 DEX 脱壳以及内置 MCP 控制面。

当前版本：**v0.2.28** · 设计文档：[docs/DESIGN.md](docs/DESIGN.md) · MCP 参考：[docs/MCP.md](docs/MCP.md) · 更新记录：[CHANGELOG.md](CHANGELOG.md)

## 目录

- [主要能力](#主要能力)
- [系统架构](#系统架构)
- [安装与使用](#安装与使用)
- [MCP 控制面](#mcp-控制面)
- [环境与构建](#环境与构建)
- [测试与质量](#测试与质量)
- [项目结构](#项目结构)
- [安全与合规](#安全与合规)
- [文档与反馈](#文档与反馈)
- [许可证](#许可证)

## 主要能力

### 应用管理与注入

- 应用列表展示已安装应用及其图标，支持搜索、仅看已配置、仅看运行中；已启用应用优先排序。
- 支持外接 frida-server（默认 `127.0.0.1:8848`）与内置 frida-server（默认 `27042`，需要 Root）两种注入源。
- 应用详情提供 Hook、脚本、扩展、记录、日志五个 Tab，支持注入、断开、重启、自动挂载、注入时机（延迟 0–300 秒与进程名过滤）等操作。
- 返回键防误触：首页再次按下返回键才退出，其他主 Tab 返回首页；可在设置中关闭。

### Hook 配置与脚本工作台

- **Hook 配置**：12 字段 `HookConfig` 模型、11 种 Hook 模式、值语法校验，保存后自动生成 Frida JavaScript，并支持从 Smali 或 DEX 方法快速创建 Hook。
- **脚本工作台**：跨应用统一管理 Frida 脚本，单次聚合加载应用与脚本状态，支持按状态（全部 / 有问题 / 运行中 / 已停用）、应用、脚本名、包名筛选；问题脚本优先展示。
- **脚本操作**：新建、模板新建、文件/剪贴板导入、编辑、重命名、启用/停用、热重载、复制代码、查看日志、删除；新建与导入会自动选择当前已注入或最近更新的应用。
- **编辑器辅助**：保存前进行 JS 语法预检；支持一键试跑未保存代码并在真实目标中捕获日志与错误。
- **生成脚本**：Hook 配置生成的 `__generated__.js` 作为只读生成物单独折叠展示，并支持查看、复制与查看日志。

### 扩展能力

- 元数据驱动的扩展开关集合，覆盖 Base64、MessageDigest、HMAC、Cipher、Toast/Dialog/Signature 记录、签名伪装、剪贴板过滤、退出配置、文件监控、VPN 检测与 ADB 拦截等，并编译进生成的 Hook 脚本。

### 记录与全局审计

- 基于 SQLite 的环形记录存储，支持按包上限与全局上限管理。
- 记录页作为**全局审计中心**：顶部展示未读、CRASH、EXIT、ERROR 摘要；默认筛选 `CRASH,EXIT,ERROR`，并可切换审计 / 全部 / Hook / 扩展 / 网络 / LOG。
- 支持关键字搜索，以及按应用、脚本、时间范围（全部 / 1 小时 / 24 小时 / 7 天）、状态（全部 / 未读 / 已标记）进行高级筛选。
- 记录按日期分组展示；CRASH / EXIT 高亮显示原因摘要，并可深链跳转到对应崩溃会话日志。
- 支持点击自动已读、长按多选批量标已读/标记/删除、按当前筛选导出 JSON/JSONL 并调用系统分享、按当前筛选清空（二次确认）。
- 会话异常断开时写入完整 CRASH / EXIT 审计记录，包含 Frida detach 原因、崩溃摘要与报告、PID、进程名、参数、会话时长、已加载脚本状态与 logcat crash 快照。AndHook 不基于历史崩溃进行熔断或暂停自动注入，避免影响抗调试场景的正常使用。

### 会话日志

- 每次 attach / spawn 创建独立日志会话，记录 PID、进程、起止时间、结束类型与原因、脚本列表及各日志级别计数。
- 日志统一归一化为 `debug` / `info` / `warn` / `error` / `fatal` 五级，并分别配置颜色、图标与徽标。
- 支持按会话、脚本、来源、级别、关键字筛选，游标分页，跟随最新日志，暂停时提示新日志数量，日志详情复制。
- 支持导出 TXT / JSONL 并通过系统分享；支持删除会话、删除筛选结果、清空当前会话或应用日志。日志清理不会影响 CRASH / EXIT 审计记录。
- 应用详情「记录」「日志」Tab 支持顶部布局随列表滑动自动折叠：先收起为紧凑状态条，日志页继续上滑再收起为一行紧凑工具栏；回顶或点击展开即可恢复。

### 内存 DEX 脱壳与 DEX 浏览

- 支持自动识别常见加固特征（梆梆、360、腾讯乐固、爱加密、娜迦、自研/通用），并提供对应脱壳策略选择；梆梆策略为首个增强策略。
- 通过类加载器路径、应用目录及内存区间扫描 DEX，支持损坏 DEX 头修复与校验；结果以批次保存，可在 DEX 浏览器中查看并导出 ZIP。
- 内置纯 Kotlin DEX 解析器与 Smali 解析器，支持类、方法、字段分页浏览，并可从类/方法一键创建 Hook 配置。
- 支持自动脱壳开关（按应用配置，默认关闭），注入成功后可在独立线程执行一次脱壳。

### 网络捕获与诊断

- 内置 OkHttp / HttpURLConnection / URL Hook 生成器，支持响应体分块读取（单条上限 256 KB、500 条记录），并提供 MCP `net_*` 工具。
- 提供软件内日志页面与一键诊断导出：生成脱敏诊断包（设备/版本、Root 与注入状态、应用/进程匹配、近期进程、引擎日志、脚本日志与错误，不包含 MCP Token）并通过系统分享。

### 设置与默认行为

- 设置项涵盖注入源、frida-server 地址与端口、内置服务启停、MCP 端口/局域网/Token/启停/重置、配置导入导出（合并或替换）、设备信息等。
- 可选能力（开机自启、MCP 服务、记录辅助、扩展开关）默认关闭；自动挂载默认开启，但仅作用于用户显式启用的应用，并可在全局关闭。
- 应用配置、脚本、记录、日志均保存在本机应用私有目录，不上传外部服务器。

## 系统架构

```text
┌──────────────────────── Flutter UI (lib/) ────────────────────────┐
│ pages → Riverpod providers → CoreBridge (MethodChannel)           │
└───────────────────────────────┬────────────────────────────────────┘
                                │ invoke(method, args) / event stream
┌─────────────────────────── Kotlin (android/) ─────────────────────┐
│ MainActivity → HookCoreService (foreground service)               │
│ HookFacade ── unified API for UI and MCP (read/write/icon lanes)  │
│  ├─ ServerManager ── external / embedded frida-server             │
│  ├─ RuntimeManager ── target watcher, attach, crash/exit records  │
│  ├─ ScriptManager ── scripts/<pkg>/*.js, templates, prelude       │
│  ├─ HookSource ── JsGenerator + ExtensionJs + NetCaptureJs        │
│  ├─ RecordSink ── records/andhook.db (SQLite) + logs              │
│  └─ McpServer ── McpRouter → McpTools (56 tools), Bearer auth    │
│ FridaEngine → FridaNative (JNI) → libfrida-core.a (static, arm64) │
└───────────────────────────────────────────────────────────────────┘
```

- **frida-core / frida-server 固定版本**：`17.32.1`（客户端与服务端主版本需一致）。JNI 使用薄层 C 封装 `android/app/src/main/cpp/frida_jni.c` 链接 `libfrida-core.a`；`assets/prelude/java_bridge.js` 为 frida-java-bridge IIFE，会在加载用户脚本前注入。
- **本地存储**：`filesDir/config/apps/<pkg>.json`、`config/settings.json`、`scripts/<pkg>/<name>.js`、`records/andhook.db`、`logs/engine-<date>.log`，以及 `/data/local/tmp/andhook/` 下的 Root 运行文件。
- **线程与性能**：HookFacade 按只读、写入、图标通道隔离请求，脚本全量热重载在独立线程按包合并；RuntimeManager 使用不可变快照与细粒度并发结构，避免慢请求阻塞界面与开关操作。
- **安全设计**：MCP 默认仅监听 `127.0.0.1`，使用 48 位十六进制 Bearer Token（常量时间比较，仅返回指纹），认证失败限流（每 IP 每分钟 10 次），请求体上限 1 MB，危险工具要求 `confirm: true`，不提供任意 Shell 工具；应用不内置任何针对特定目标应用的 Hook 配置。

## 安装与使用

1. 从 [Releases](https://github.com/ttwyce/AndHook/releases) 下载最新版本 APK：
   - 正式版：`AndHook-v<version>-arm64-v8a.apk`
   - Debug 版：`AndHook-v<version>-debug-arm64-v8a.apk`，包名带 `.debug` 后缀，可与正式版共存，便于连接调试。
2. 安装前确认设备为 Android 8.0 及以上、arm64-v8a 架构。使用内置 frida-server、进程管理或脱壳能力通常需要 Root 权限；外接 frida-server 模式需保证服务端可达且版本兼容。
3. 首次启动后按需开启模块，默认不会自动启用任何应用或可选服务。
4. 发布包使用项目持久化签名密钥签名（CI Secrets 配置），可直接覆盖升级正式版本。

## MCP 控制面

AndHook 内置本地 [Model Context Protocol](https://modelcontextprotocol.io) 服务，默认监听 `http://127.0.0.1:18082/mcp`，采用 streamable HTTP（JSON-RPC 2.0 over POST），默认仅本机可访问，可在设置中显式开启局域网模式。当前提供 **56 个工具**，覆盖应用与注入、脚本、Hook、扩展、记录与日志、网络捕获、配置导出与诊断。

启用方式：设置 → MCP → 启动服务，复制本地显示的 Token（接口仅返回 SHA-256 指纹，不回传明文）。

```bash
curl -s http://127.0.0.1:18082/mcp \
  -H "Authorization: Bearer $ANDHOOK_MCP_TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"jsonrpc":"2.0","id":1,"method":"tools/list"}'
```

完整传输协议、错误码、工具 schema 与示例见 [docs/MCP.md](docs/MCP.md)。

## 环境与构建

构建环境要求：

- Flutter `3.50.3`（Dart `3.14`）
- JDK `17`
- Android SDK `36`
- Android NDK `28.2.13676358`
- CMake `3.22.1`

```bash
flutter pub get
./scripts/fetch_frida.sh      # 下载并校验 frida-core 17.32.1 与 frida-server（缓存于 .cache/frida）
flutter analyze
flutter test
flutter build apk --release   # 输出 build/app/outputs/flutter-apk/app-release.apk（仅 arm64-v8a）
```

`scripts/fetch_frida.sh` 会将 `frida-core.h`、`libfrida-core.a` 放入 `android/app/src/main/jniLibs/arm64-v8a/`，并将压缩后的 `frida-server-arm64.xz` 放入 `android/app/src/main/assets/frida/`。这些二进制文件已被 `.gitignore` 忽略；如需升级版本，可设置 `FRIDA_VERSION` 及匹配的 `FRIDA_DEVKIT_SHA256` / `FRIDA_SERVER_SHA256`。

### 持续集成与发布

- `.github/workflows/ci.yml`：在推送或 PR 到 `main` 时执行静态分析、Flutter 测试、Kotlin JVM 单元测试与 Debug APK 构建，并上传构建产物。
- `.github/workflows/release.yml`：在推送 `v*` 标签或手动触发时构建正式 APK 与 Debug APK；如配置 `ANDROID_KEYSTORE_BASE64`、`ANDROID_KEY_ALIAS`、`ANDROID_KEY_PASSWORD`、`ANDROID_STORE_PASSWORD` 则使用持久化密钥签名，否则使用调试签名；发布资产包括正式/调试 APK 及对应 `.sha256` 文件。

## 测试与质量

- **Kotlin**：`android/app/src/test` 共 170 个 JVM 单元测试，覆盖 Hook 值语法、Smali 与 JS 生成、扩展 JS、DEX 解析、Frida 兼容性、Root 命令白名单、崩溃/退出记录构建、detach 原因分类、记录 SQL 与查询、会话日志 SQL 与过滤、日志级别归一化与 TXT/JSONL 导出、JS 语法预检、注入延迟与进程名过滤、MCP 协议端到端（初始化、工具列表/调用、401、429 限流、分块传输、413、绑定失败）、诊断脱敏、引擎日志导出与进程匹配。
- **Flutter**：`test` 共 54 个测试，覆盖模型解析、描述符工具、脚本导入、编辑器预检与试跑、应用详情状态/日志筛选/注入时机、会话日志选择/级别筛选/导出、首页与开关交互、事件流与状态刷新、日志页导出、DEX 脱壳与 DEX 浏览器、全局审计中心、脚本工作台、底栏徽标、详情折叠、深链及性能回归。

本地执行：

```bash
flutter analyze
flutter test

# Kotlin JVM 单元测试
cd android && ./gradlew testDebugUnitTest --no-daemon --stacktrace
```

## 项目结构

```text
.
├─ android/                 Kotlin 前台服务、HookFacade、Frida JNI 与原生资源
├─ lib/                     Flutter UI（Riverpod + go_router）
│  ├─ core/                 模型、桥接、状态与公共组件
│  └─ features/             首页、应用详情、脚本、记录、日志、DEX、设置等模块
├─ docs/                    设计文档与 MCP 参考
├─ scripts/                 依赖获取脚本（fetch_frida.sh）
├─ test/                    Flutter 测试
├─ .github/workflows/       CI 与 Release 工作流
├─ CHANGELOG.md             版本更新记录
└─ README.md
```

## 安全与合规

- 本项目仅用于**已获授权的应用测试、安全研究、教学与自有应用调试**。使用者应遵守所在地法律法规及目标应用的服务条款，不得用于未授权的侵入、绕过授权或侵犯他人权益的行为。
- 应用不内置针对特定第三方应用的 Hook 配置或绕过方案；脱壳与 Hook 能力由使用者自行配置和对自有/授权目标使用。
- 所有配置、脚本、记录与日志默认仅保存在本机；诊断导出会脱敏且不包含 MCP Token。
- MCP 默认仅监听回环地址，请仅在可信环境中启用局域网访问并妥善保管 Token。

## 文档与反馈

- 设计文档：[docs/DESIGN.md](docs/DESIGN.md)
- MCP 接口参考：[docs/MCP.md](docs/MCP.md)
- 版本变更：[CHANGELOG.md](CHANGELOG.md)
- 问题反馈与功能建议：请通过 [GitHub Issues](https://github.com/ttwyce/AndHook/issues) 提交，并尽量附带版本号、设备/系统信息、复现步骤与脱敏后的诊断日志。

## 许可证

本项目采用 [GNU General Public License v3.0](LICENSE) 许可证。
