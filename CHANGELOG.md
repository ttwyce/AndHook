# Changelog

All notable changes to AndHook are documented here. Format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/); versions follow [SemVer](https://semver.org/).

## [0.2.28] — 2026-12-22

- **应用详情双段滑动折叠 + 记录页重做（全局审计中心）+ 脚本页重做（脚本工作台）+ 底栏徽标与深链**:
  - **应用详情折叠头部**：在「记录」「日志」Tab 向上滑动超过约 12px 时，顶部状态/操作卡自动收起为 32–36px 紧凑状态条（状态圆点、注入状态/PID、延迟或自动重挂关闭提示、错误图标与“展开”），回顶/顶部下拉/点击状态条恢复；列表中间向下滑动、程序化刷新、新日志到达不会自动展开，注入/重启/断开等动作进行中不折叠；切换 Tab 自动展开。`AppDetailPage` 新增 `initialTab`、`initialLogScript`、`initialCrashRecordId`，路由 `/app/:pkg?tab=records|logs&script=<name>&crashRecordId=<id>` 可直达。
  - **日志工具条第二段折叠**：日志 Tab 继续上滑超过约 56px，会话卡 + 级别标签 + 搜索框 + 统计行折叠为约 40px 紧凑工具栏（展开日志工具条、会话选择、级别下拉、搜索、筛选、跟随、导出与清理）；搜索图标展开完整工具条并聚焦搜索框，筛选/导出菜单直接可用，回顶或手动展开恢复；记录 Tab 仅做第一段折叠，保留脚本筛选 chips。
  - **记录页 → 全局审计中心**：顶部摘要卡展示未读/CRASH/EXIT/ERROR（来自 `recordStats` 的 `unreadAudit/byType`）；默认「审计」筛选 `CRASH,EXIT,ERROR`，快捷 chips：审计/全部/Hook/扩展/网络/LOG；关键字搜索、高级筛选（应用 / 脚本 / 时间全部·1h·24h·7d / 状态全部·未读·已标记）；按日期分组卡片，CRASH/EXIT 高亮展示原因摘要、`reasonName` 与「查看会话日志」深链（跳转对应 `crashRecordId` 的日志会话）；点击详情自动标为已读，长按进入多选，可批量标已读/添加标记/删除/取消；按当前筛选导出 JSON/JSONL 调用系统分享；按当前筛选清空需二次确认。后端 `RecordQuery` 新增 `read` 过滤，`RecordSink` 新增 `deleteMatching` 与 `unread/unreadAudit` 统计，`recordDelete` 支持按完整筛选条件删除，`recordExport` 新增 `share`（写入 `cacheDir/record_exports/` 并经 `LogShareProvider` 分享）；`Record.copyWith` 便于本地已读状态更新。
  - **脚本页 → 脚本工作台**：新增后端聚合接口 `scriptOverview`（单次请求返回配置应用、注入状态、PID、更新时间及每个脚本的状态/PID/最近错误/最后日志/计数），替代原先最多 30 次 `listScripts`；顶部统计筛选 chips（全部/有问题/运行中/已停用及数量）、搜索（脚本名/应用名/包名）、应用筛选 chips；扁平脚本卡片展示应用、脚本名、状态、PID、最近错误或最后日志、日志/记录计数与更新时间；问题脚本置顶；行内开关乐观更新并调用 `scriptEnable`，菜单支持编辑/热重载/查看日志/复制代码/删除，点击卡片直接进编辑器；`__generated__.js` 归入默认折叠的“自动生成的脚本”分组；新建/导入（及模板新建）自动选择当前已注入且运行中的应用，否则选择最近更新的应用（`scriptOverview` 附带 `updatedAt`）；脚本保存/删除/启停后发出 `scripts_changed` 事件刷新工作台与徽标。
  - **底栏徽标与懒加载**：`HomeShell` 在记录图标显示未读 `CRASH/EXIT/ERROR` 数量徽标、脚本图标显示失败脚本数量徽标；徽标仅调用轻量的 `recordStats` 与 `scriptOverview`，不触发 `recordList`/`listScripts`/`appList`，并保留“只构建当前 Tab”的懒加载行为；事件刷新带 800ms 防抖且只对审计类 record 事件响应。
  - **测试与发布**：新增 `test/workbench_test.dart`（12 个组件测试）覆盖审计页默认查询/摘要/分组/深链、点击自动已读与批量操作、高级筛选/导出/按筛选清空、脚本工作台聚合加载/问题置顶/筛选/行内开关/菜单/生成脚本折叠/新建与导入自动选当前或最近应用、底栏徽标与详情折叠两段阈值；`performance_ui_test.dart` 更新为验证 `scriptOverview` 单请求。Kotlin **170 个测试全部通过**，Flutter **54 个测试全部通过**，`flutter analyze` 无问题。版本升至 `0.2.28`（`pubspec.yaml` 0.2.28+30），MCP 工具数仍为 56。

## [0.2.27] — 2026-12-22

- **日志系统重构：按注入会话组织、五级分级配色、筛选/导出/删除，并扩展 MCP 日志工具**:
  - **会话日志模型**：每次 Frida attach/spawn 创建 `log_sessions` 记录（会话 ID、PID、进程名、开始/结束时间、结束类型 `RUNNING/EXIT/CRASH/DETACHED/SERVICE_RESTART`、结束原因、关联 `CRASH/EXIT` 记录 ID、脚本列表）；日志行新增 `session_id/pid/source(session|script|engine)/extra`。数据库升级到 v2，通过 `ALTER TABLE` 迁移并保留旧日志；旧日志 `session_id=0` 归入“历史日志（未关联会话）”桶；服务启动时把残留 `RUNNING` 会话标记为 `SERVICE_RESTART` 并写入结束日志。
  - **五级日志**：统一归一化 `debug/info/warn/error/fatal`（trace/verbose→debug，warning→warn，exception/severe→error，critical/assert/wtf→fatal）；新增共享日志样式与徽标组件，亮/暗主题下五级各有颜色、图标和徽标，日志正文不整行染色，改用左侧等级色条并对 fatal 高亮；软件内引擎日志页也复用同一套样式。
  - **会话日志界面**：应用详情“日志”Tab 重写为会话视图。会话卡片显示当前/选中会话与运行状态、PID、时长、脚本和各级计数，点击打开会话选择列表（全部会话或单会话）；支持五级标签、关键字搜索、脚本/来源筛选面板、历史日志游标分页、跟随最新及暂停后的新日志提示、日志详情复制。导出可选 TXT（带头部元数据）或 JSONL，通过系统分享面板发送；支持删除会话、删除筛选结果、清空当前会话或应用日志，均二次确认并显示精确范围。运行中会话不可删除条目，仅可清空日志；任何日志清理均不影响记录中心的 `CRASH/EXIT` 审计记录；应用详情旧“清空日志”不再全局清空。
  - **MCP 扩展至 56 个工具**：`log_list` 增加 `sessionId/source/level/keyword` 筛选，返回 `items/total/hasMore`；新增 `log_sessions`、`log_export`、`log_delete`（需 `confirm:true`）、`log_session_delete`（需 `confirm:true`，拒绝运行中会话）；`record_clear` 不再顺带清空日志。
  - **测试与发布**：新增 `LogExportTest` 覆盖级别归一化、TXT/JSONL 格式、文件名与脚本快照解析；补充 RecordQuery 会话/筛选/删除 SQL 与 MCP 日志工具委派/确认校验；新增 Flutter 会话日志选择/级别筛选/导出交互测试。Kotlin **169 个测试全部通过**，Flutter **42 个测试全部通过**，`flutter analyze` 无问题。版本升至 `0.2.27`（`pubspec.yaml` 0.2.27+29），MCP 工具数 56。

## [0.2.26] — 2026-12-22

- **彻底移除熔断与基于崩溃的自动注入暂停，只保留详细 CRASH / EXIT 记录**:
  - **删除 `FusePolicy`**：不再统计连续 attach/load 失败次数或 30 秒内崩溃次数，不再产生 `fused` 状态、`APP_FUSED` 错误、`fuseThreshold` 设置、首页/详情页“已熔断”标签与“恢复熔断”按钮；`TargetWatcher` 不会因历史崩溃跳过自动注入，`RuntimeManager.attach()` 永不被崩溃历史拦截；删除 `clearFuse` 及 MCP `app_clear_fuse` 工具（工具数 52），旧配置中的 `fuseThreshold` 静默忽略。保留现有“自动拉起目标”开关和进程启动/冻结时的普通重试等待，但没有任何基于崩溃次数的冷却或退避。
  - **原生崩溃信息采集**：`frida_jni.c` 的 `onSessionDetached` 输出完整 JSON：`reason`、`crash`（summary）、`crashPid`、`crashProcessName`、`crashReport`、`crashParameters`（signal/address 等 FridaCrash 参数全部序列化），保留原有字段兼容。
  - **Kotlin 崩溃/退出审计**：新增 `SessionExit` 纯逻辑构建器；`RuntimeManager` 在所有意外会话结束路径写入记录与引擎日志——Frida detach、watcher 发现进程消失（`watcher_process_gone`）、会话失效（`watcher_session_dead`）。记录类型区分 `CRASH`（`process_terminated` 且 crash summary 非空）和 `EXIT`，包含 detach 原因码/原因名、来源、sessionId、会话存活时长、已加载脚本列表及每个脚本的加载时长/最后错误/最后日志、上一条 lastError、断开时目标进程是否存活、`logcat -d -b crash` 快照（root 白名单命令，尽力采集）等；`CRASH` 记录同时把 crash report 放入 `stack`。字段过长自动截断，保证 `extra` 始终是合法 JSON。
  - **事件与 UI**：`detached` 事件和 `record` 事件携带 crash/exit 类型、crashRecordId、来源与摘要；记录页类型筛选新增 `CRASH` 与 `EXIT`，关键字搜索同时匹配 `extra`，详情页可直接查看完整 extra/stack；引擎日志输出 `target CRASH` / `session EXIT` 详细行以及截断后的 crash report/logcat。
  - **测试**：删除 `FusePolicyTest`，新增 `SessionExitTest`（完整 crash 字段、普通退出、connection_terminated 分类、process_gone/session_dead、长文本截断、畸形 JSON、参数截断、原因名枚举）并补充 `RootCommands.crashLogcat()` 白名单测试；Kotlin **161 个测试全部通过**，Flutter **41 个测试全部通过**，`flutter analyze` 无问题，`frida_jni.c` 通过 C 语法检查。版本升至 `0.2.26`（`pubspec.yaml` 0.2.26+28），MCP 工具数 52。

## [0.2.25] — 2026-12-21

- **修复 Issue #2：失效 Frida 会话不再卡死脚本工具，失败脚本不再堵塞脚本管线，补齐 log_list 游标分页**:
  - **会话健康检测与失效清理**：JNI 新增 `nativeSessionIsDetached`（基于 `frida_session_is_detached`），创建/加载/卸载/销毁脚本和 detach 前先检查会话状态，会话失效时直接返回 `session is detached` 并跳过阻塞的 `*_sync` 调用；`nativeDetach`/`nativeDestroyScript` 对已失效会话不再等待 3 秒超时；新增原生引用计数保护，避免回调线程 detach 与写入线程操作并发释放会话/脚本对象。`RuntimeManager` 新增 `pruneDetachedSessionsLocked`，在 watcher 每 tick、脚本重载、试跑、attach、脱壳、relaunch 前清理失效会话并发布快照与 `detached` 事件，`app_pid`/状态不再长期误报 `attached`；`reloadScripts` / `script_test_run` 对失效会话返回明确 `SESSION_DEAD` 错误与“请重新注入目标应用”提示，不再固定等待 25 秒超时；watcher 在无启用应用或 frida-server 断开时也会清理失效会话。
  - **失败脚本自动禁用**：用户脚本加载失败（非会话失效、非只读 `__generated__.js`）后自动把 `enabled` 置为 `false`，在引擎日志和 ERROR 记录中标记“已自动禁用该脚本”，避免失败脚本每次 reload 都被重试并阻塞后续脚本导入/试跑/开关操作；脚本修复后可在详情页重新启用。
  - **`log_list` 支持 `beforeId` 分页**：`RecordSql.logsQuery` / `RecordSink.queryLogs` 新增 `beforeId`（SQL `id < ?`），`HookFacade` 的 `logList` 与 `scriptLogs` 透传该参数，MCP `log_list` 的 `beforeId` 游标现在能正确回溯历史日志；同步更新 `docs/MCP.md`。
  - **同一包多 session 去重**：`ProcessMatch.targetPids` 默认只选择排序后的首选主进程；除显式开启子进程注入或配置了多 PID `processFilter` 外，自动挂载/手动启用只 attach 首选主进程，其他同名/同 UID 候选仅在首选 attach 失败时作为回退尝试，不再为同一应用同时挂多个同名进程；已有健康会话时 watcher 不再重复 attach 其他同名 PID。
  - **`app_relaunch` 快速路径**：新增原生 `nativeDropSession`，在 force-stop 前直接从本地表移除非阻塞地丢弃旧会话与脚本对象；`RuntimeManager.relaunch` 改用 `fastDrop` detach（不再等待脚本 unload/会话 detach 的同步调用），即使旧会话已挂死也能在 60 秒 MCP 超时前完成 root force-stop + 启动，避免 `Broken pipe`。
  - 测试：新增 Kotlin 测试覆盖 `SESSION_DEAD` 错误识别、默认单主进程目标选择、`logsQuery` 的 `beforeId` SQL/参数与 limit 上限；Kotlin **159 个测试全部通过**，Flutter **41 个测试全部通过**，`flutter analyze` 无问题，`frida_jni.c` 通过语法检查。版本升至 `0.2.25`（`pubspec.yaml` 0.2.25+27），MCP 工具数仍为 53。

## [0.2.24] — 2026-12-21

- **性能优化：修复应用列表加载慢、进入应用详情页加载久、开关点击卡住**:
  - **后端请求分通道（FacadeLanes）**：`HookFacade` 不再把所有请求塞进单一队列。新增写通道（单线程 `andhook-facade`，保持状态变更顺序）、读通道（4 线程 `andhook-read`）与图标通道（单线程 `andhook-icons`），`appList`/`appGet`/`hookList`/`listScripts` 等只读接口以及状态查询不会排在 attach/detach/reload 后面；脚本变更后的全量热重载改到独立的 `andhook-script-reload` 线程并做按包合并，保存脚本/切换开关后立即返回；RuntimeManager 回调与脚本消息改由独立的 `andhook-callbacks` 线程处理，不再占用写队列。
  - **RuntimeManager 锁与快照**：`runtimes`、`backoffs` 改为 `ConcurrentHashMap`，关键字段 `@Volatile`；新增不可变状态快照（`runtimeSnapshots`/`scriptStatusSnapshots`/`loadedScriptsSnapshots`/`attachedPidsSnapshots`），`appList`/`appGet`/`appPid`/`scriptStatus`/状态事件全部走无锁快照，`appList` 不再逐个应用争抢大锁；`setAppEnabled`/`setAppAutoAttach`/`setAppInjectTiming` 去掉同步阻塞并在内部只保存配置 + 发出状态，关闭应用改为交给 TargetWatcher 异步 detach，开启后由 `requestImmediateAttach` 立即在 watcher 线程 attach；TargetWatcher 基于快照检测会话并在 attach/detach 后刷新状态，避免与 tick 重复操作。
  - **进程枚举与状态探测**：Android 16 hidepid 下优先读取带 1 秒 TTL 缓存的 root 进程表，失败再回退 root `ps` 与 Frida 枚举；新增 `appUid` 缓存、去同步化 `listProcesses` 与 `enabledAppConfigs`；状态事件推送不再同步执行内置 frida-server 存活探测（`su` 检查只保留在 `getStatus`/显式刷新中），避免持锁跑 root 命令；JNI 的 `nativeCreateScript`/`nativeLoadScript` 增加 5 秒超时、`nativeUnloadScript`/`nativeDestroyScript`/`nativeDetach` 增加 3 秒超时，防止个别目标把工作线程永久卡死。
  - **应用列表与图标**：`AppRepository.listInstalled(includeIcons=false)` 跳过图标编码并缓存应用元数据（5 秒 TTL / 2000 条全量缓存），图标 `LruCache` 线程安全；桥接 `appList` 新增 `includeIcons`（默认 `true` 兼容旧调用）与 `configuredOnly`（脚本页只取已配置应用，不枚举 PackageManager），新增 `appIcons` 批量接口（最多 80 个包名，走独立图标通道）。首页先按轻量列表秒开渲染，再后台每批 24 个异步补齐图标，已启用应用优先并保持在最上方；MCP `app_list` 同样跳过图标并支持 `onlyConfigured` 直接走 `configuredOnly`。
  - **Flutter 页面与开关交互**：`HomeShell` 只构建当前 Tab，不再启动时把 4 个页面全部实例化；首页 `appList` 请求单飞合并，开关改为乐观更新（点击即翻转、pending 期间禁用、失败回滚），事件监听 500ms 防抖且后台 Tab 不触发刷新；`AppIcon` 增加按包名复用的解码字节缓存，避免重复 base64 解码；脚本页应用列表批量 4 路并发加载。
  - **详情页拆分加载**：`_loadCore`（`appGet/hookList/listScripts/extensionGet`）优先加载，记录与日志 Tab 改为首次切入时才加载（单飞合并）；事件按当前 Tab 精准刷新，不再任何事件触发 6 个接口全量重拉；Hook/扩展/脚本/自动挂载/自动脱壳开关全部改为乐观更新 + 单控件 pending 禁用 + 失败回滚，成功后静默对齐核心数据；注入时机、Hook 编辑/删除等写操作后也只刷新核心数据。
  - 测试：新增 `FacadeLanesTest`（通道隔离、读不被写阻塞、图标独立）与 `test/performance_ui_test.dart`（懒构建 Tab、轻量列表 + 独立图标、刷新合并、乐观开关、configuredOnly、详情页核心优先与活动 Tab 懒加载）；Kotlin **156 个测试全部通过**，Flutter **41 个测试全部通过**，`flutter analyze` 无问题。版本升至 `0.2.24`（`pubspec.yaml` 0.2.24+26），MCP 工具数仍为 53。

## [0.2.23] — 2026-12-21

- **修复 Android 16 hidepid 下主进程被壳的幽灵进程绕过（Issue #1 复测）**:
  - **root 进程表**：`/proc` 只能看到不到 3 个自身相关 PID 时（实测 `su 10434 -c ls /proc` 仅 3 个），不再依赖 Frida 的进程名。新增 root 白名单命令 `ps -A -o PID,PPID,UID,ARGS`（失败依次回退 `...UID,NAME` 与默认 `ps -A`），读取完整进程表的真实 cmdline、UID、PPID；结果缓存 1 秒，避免 600ms watcher 每 tick 拉起 su。
  - **匹配合并**：`ProcessMatch.matchEntries` 不再因 `byName` 命中就提前 return，而是合并 byName + byUid（UID 可用时优先）+ label（UID 不可用时的兜底）并按 `zygote` 父进程、线程数、PID 排序。中国移动场景真实主进程 `16434:China Mobile` 与幽灵 `16452:com.greenpoint...` 均会被匹配，真实主进程稳定排第一；同 UID 子进程仅在开启子进程注入时加入，隔离沙箱（不同 UID）仍排除。
  - **日志**：`watcher: matched` 输出候选 PID 的进程名、uid、ppid，便于定位改名/幽灵进程。
  - **主进程回退**：首选主进程 attach 失败但回退会话成功时，`mainPid` 不再为 0；若回退进程经判定是 zygote 之外的幽灵/非 ART 进程，`runtime.mainArtLikely=false`，日志记录 warning，App 详情页显示“非 ART 回退进程”提示。attach 前仍会逐个候选解冻 cgroup freezer。
- **新增每应用“自动脱壳”开关（默认关闭）**:
  - `AppConfig.autoDexDump=false`、全局 `Settings.autoDexDumpDefault=false`（仅新建/新配置的应用继承 global 默认，已有应用不变）；新增桥接方法 `appSetAutoDexDump`（参数 `pkg` + `autoDexDump`），`appList`/`appGet` 透出该字段。
  - 注入成功回调 `onInjectSuccess` 触发：已开启自动脱壳时在独立 `andhook-auto-dex` 线程立即执行一次 `dumpDexMemory`，按 `pkg:pid` 防重入、不循环重试；失败只记录日志并结束，新 PID 重新触发；与手动脱壳共用 `dexDumpRunning` 互斥，避免并发扫描；运行期间沿用 cgroup 解冻看门狗。
  - 脱壳批次写入 `source=auto|manual`（`meta.json` 与 `dexDumpList` 返回，旧批次缺省补为 `manual`）；脱壳结果页显示“自动脱壳/手动脱壳”标签并监听 `dexDump` 事件自动刷新。
  - UI：App 详情页头部新增“自动脱壳”Switch（注入成功后自动在目标进程内完成脱壳，推荐加固应用开启）；脱壳页顶部新增同款 Switch（开关打开时若当前已注入会立即安排一次自动脱壳）；设置页新增“新应用默认自动脱壳”Switch（默认关）。
  - 新增/更新测试：Kotlin **153 个测试全部通过**（新增 hidepid 改名主进程 vs 同包名幽灵、label 兜底、root 进程命令白名单、autoDexDump 配置/默认值、DexDumpStore auto 来源与旧批次回填 manual）；Flutter **35 个测试全部通过**（新增自动脱壳开关与批次自动标签断言），`flutter analyze` 无问题。版本升至 `0.2.23`（`pubspec.yaml` 0.2.23+25），MCP 工具数仍为 53。

## [0.2.22] — 2026-12-21

- **修复脱壳命中壳的幽灵进程 / 目标被 Android 16 cgroup freezer 冻结（Issue #1，中国移动 · 梆梆企业版）**:
  - **主进程判定不再被幽灵进程抢占**：`ProcessMatch.matchEntries` 按 `ppid` 是否指向 `zygote`/`zygote64`、线程数、PID 排序主进程候选；`listProcesses` 从 `/proc/<pid>/status` 读取 `Uid/PPid/Threads`。`attach` 只允许首选（真实主）PID 写入 `mainPid`；脱壳时按 `mainPid`、ART 特征（父进程为 zygote）、线程数重排会话，若首选会话无 Java VM 会自动换下一个会话重试，不再盲信 `rt.primary`。
  - **Android 16 cgroup freezer 检测与自动解冻**：新增 `RootCommands.readCgroupFreeze` / `unfreezePid`（root 读取并写 `cgroup.freeze=0`，含白名单校验），`RuntimeManager` 通过 `/proc/<pid>/cgroup` 解析 `/sys/fs/cgroup/.../cgroup.freeze`，读不到时回退 root glob；`isFrozen` 同时检查传统 `T/t` 状态与 cgroup freezer；attach 前与脱壳前检测到冻结会先自动解冻，解冻失败则按 `APP_FROZEN` 明确提示并走冻结快速重试（不再卡 5 秒超时）；脱壳运行期间还会每 1.5 秒通过 root 周期性清除 `cgroup.freeze`，避免处于缓存状态的进程在长时间扫描中被系统再次冻结。
  - **透出真实 attach 错误**：`frida_jni.c` 的 5 秒超时分支保留 Frida 原始 `error->message`（例如 `unable to attach to process frozen by the cgroup freezer`），不再只显示 `attach timed out after 5s`；冻结错误识别也覆盖 `freeze`。
  - **脱壳前 Java VM 活性闸门**：`DexDumpScript` 增加 2 秒 `JAVA_GATE_MS` 探测闸门与 `artReady`/`javaGateTimedOut` 统计；`Java.perform` 不回调时直接报“目标进程没有响应 Java VM 探测（可能不是主进程、是壳的幽灵进程，或进程被系统冻结）”，不再空扫约 12GB 后返回 0 个 DEX；`collectClassLoaderPaths()` / `collectAppDataDexPaths()` 改为在同一个 `Java.perform` 回调内同步执行，修复异步竞态导致路径为空；内存扫描通过 `setTimeout(0)` 离开 Java 回调后在 Frida JS 线程执行；内部脱壳脚本始终注入 Java 桥 prelude。
  - 软件内日志统计行新增 `artReady` / `javaGateTimedOut`；Kotlin 新增 cgroup 命令白名单、幽灵进程排序与 ART 闸门相关测试。
  - 版本升至 `0.2.22`（`pubspec.yaml` 0.2.22+24），MCP 工具数仍为 53；Kotlin **149 个测试全部通过**，Flutter 34 个测试全部通过，`flutter analyze` 无问题；生成的脱壳 JS 通过 Node 语法检查与同步/异步/超时三类闸门模拟。

## [0.2.21] — 2026-12-21

- **修复梆梆加固企业版脱壳扫不到 DEX（基于 v0.2.20 诊断日志）**:
  - 根因一：`RuntimeManager.dumpDexMemory` 加载脱壳脚本时没有拼接 `ScriptManager.prelude()`（frida-java-bridge prelude）。Frida 17 移除了全局 `Java`，导致脚本中 `collectDexFilePaths()` 的 `Java.perform` 静默失败，类加载器路径始终为空（日志 `pathSent=0`）。现在脱壳脚本与用户脚本一样在 `prelude` 开启时注入 Java 桥，并在统计中输出 `javaReady`。
  - 类加载器枚举增强：在 Path/Dex/DelegateLast/InMemoryDexClassLoader 之外，通过 `Java.enumerateLoadedClasses` 查找自定义 `BaseDexClassLoader` 子类；读取 `dexElements.dexFile` 与 `Element.path`；同时通过 `ActivityThread` 遍历应用自身 files/cache/code_cache 目录中的 `*.dex` 文件（最多 4000 项），并收集内存映射中的 `.dex` 文件路径。
  - 内存扫描：将单区间上限从 2 GB 提升到 16 GB（仍受 48 秒预算约束），优先扫描匿名/memfd/app-data/vdex 区间；`map_list` 大小估算现在会遍历 map items 找出最大 `offset+size`（不再只取 map_list 表尾），支持数据区不在 map_list 前的 DEX。
  - 梆梆命中修复：标准魔数命中若因字节序、头大小、文件大小、表边界或版本号失效，不再直接丢弃，而是在 `bangcle` 策略下估算大小并交给 `DexHeaderRepair` 修复（`repairAttempts`）；`.dex` 文件即使魔数被抹掉也会尝试修复。每个标准候选的拒绝原因分类计数（`rejectVersion/rejectHeader/rejectTable/rejectRange`）、`skippedRanges/skippedLargeRanges`、`pathFiles/pathsFound/mappedDexPaths/appDataDexFiles`、JS 侧 `invalid` 与采集器 `firstInvalid` 样本现在都会写入软件内日志统计，便于下一份日志定位。
  - **构建 Debug 包**：Release 工作流现在除 release APK 外同时构建并发布 `AndHook-<tag>-debug-arm64-v8a.apk`（含 `.sha256`）；debug 构建使用独立包名 `com.andhook.app.debug`、版本后缀 `-debug` 和桌面名称 **AndHook Debug**，可与正式版共存，方便手机端调试（CI 仍上传 debug APK artifact）。
  - 版本升至 `0.2.21`（`pubspec.yaml` 0.2.21+23），MCP 工具数仍为 53；Kotlin **147 个测试全部通过**，Flutter 34 个测试全部通过，`flutter analyze` 无问题；生成的脱壳 JS 通过 Node 语法检查。

## [0.2.20] — 2026-12-21

- **修复「重启应用」导致部分应用闪退（尤其是中国移动等加固/反调试应用）**:
  - 根因定位：日志显示中国移动被 `relaunch` 的 Frida spawn 路径启动后 `spawned ... injected before resume` 约 85ms 进程即退出，随后进入重启循环（每次 watcher attach 后约 2–2.7 秒退出）；而正常从桌面启动后普通 attach 可稳定运行（14:28 pid 9133 存活约 5 分钟、15:03 pid 27268 存活约 29 分钟并完成 9GB 内存扫描）。`v0.2.16 → v0.2.19` 的脱壳改动未触及 attach/relaunch/watcher；15:03 的 `dex dump requested` 属于旧版 v0.2.18 进程，v0.2.19 启动后并未执行脱壳。崩溃发生在 `relaunch` 的 spawn 注入路径，与是否点击脱壳无关。
  - `RuntimeManager.relaunch` 改为**默认安全重启**：先 `detach`，通过 root shell `am force-stop` + `monkey` 冷启动，再交给 `TargetWatcher` 自动 attach（普通 attach 路径）；新增设置项 `spawnRelaunch`（设置 → 行为 → 「重启时抢先注入（spawn）」，默认关闭）供确实需要极早期脚本注入的用户手动开启。开启后若 spawn 进程在 900ms 健康检查内退出，会自动记录日志并回退到安全重启，避免再次进入闪退循环。
  - 修复 `TargetWatcher` 用轮询开始前的旧进程快照误删轮询期间新建会话的问题：`SessionState` 记录 `createdAt`，仅清理早于本次快照且 PID 不存在的会话（`RuntimeManager.shouldPruneSession`），避免刚 spawn/重启的会话被误判 `pid gone` 后重复 attach、重复加载脚本。
  - 版本升至 `0.2.20`（`pubspec.yaml` 0.2.20+22），MCP 工具数仍为 53；设置模型/诊断导出/Flutter 设置页同步新增 `spawnRelaunch`。新增/更新测试：Kotlin **146 个测试全部通过**，Flutter 34 个测试全部通过，`flutter analyze` 无问题。

## [0.2.19] — 2026-12-21

- **脱壳分类（DEX packer profiles，梆梆专版首发）**:
  - 新增 `PackerProfiles`：读取已安装 APK（含 split APK）的 `lib/**` 与 `AndroidManifest.xml` 特征，识别 **梆梆（`libDexHelper.so` / `libDexHelper-x86.so` 企业版、`libSecShell.so`/`libsecexe.so` 等；Manifest `com.secneo.apkwrapper`）、360（`libjiagu*`/`libprotectClass.so`）、腾讯乐固（`libshell*.so`/`libtup.so`/`mix.dex` 等）、爱加密（`libexecmain.so`/`ijiami.dat`/`ijiami.ajm`）、娜迦（`libchaosvmp.so`/`libddog.so`/`libfdog.so`/`libedog.so`）**；新增后端方法 `dexDumpProfiles` 返回分类列表与检测证据；`dexDumpRun` 支持 `packer` 参数（`auto|bangcle|360|tencent|ijiami|naga|self`），`auto` 按检测结果解析，未识别时按 `self` 通用策略。
  - **梆梆专版增强**：`DexDumpScript.build(jobId, packer)` 为 `bangcle` 启用 48 秒总预算（标准扫描 18 秒），提升 `/data/data`、`/data/user` 与 `.vdex`/`.odex` 内存区间优先级；深度搜索在原有 `header_size=0x70` + endian 两个特征外，追加 `dex\n` 损坏魔数扫描（覆盖版本号被改坏、`header_size`/`endian` 被清零的 DEX），放宽字节序校验后交由 `DexHeaderRepair` 修复；新增 `corruptMagicHits` 统计。其他分类暂为基础通用策略并标注后续增强。
  - `DexParser.DexMethod` 新增 `hasCode`（`code_off != 0`）；`PackerProfiles.analyze` 标记疑似壳 DEX（类名命中 `com.secneo.`/`com.bangcle.`/`com.qihoo.util.`/`com.tencent.stubshell.`/`s.h.e.l.l.`/`com.naga.` 且占比 ≥ 50%）并统计未还原方法（非 native/abstract 且 `code_off == 0`，即抽取/NOP 方法）。采集器、`meta.json` 与批次结果记录 `packer`/`packerLabel`、每个 DEX 的 `shell`/`shellClasses`/`stubMethods`，超限/抽取提示写入消息与软件内日志；`RuntimeManager.dumpDexMemory`/`dexDumpRun` 接入分类参数，梆梆默认超时 65 秒。
  - `DexDumpPage` 新增“脱壳分类” ChoiceChip 选择（自动识别 / 梆梆 / 360加固 / 腾讯乐固 / 爱加密 / 娜迦 / 自研/其他），展示自动识别结果（如“已识别：梆梆加固企业版（lib/libDexHelper.so）”）与当前策略说明/提示；结果卡新增 `策略`、`损坏魔数命中`、`疑似壳 DEX`、`方法未还原` 标签和抽取/NOP 提示；批次卡显示分类、疑似壳 DEX 与未还原方法数。
  - 版本升至 `0.2.19`（`pubspec.yaml` 0.2.19+21），MCP 工具数仍为 53。新增 4 个 Kotlin 测试（分类识别/覆盖选择、梆梆脚本损坏魔数与预算、壳 DEX 与抽取方法分析、采集与存储元数据）与 1 个 Flutter 测试（分类选择并传参）；**Kotlin 测试 144 个、Flutter 测试 34 个全部通过**；Node 模拟验证默认与梆梆脚本（损坏版本魔数候选、`corruptMagicHits=1`、`profile=bangcle`）均通过。

## [0.2.18] — 2026-12-21

- **脱壳增强（针对梆梆企业版等加固壳）**:
  - `DexDumpScript` 重写为多阶段扫描：先用 `Java.perform` + `Java.choose` 枚举 `BaseDexClassLoader` 系（Path/Dex/DelegateLast）的 `pathList.dexElements`，直接读取仍存在的 DEX 文件（跳过 `.apk/.jar/.zip` 等）；再按优先级（匿名/memfd/ashmem/app-data 在前）扫描 `r--`/`rw-`/`rwx` 可读区间，支持 `.vdex`/`.odex` 文件映射，单区间上限提高到 2 GB，按 16 MB 分块扫描。
  - 新增**深度搜索**：当 DEX 魔数被壳抹掉/破坏时，按 `header_size=0x70` + endian（`0x12345678` / 字节序调换）特征定位候选，依据 `map_list` 推算真实大小并发送 `deep: true` 候选；新增 `DexHeaderRepair` 修复魔数/文件大小/头大小/字节序/各表偏移并重算 SHA-1 与 Adler-32 校验和。
  - 扫描增加 40 秒预算（标准扫描 22 秒，其余留给深度搜索），超时会优雅收尾并标记 `timedOut`；`DexDumpCollector` 增加 `repaired` 统计；`DexDumpStore.saveDump` 在超时/异常但已收到部分 DEX 时仍保存部分结果并带 `warning`。
  - 单次上限提升至 50 个 DEX / 128 MB，单个 DEX 最大 64 MB；`RuntimeManager.dumpDexMemory` 默认超时 50 秒，`dexDumpRun` 把完整统计（ranges/scannedBytes/found/deepCandidates/pathSent/repaired/duplicates/invalidDex/truncated/errors/timedOut）写入软件内日志。
  - `DexDumpPage`：零结果也显示“本次结果”统计卡，展示 DEX 头命中、深度候选、修复文件头、类加载器文件、扫描超时、头部/DEX 无效、错误等数字；补充加固应用操作提示（先把目标各页面点一遍再脱壳）。
  - 版本升至 `0.2.18`（`pubspec.yaml` 0.2.18+20），MCP 工具数仍为 53。新增 `DexHeaderRepair` 及 2 个 Kotlin 测试（修复抹头 DEX 的魔数/校验和、深度候选修复入库与垃圾候选拒绝）、1 个 Flutter widget 测试（零结果统计展示）；**Kotlin 测试 140 个、Flutter 测试 33 个全部通过**；Node 模拟 Frida 验证标准扫描、深度候选、`.vdex` 映射、类加载器文件采集与超大区间跳过均通过。

## [0.2.17] — 2026-12-21

### Added

- **Memory DEX dump (脱壳)**:
  - New App detail header **脱壳** chip opens `DexDumpPage` (`/app/:pkg/dump`); DEX Browser also gets a toolbar shortcut. One tap **开始脱壳** auto-attaches the running target when needed, loads a temporary Frida scanner script (never saved to script storage) on the primary session, and scans readable `r--`/`rw-` mappings with `Memory.scanSync` for DEX magic `dex\n035`–`041` (skipping `.so`/`.apk`/`.art`/`.vdex`/etc. file mappings and >512 MB ranges; 45 s backend timeout inside the 60 s facade limit; falls back to string-form `Process.enumerateRanges` if the `coalesce:false` specifier is unsupported). Header validation checks endian tag, file/header size and DEX table bounds before extracting; bytes stream back as binary Frida messages (no base64), are md5-deduplicated, parsed with `DexParser`, and capped at 40 DEX / 32 MB each / 96 MB total per run.
  - New `DexDumpStore` keeps up to 8 recent batches per package (`filesDir/dex_dump/<pkg>/<batch>/meta.json` + `dex_N.dex`); **脱壳结果** lists batches (saved/duplicates/invalid/truncated stats, size, time, PID), lets each dumped DEX open in `DexBrowserPage` dump mode (`dexDumpParse`) for class search and one-tap Hook generation, and supports ZIP export/share (via `LogShareProvider` `/dex/` path) and batch deletion. New backend methods: `dexDumpRun`, `dexDumpList`, `dexDumpParse`, `dexDumpDelete`, `dexDumpExport`; extracted shared `DexView.classesPayload` used by both APK and dump views.
  - Scope note: best-effort runtime memory dump for standard DEX; hardened packers using native extraction, anti-debug, anti-Frida or compact dex are not guaranteed.
- Bumped version to `0.2.17` (`pubspec.yaml` 0.2.17+19), MCP tool count remains 53. Added `DexDumpTest` (5 tests: script constants, collector dedupe/validation/error/timeout, store save/list/parse/ZIP/delete/path-traversal) for **138 Kotlin tests total**; added widget tests for `DexDumpPage` and dump-mode `DexBrowserPage` (**32 Flutter tests total**).

## [0.2.16] — 2026-12-21

### Added

- **Back-key accidental-exit guard**: the four main tabs are now wrapped in a `PopScope`. On the Home tab, the first Back press only shows a hint (再按一次返回键退出 AndHook); a second press within 2 seconds exits the app via `SystemNavigator.pop()`. On 记录 / 脚本 / 设置, Back returns to the Home tab instead of dropping straight to the desktop. All detail/editor pages keep normal one-press Back navigation (and the script editor's unsaved-changes guard still applies). Added Settings → Behavior → **返回键防误触** (`backGuard`, default on, synced to Kotlin `Settings` and `config/settings.json`); turning it off restores immediate exit.
- Bumped version to `0.2.16` (`pubspec.yaml` 0.2.16+18). Added pure `BackGuard` tests and widget tests for double-press exit, tab fallback and the off switch (30 Flutter tests total; 133 Kotlin tests total).

### Fixed

- Gave the Home and Scripts floating action buttons distinct `heroTag`s; both live in the same `HomeShell` `IndexedStack`, and sharing Flutter's default FAB hero tag caused "multiple heroes share the same tag" assertion errors during route transitions.

## [0.2.15] — 2026-12-21

### Added

- **Script syntax pre-check & one-tap trial run**:
  - New dependency-free `JsSyntaxCheck` scanner catches unbalanced `{}`/`()`/`[]`, unterminated strings/templates/block comments/regex literals and reports 1-based line & column (handles escapes, nested `${...}`, regex vs division). Editor has a **语法预检** button; saving runs the check and asks for confirmation before saving broken code (override still possible).
  - Editor **一键试跑** (`scriptTestRun` / MCP `script_test_run`) temporarily loads the current unsaved code (with prelude when enabled) into the live target session(s), attaches first when needed, captures console/send/records/runtime errors for ~700 ms without persisting anything to logs/records, then destroys the temporary script and shows success/failure + captured output in a dialog.
- **Per-script runtime status & log filtering**:
  - Runtime tracks each script's loaded PIDs, status (`idle` / `loaded` / `error` / `failed`), last load/error time, last error text, last log line/level, log & record counters, and last record time. `script_status` API + MCP `script_status` tool; `listScripts` / `scriptGet` include the fields.
  - App detail **脚本** tab shows a colored status pill (运行中 / 未加载 / 已停用 / 异常), loaded PID, last error or latest log line, and counters; script menu adds **查看日志** which jumps to the Logs tab pre-filtered to that script. Editor shows a live status card with refresh. **日志** tab adds script chips + level chips (错误 / 警告 / 信息) with reset; **记录** tab adds script filter chips and shows the owning script.
- **Injection timing per app**:
  - `AppConfig` gains `injectDelaySec` (0–300 s, default 0) and `processFilter` (comma-separated process names, `*` wildcard, default empty = existing package/UID matching). App detail header has **注入时机** dialog + chips; backend `appSetInjectTiming` + MCP `app_set_inject_timing`.
  - The watcher matches filtered process names directly (including renamed processes like `抖音` or subprocesses like `com.foo:push`), starts a per-PID delay countdown for new processes (new PIDs do not postpone already-mature PIDs; only ready PIDs are attached), logs waiting states, and schedules delayed attach for an explicitly enabled app even when autoAttach is off. Manual **立即注入** and **重启应用** remain immediate.
- Bumped version to `0.2.15` (`pubspec.yaml` 0.2.15+17) and MCP tool count to 53. Added Kotlin tests (132 total) and Flutter tests (26 total, including editor pre-check/test-run and app-detail status/filter/inject-timing widget tests).

## [0.2.14] — 2026-12-21

### Added

- **Frida script import**: added an **导入** entry in both the app-detail **脚本** tab and the script repository (AppBar import button). The bottom sheet offers **从文件导入** (Android system document picker via the new `andhook/file_picker` MethodChannel; multi-select up to 20 files, `.js`/`.txt`, 1 MB per file limit, UTF-8, skips binary/empty files with per-file errors) and **从剪贴板导入** (reads `Clipboard.kTextPlain` and asks for a file name). Imported scripts are saved through the existing `scriptImport` backend with `enabled=true`, so an injected target hot-reloads them immediately. File names are normalized with the same rules as `ScriptNames.normalize`; duplicate names are auto-renamed (`foo_2.js`) instead of overwriting existing scripts.
- Bumped app/MCP version strings to `0.2.14` (`pubspec.yaml` 0.2.14+16). Added 3 Flutter tests (23 Flutter tests total); 119 Kotlin tests still pass.

## [0.2.13] — 2026-12-21

### Added

- **Overall injection success popup + switch**: once a target app session is created and scripts are loaded (manual attach, watcher auto-attach or spawn/relaunch), `InjectNotifier` shows a HIGH-importance system heads-up notification “注入成功” with the app name, PID, script count and trigger mode (falls back to a Toast when notification permission is unavailable). Added Settings → Behavior → **注入成功弹窗提示** (`notifyOnInjectSuccess`, default on) to turn it off.

### Fixed

- **Re-injection after closing the target app from the desktop**: the target watcher now runs on its own worker thread (previously queued behind UI/MCP calls on the single facade executor), polls every 600 ms, logs matched/started/gone/frozen transitions, resets retry backoff when a new PID appears, and no longer silently skips “stopped/frozen” PIDs (`/proc` state T/t) or lets one frozen state block auto-attach forever. Transient attach failures (target starting, frozen cgroup, timeout, process vanished) retry with backoff instead of tripping the 3-failure circuit breaker.
- **Long stalls / repeated restarts on in-app buttons**: moved the watcher off the facade queue; added a cancellable 5 s timeout to native `frida_device_attach_sync` and 10 s to `spawn_sync` (instead of frida's ~27 s default); relaunch requests for the same package within 1.5 s are coalesced server-side; app detail action buttons are disabled with a spinner while an operation is in flight.
- Bumped app/MCP version strings to `0.2.13` (`pubspec.yaml` 0.2.13+15). Added 4 Kotlin tests (119 Kotlin tests total) and extended Flutter settings tests.

## [0.2.12] — 2026-12-21

### Fixed

- **Release builds dropped all Frida script callbacks (root cause of empty script logs / missing records)**: R8 minification removed `FridaNative.onNativeMessage` and `onNativeDetached`, which are only called from `frida_jni.c` via `GetStaticMethodID` (not referenced from Kotlin). Release APKs therefore silently discarded every `send()` record, `console.log`, `__AH_READY` probe and session-detach event. Added `android/app/proguard-rules.pro` keeping `com.andhook.app.core.frida.FridaNative` and verified the callbacks remain in the release dex.
- **Extension Hook success/failure feedback**: `ExtensionJs` now tracks each enabled extension block's installation result, reports failures as `ERROR`/`ext_install` records and emits `EXT_STATUS` plus `__AH_READY` (`stage=extensions`) with “成功安装 N 项” / failed extension names, including the explicit “未启用具体扩展 Hook” case when `all` is on but no specific switch is enabled. `ScriptLog` maps `EXT_STATUS` to a record and log line.
- The app detail **扩展** tab now shows a live Hook status banner (green success / red failure with detail) based on the latest `EXT_STATUS` record.
- Diagnostics export now includes full `extensionValues` (not just keys), making it possible to confirm which extension switches are actually on.
- Bumped app/MCP version strings to `0.2.12` (`pubspec.yaml` 0.2.12+14). Added 2 Kotlin tests (115 Kotlin tests total).

## [0.2.11] — 2026-12-21

### Fixed

- **Hooks not taking effect although scripts loaded ("hook不生效，但直接使用 frida 完全正常")**: `frida_jni.c` no longer starts a second `GMainLoop` on frida's default main context (frida-core already runs its own `frida-main-loop` thread); the duplicate loop competed for script messages, timers and `Java.perform` async callbacks. Also stopped forcing `FRIDA_SCRIPT_RUNTIME_QJS` so script runtime selection matches frida defaults.
- **Inject before app startup**: `RuntimeManager.relaunch()` now follows the `frida -f` flow — force-stop, `engine.spawn` suspended, attach + load all scripts, then `engine.resume` — instead of polling and attaching several seconds after a normal launch. Falls back to the previous root launch path if spawn is unavailable.
- **Silent hook failures are now visible**: generated scripts count installed/failed hooks, throw and record `ERROR` (`subType=hook_install`) when an overload does not match instead of silently skipping, and emit `__AH_READY` probes after the prelude and after `Java.perform` installation. `ScriptLog` records failed probes as `ERROR/ready` and success probes as info logs.
- Diagnostics: export now includes each app's configured hooks and extension keys; `server`/`frida_version` reports no longer flag external mode or an unreported server version as failures, and native detail no longer surfaces a stale thread-local error.
- Bumped app/MCP version strings to `0.2.11` (`pubspec.yaml` 0.2.11+13). Added 3 Kotlin tests (113 Kotlin tests total).

## [0.2.10] — 2026-12-21

### Fixed

- **“等待进程” on apps that rename their main process**: target app process matching only compared names (`pkg` / `pkg:*`). On Android 16 some apps (observed with Douyin `com.ss.android.ugc.aweme`) expose their main process as the app label (`抖音`) while the only package-prefixed entry is an isolated `com.ss.android.ugc.aweme:sandboxed_process0`; the watcher therefore found zero target pids and stayed on “等待进程”. Process entries now carry `/proc/<pid>/status` UID, and `ProcessMatch.matchEntries` falls back to matching the app's package UID (then app label) when no exact package-name main process exists; isolated subprocesses with a different UID are ignored. Used by `TargetWatcher`, `RuntimeManager.attach()`, `appPid`, and diagnostics export.
- Diagnostics export now includes each process's UID and the target app UID/matched processes for easier remote diagnosis.
- Bumped app/MCP version strings to `0.2.10` (`pubspec.yaml` 0.2.10+12). Added 3 Kotlin tests for UID/label matching (110 Kotlin tests total).

## [0.2.9] — 2026-12-21

### Changed

- **Enabled apps stay on top**: the home list now sorts enabled apps above disabled apps after filtering/searching, preserving the original order inside each group.
- Bumped app/MCP version strings to `0.2.9` (`pubspec.yaml` 0.2.9+11). Added a Flutter widget test for the ordering (20 Flutter tests total).

## [0.2.8] — 2026-12-21

### Added

- **In-app logs + one-tap diagnostics export**: new **软件内日志** page (home AppBar bug-report icon and Settings → 工具与数据 → 软件内日志) listing engine logs with refresh. The **一键导出并分享** button writes a plain-text diagnostic bundle to the app cache and opens the Android share sheet via a read-only `ContentProvider` (`LogShareProvider`). The bundle contains device/app version, Root and injection status, `server` / `frida_version` / `conflicts` diagnostics, app configs with process matching, recent process list, engine logs (`engine-*.log`), recent script logs and recent ERROR records. MCP tokens and Bearer values are redacted.

### Fixed

- **Home stuck on “等待进程” even when the target is running**: `PlatformCoreBridge.events` recreated `EventChannel.receiveBroadcastStream()` for every subscriber. Each subscription overwrote the same channel's message handler, so only the last subscriber received events, and when HomePage's subscription was replaced it never reloaded `appList` after attach. Opening a detail page and leaving could clear the handler entirely. All subscribers now share one broadcast stream with a single native listen/cancel lifecycle.
- **Attach failures were invisible**: `RuntimeManager.attach()` now emits a status update on freeze/fuse/attach failure, preserves the real fuse reason in `lastError`, the home page also refreshes on `fuse` events and `InstalledApp` parses/displays `lastError` as **注入失败** with the error detail. `TargetWatcher` errors remain in the engine log, now exportable from the app.
- Bumped app/MCP version strings to `0.2.8` (`pubspec.yaml` 0.2.8+10).

## [0.2.7] — 2026-12-21

### Fixed

- **Every update required uninstalling the old version**: CI had no signing secrets, so each release fell back to the GitHub runner's ephemeral debug keystore (`No signing secrets provided; falling back to debug signing.`). Every build therefore had a different signing certificate, and Android rejected in-place updates (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`). Generated a persistent project release keystore (RSA 2048, alias `andhook`, valid ~27 years), stored it in GitHub Actions secrets (`ANDROID_KEYSTORE_BASE64`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`, `ANDROID_STORE_PASSWORD`), and added a CI step to print the APK signer certificate. v0.2.7 and later are signed with the same release key, so future versions install directly over older ones. One final uninstall of a pre-0.2.7 build is required to switch from the old debug signature to the release signature.
- Bumped app/MCP version strings to `0.2.7` (`pubspec.yaml` 0.2.7+9).

## [0.2.6] — 2026-12-21

### Fixed

- **Enabled apps stuck on “等待进程” after restart**: v0.2.5 turned `autoAttach` off by default, so `TargetWatcher` skipped every enabled app even after the target restarted. `autoAttach` now defaults to **on** again (it only acts on apps the user explicitly enabled), and configs migrated by v0.2.5 (`defaultsRev = 2`) are migrated once more (`defaultsRev = 3`) to restore it without touching other choices.
- Enabling an app now opts in to auto-attach (if globally off it is turned on), and attempts an immediate attach when the injection source is connected and the target is already running; `TargetWatcher` still handles later restarts.
- Home “等待进程” pill now shows the real blocking reason instead of waiting forever: `Root 未激活` (embedded mode), `注入源未连接`, `自动重挂已关闭`, `应用自动重挂已关闭`, or `等待进程`.
- Added a Kotlin migration test (`SettingsDefaultsTest`, 104 Kotlin tests total).
- Bumped app/MCP version strings to `0.2.6` (`pubspec.yaml` 0.2.6+8).

## [0.2.5] — 2026-12-21

### Added

- **Root activation detection**: `SuManager.rootStatus()` checks for a `su` binary, runs `id` through `su`, detects the root manager (Magisk / KernelSU / APatch) via `su -v`, caches results (briefly for failures), and reports `{active, suPresent, manager, reason, checkedAt}` in `getStatus`/`statusMap`. Added `refreshRoot`/`checkRoot` bridge methods, `deviceInfo.rootManager`/`rootReason`, richer `diagRun("su")` details, and a home status row with a one-tap re-check button. Added 2 Kotlin tests (`RootStatusTest`).
- **App icons**: installed-app list and app detail header now render real launcher icons (64px PNG base64, LRU-cached in `AppRepository`). New custom AndHook launcher icon in all mipmap densities.

### Changed

- **Conservative defaults**: `autostart`, `autoAttach`, `autoRelaunch`, `autoAttachSubprocess`, `mcpEnabled`, `recordStack`, `recordBase64`, `recordHex` and the `recordSettings` extension switch now default to **off** (Dart + Kotlin aligned). Existing v0.2.4 configs are migrated once (`defaultsRev = 2`) so auto-enabled features are turned off; later user choices are preserved.
- Notification copy no longer claims MCP/injection is running while the engine is only standing by.
- Bumped app/MCP version strings to `0.2.5` (`pubspec.yaml` 0.2.5+7).

## [0.2.4] — 2026-12-21

### Fixed

- **Crash on extension page / testConnection**: `MethodChannel` replies are encoded with Flutter's `StandardMessageCodec`, which rejects `org.json.JSONObject`/`JSONArray`. `ExtensionCatalog.describe()` returned raw `JSONObject` values for object-type switches (e.g. `recordSettings`), crashing the main thread with `IllegalArgumentException: Unsupported value ... of type 'class org.json.JSONObject'`. `describe()` now converts values via `fromJsonValue`, `testConnection` returns a plain map, and `CorePlugin` sanitizes every method/event payload with `toChannelValue` before handing it to Flutter. Added `ChannelValueTest` (2 tests).
- Bumped app/MCP version strings to `0.2.4` (`pubspec.yaml` 0.2.4+6).

## [0.2.3] — 2026-12-21

### Fixed

- **UI thread stall on subscribe / status refresh**: `CorePlugin` no longer calls `facade.statusMap()` directly on the main thread (it may run `su`-backed embedded-server checks). Initial status is now computed on the facade queue via `getStatus` and delivered on the main looper, guarded by the listen generation.
- Bumped app/MCP version strings to `0.2.3` (`pubspec.yaml` 0.2.3+5).

## [0.2.2] — 2026-12-21

### Fixed

- **Crash detection / fuse semantics**: `FridaSessionDetachReason` has no CRASHED value — `4` is `CONNECTION_TERMINATED`. `RuntimeManager` now treats `PROCESS_TERMINATED` with a non-empty crash summary as a crash (records crash for fuse + auto-relaunch), and reports reason `4` as `connection_terminated` instead of `process_crashed`. Added `DetachReasonTest`.
- **Android 13+ notification permission**: `MainActivity` now requests `POST_NOTIFICATIONS` on first launch so the foreground-service notification is visible.
- Bumped app/MCP version strings to `0.2.2` (`pubspec.yaml` 0.2.2+4).

## [0.2.1] — 2026-12-21

### Fixed

- **EventChannel listener race**: `CorePlugin.onListen` now retries for up to ~10 s while `HookCoreService` is still starting, instead of silently dropping all engine events when Flutter subscribes before the service `facade` exists. Also de-duplicates EventBus registrations when Dart has multiple listeners on the broadcast stream.
- Bumped app/MCP version strings to `0.2.1` (`pubspec.yaml` 0.2.1+3).

## [0.2.0] — 2026-12-21

First buildable implementation of the v0.2 design (`docs/DESIGN.md`).

### Added

- **Project skeleton (M0)** — Flutter app (`com.andhook.app`, minSdk 26 / target/compileSdk 36, arm64-v8a), Riverpod + go_router 4-tab shell, theme + i18n, `CoreBridge` MethodChannel with event stream, foreground `HookCoreService`, `MainActivity` plugin wiring.
- **Injection sources (M1)** — `FridaNative`/`FridaEngine` JNI bridge to frida-core 17.32.1 (`frida_jni.c`, CMake static link), `ServerManager` external connection (default `127.0.0.1:8848`) and embedded frida-server (asset → `/data/local/tmp/andhook`, `su` + `xz`, watchdog, stop), `FridaCompat` version check, `SuManager`/`RootCommands` whitelist.
- **Target injection (M2)** — `AppRepository` installed-app listing, `TargetWatcher` `/proc` polling with auto-attach, attach/detach/relaunch, per-app fuse circuit breaker, global enable switch.
- **Script repository (M3)** — `ScriptManager` CRUD under `scripts/<pkg>/`, templates (empty / Java hook / native hook / SSL pinning), `java_bridge.js` prelude, generated `__generated__.js`, hot reload, script logs.
- **Records (M4)** — `RecordSink` SQLite (`records/andhook.db`) with ring-buffer caps, filters, cursor pagination, stats, JSON/JSONL export, logs table.
- **MCP control plane (M5)** — built-in streamable-http `McpServer` (`127.0.0.1:18082/mcp`, `/health`, DELETE, OPTIONS), Bearer 48-hex auth (constant-time) + failure rate-limit, 1 MB body cap, JSON-RPC 2.0 router (protocol `2025-03-26`, compat `2025-06-18` / `2024-11-05`), 49 tools across server/app/script/hook/extension/record/net/config/diag, `confirm:true` guard, bounded deletes.
- **HookConfig (M6)** — 12-field model, 11 modes, `ValueSyntax`, `SmaliParser`, `JsGenerator`, `HookSource`, facade hook CRUD + `hookExportJs`, full hook editor page.
- **Extensions (M7)** — `ExtensionCatalog` metadata, `ExtensionJs` generator for the v0.2 subset (base64, messageDigest, hmac, cipher, record dialogs/signature/toast, guise sign, clipboard filter, exit config, file monitor, VPN detect, ADB block), extension API + editor UI.
- **Persistence (M8)** — `BootReceiver`, autostart, auto re-attach, fuse persistence, config store.
- **Tooling (M9)** — pure-Kotlin `DexParser` + DEX browser page, `SmaliParser` + smali page, `NetCaptureJs` (OkHttp/HttpURLConnection/URL) + `net_*` tools, config import/export, diagnostics, device info.
- **Release engineering (M10)** — `scripts/fetch_frida.sh` (pinned SHA-256 downloads, cached), GitHub Actions `ci.yml` and `release.yml`, `docs/MCP.md`, refreshed README, changelog.
- **Tests** — 95 Kotlin JVM tests and 16 Flutter tests.

## [0.1.0] — 2026-12-20

- Initial design document (`docs/DESIGN.md` v0.2) and repository scaffold.

[0.2.17]: https://github.com/ttwyce/AndHook/releases/tag/v0.2.17
[0.2.16]: https://github.com/ttwyce/AndHook/releases/tag/v0.2.16
[0.2.15]: https://github.com/ttwyce/AndHook/releases/tag/v0.2.15
[0.2.14]: https://github.com/ttwyce/AndHook/releases/tag/v0.2.14
[0.2.13]: https://github.com/ttwyce/AndHook/releases/tag/v0.2.13
[0.2.12]: https://github.com/ttwyce/AndHook/releases/tag/v0.2.12
[0.2.11]: https://github.com/ttwyce/AndHook/releases/tag/v0.2.11
[0.2.10]: https://github.com/ttwyce/AndHook/releases/tag/v0.2.10
[0.2.9]: https://github.com/ttwyce/AndHook/releases/tag/v0.2.9
[0.2.8]: https://github.com/ttwyce/AndHook/releases/tag/v0.2.8
[0.2.7]: https://github.com/ttwyce/AndHook/releases/tag/v0.2.7
[0.2.6]: https://github.com/ttwyce/AndHook/releases/tag/v0.2.6
[0.2.5]: https://github.com/ttwyce/AndHook/releases/tag/v0.2.5
[0.2.4]: https://github.com/ttwyce/AndHook/releases/tag/v0.2.4
[0.2.3]: https://github.com/ttwyce/AndHook/releases/tag/v0.2.3
[0.2.2]: https://github.com/ttwyce/AndHook/releases/tag/v0.2.2
[0.2.1]: https://github.com/ttwyce/AndHook/releases/tag/v0.2.1
[0.2.0]: https://github.com/ttwyce/AndHook/releases/tag/v0.2.0
[0.2.18]: https://github.com/ttwyce/AndHook/releases/tag/v0.2.18
[0.2.19]: https://github.com/ttwyce/AndHook/releases/tag/v0.2.19
[0.2.21]: https://github.com/ttwyce/AndHook/releases/tag/v0.2.21
[0.2.20]: https://github.com/ttwyce/AndHook/releases/tag/v0.2.20
[0.2.22]: https://github.com/ttwyce/AndHook/releases/tag/v0.2.22
[0.2.23]: https://github.com/ttwyce/AndHook/releases/tag/v0.2.23
