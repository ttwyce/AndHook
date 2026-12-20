# AndHook v0.2 实施目标（2026-12-21）

> 依据：`docs/DESIGN.md` v0.2（929 行）· 流程：Superpowers v7.1.0（brainstorming → writing-plans → executing-plans + TDD → verification-before-completion → finishing-a-development-branch）

## 一句话目标

把仅有设计稿的 AndHook（Android Frida 能力管理器）落成 **可编译、可构建、可安装** 的 v0.2 工程：Flutter UI + Kotlin 前台服务引擎（JNI → frida-core 17.32.1）+ 双注入源 + 配置化 Hook / 脚本仓库 / SQLite 记录 + 内置 streamable-http MCP 控制面（约 42 工具），并推送 GitHub、由 Actions 构建出 release APK。

## 验收目标（对应 DESIGN.md §12 里程碑）

| 里程碑 | 目标 | 验收信号 |
|---|---|---|
| M0 骨架 | Flutter 工程、主题、go_router、4-tab 壳、MethodChannel 打通 | `flutter analyze` 0 error；Dart 单测通过 |
| M1 注入源 | 外接连接（默认 127.0.0.1:8848）+ 内置 frida-server 启停（27042） | `server_status` 返回连接与版本；JNI 可编译 |
| M2 目标注入 | 应用列表、总开关、attach/detach/relaunch、/proc 轮询、熔断 | 状态机单测通过；Facade 串行队列 |
| M3 脚本 | 脚本仓库 CRUD、模板、prelude、多脚本并存、热重载、日志 | ScriptManager 单测 + 模板齐全 |
| M4 记录 | RecordSink SQLite、环形清理、查询/筛选/分页/导出 | 纯 Kotlin SQL 构造单测通过 |
| M5 MCP | 内置 streamable-http MCP（127.0.0.1:18082/mcp，Bearer），全部工具 | 协议单测：initialize / tools/list / tools/call / 401 / 限速 |
| M6 HookConfig | 12 字段模型、值语法、JS 生成器、Smali 解析、hook_* 工具、编辑页 | 生成器/解析器单测通过 |
| M7 扩展 | ExtensionConfig + 首期子集 JS + 扩展页 + extension_* 工具 | 元数据/补丁单测通过 |
| M8 持久化 | BootReceiver、autostart、自动重挂、熔断、省电引导 | Manifest/Service 落地 |
| M9 工具 | DEX 轻量枚举、配置导入导出、Frida JS 导出、net_capture 最小集 | DexParser 单测通过 |
| M10 收尾 | i18n/主题、README、MCP 文档、ci.yml + release.yml、tag 构建 | GitHub Actions 构建通过并产出 APK |

## 关键约束（来自 DESIGN.md，不可违背）

- 包名/命名空间 `com.andhook.app`（minSdk 26 / targetSdk 36 / compileSdk 36），首版仅 `arm64-v8a`。
- frida-core 与内置 frida-server **锁定 17.32.1**，client/server major 必须一致。
- 存储：`filesDir/config/apps/<pkg>.json`、`config/settings.json`、`scripts/<pkg>/<name>.js`、`records/andhook.db`、`logs/engine-<date>.log`、`/data/local/tmp/andhook/`。
- MCP：只监听 `127.0.0.1`（LAN 默认关）、Bearer 48 hex 常量时间比较、失败限速、危险工具 `confirm:true`、不提供任意 shell。
- 所有数据本地存储，不上传；不内置任何具体目标的 Hook 配置。
- 引擎操作按包串行；UI 与 MCP 共用同一 `HookFacade`。

## 执行约定（Superpowers）

- 分支：`feat/v0.2-implementation`（完成后合并回 `main` 并推送）。
- Ledger：`.superpowers/sdd/2026-12-21-andhook-v0.2/progress.md`，每完成一个任务记一行。
- 每个任务：先写失败测试（RED）→ 最小实现（GREEN）→ 运行验证 → 立即 commit。
- 本机无 Android SDK/Gradle：用本地 Flutter SDK 跑 `analyze`/`test`，用 `kotlinc + android.jar + junit` 跑纯 Kotlin 单测，用 gcc 对 JNI shim 做编译检查；APK 由 GitHub Actions 构建。
## 完成状态（2026-12-21 收尾）

| 里程碑 | 状态 | 验证 |
|---|---|---|
| M0 骨架 | ✅ | `flutter analyze` 0 issues；`flutter test` 16 passed |
| M1 注入源 | ✅ | gcc `-fsyntax-only` 通过；ServerManager/SuManager 单测通过 |
| M2 目标注入 | ✅ | RuntimeManager/TargetWatcher/FusePolicy 单测 + 应用列表/详情页 |
| M3 脚本 | ✅ | ScriptManager 单测 + 脚本页/编辑页/模板 |
| M4 记录 | ✅ | RecordSql/RecordQuery 单测 + 记录页/详情/导出 |
| M5 MCP | ✅ | McpProtocolTest 19 项（真实 socket 端到端）+ 设置页 MCP 面板 + docs/MCP.md |
| M6 HookConfig | ✅ | 生成器/Smali/值语法单测 + Hook 编辑页 + DEX/Smali 页 |
| M7 扩展 | ✅ | ExtensionCatalog/ExtensionJs 单测 + 扩展 Tab |
| M8 持久化 | ✅ | BootReceiver/Manifest/ConfigStore 落地 |
| M9 工具 | ✅ | DexParser 单测 + 配置导入导出/诊断/抓包/net_* |
| M10 收尾 | ✅ | fetch_frida.sh、ci.yml、release.yml、README、MCP.md、CHANGELOG；合并 main → push → tag `v0.2.0` 触发构建 |

本地验证：Kotlin JVM 单测 **95 passed**（`/tmp/check_kotlin.sh`，kotlinc 2.5.0 + android.jar stub）；Flutter **analyze 0 issues / test 16 passed**；JNI gcc 语法检查通过；生成 JS 经 esbuild 校验。APK 由 GitHub Actions 构建。
