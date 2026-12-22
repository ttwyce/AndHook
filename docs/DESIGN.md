# AndHook 设计文档（Flutter）

> 版本 v0.2.28 · 2026-12-22
> 参考产品：SimpleHook（Xposed 模块，配置驱动 Java Hook + 记录 + 扩展 + 导出）
> 定位：Android 上的 **Frida 能力管理器** —— 配置化 Hook + Frida 脚本管理 + 双注入源 + 持久化 + **内置 MCP 控制面**

---

## 1. 目标与边界

### 1.1 目标
1. **参考 SimpleHook 的产品形态**：应用 → 配置 → Hook 项 / 扩展 → 记录 → 导出，全部界面化、配置化，不写代码也能用。
2. **补上 SimpleHook 做不到的**：
   - Native Hook（Frida 脚本，抖音 `libsscronet` 这类 Java 层够不着的）
   - 多 Frida 脚本仓库，可开关、可热重载、带实时日志
   - 双注入源：**外接**已有 frida-server（如 florida-zygisk 8848） / **内置**自带 frida-server 一键启停
3. **持久化 + 可观察性**：装一次长期生效 —— 开机自启、目标重启自动重挂；钩子目标崩溃是常态，不熔断，只记录详细 CRASH/EXIT 审计。
4. **UI 技术栈**：Flutter（Dart）；Android 原生层 Kotlin + JNI 调 frida-core；构建统一走 GitHub Actions。
5. **内置 MCP 控制面（一等公民）**：App 自带 MCP Server（streamable HTTP，默认 `127.0.0.1:18082/mcp`，Bearer Token 鉴权），对外暴露 30+ 工具，供 Operit/AI 客户端直接驱动：查状态、开关 App、导入/启用脚本、读日志/记录、抓包式查询、导出。与 UI 共用同一套 API，能力完全对等。

### 1.2 非目标（本期不做）
- 不重写 Frida 引擎（frida-core / frida-server 直接用官方）
- 不内置 DEX 反编译引擎（DEX 浏览器只做"类/方法/字段枚举 + 带入配置"；反编译细节可后续接 MT）
- 不做云同步/账号体系
- 不做绕过授权的任何内容（仅用户自有/获授权测试的应用）
- 不做 zygisk gadget 注入（列在远期 M9）

---

## 2. 产品形态与信息架构

### 2.1 页面树

```
AndHook
├─ 首页 Home
│   ├─ 顶部状态卡：注入源模式 · server 状态/版本 · 已注入数 · 告警
│   ├─ 应用列表（搜索 / 过滤：已配置 / 有脚本 / 运行中）
│   │   每个 App：图标 · 名称 · 包名 · 版本 · 总开关 · 配置数 · 脚本数 · 运行状态
│   └─ FAB：添加应用（从已安装列表选）
│
├─ 应用详情 AppDetail（Tab）
│   ├─ Tab1 Hook 配置（HookConfig 列表 + 新增/编辑/删除/排序/启用）
│   │   └─ Hook 编辑页：模式选择 · 类名 · 方法名 · 参数类型 · 修改值 · Hook 点 ·
│   │       返回值类名 · 字段 · 描述 · [Smali 解析] · [DEX 浏览器]
│   ├─ Tab2 Frida 脚本（脚本列表：启用开关 / 编辑 / 日志 / 新建 / 导入 / 删除）
│   │   └─ 脚本编辑页：文件名 · 代码编辑器（等宽/行号/高亮）· 保存并生效 · 运行日志面板
│   ├─ Tab3 扩展（总开关 + 分组开关清单）
│   ├─ Tab4 记录（类型筛选 / 关键字 / 列表 / 详情 / 标记 / 导出 / 清空；顶部状态卡可随列表上滑折叠为紧凑状态条）
│   └─ Tab5 日志（会话日志：attach/load/error；顶部状态卡与日志工具条支持两段滑动折叠）
│
├─ 记录中心 Records → 全局审计中心（摘要卡 / 审计·全部·Hook·扩展·网络·LOG / 高级筛选 / 日期分组 / 多选批量 / 导出分享 / 清空）
├─ 脚本工作台 Scripts（跨应用扁平脚本卡片 / 状态筛选 / 搜索 / 应用筛选 / 行内开关 / 问题置顶 / 生成脚本折叠）
├─ DEX 浏览器 DexBrowser
├─ Smali 转配置
├─ 设置 Settings
│   ├─ 注入源：外接（host/port） / 内置（启停开关、端口、状态）
│   ├─ 行为：开机自启 / 自动重挂 / 自动拉起目标
│   ├─ 脚本：prelude(Java bridge) 开关 / 脚本目录
│   ├─ 记录：上限 / 堆栈 / Base64 / Hex / 脱敏
│   └─ 外观：主题 / 语言 / 关于
└─ 悬浮窗（可选，实时日志）
```

### 2.2 导航
- `go_router`：`/` 首页 → `/app/:pkg` 详情（5 个 tab）→ 子页面；支持深链 `/app/:pkg?tab=records|logs&script=<name>&crashRecordId=<id>`
- 底部 4 tab：**首页 · 记录 · 脚本 · 设置**（脚本为跨应用的脚本总览，首页是 App 维度）；记录图标显示未读 `CRASH/EXIT/ERROR` 徽标，脚本图标显示失败脚本徽标，且保持只构建当前 Tab 的懒加载行为

---

## 3. 功能规格

### 3.1 应用管理

| 项 | 说明 |
|---|---|
| 应用来源 | `PackageManager.getInstalledApplications`（含系统应用开关） |
| 列表字段 | 图标、名称、包名、versionName、versionCode、targetSdk、firstInstallTime、配置数、脚本数、总开关、运行状态 |
| 总开关 | 关闭 = 该包不注入、脚本全部 unload、记录停止；保持配置不删 |
| 自动注入 | 每个 App 一个 `autoAttach`（默认跟总开关同开） |
| 添加应用 | 从列表选择 → 创建默认 `AppConfig` → 进入详情 |

### 3.2 Hook 配置（HookConfig）

对齐 SimpleHook 的 12 字段模型（Kotlin 原版）：

| 字段 | 类型 | 说明 |
|---|---|---|
| `mode` | int | Hook 模式（见下） |
| `className` | string | 全限定类名，如 `me.example.Account` |
| `methodName` | string | 方法名；`<init>` 构造；`*` 全部方法 |
| `params` | string | 参数类型，逗号分隔：`java.lang.String,int,byte[]`；空=无参；`*`=全部重载 |
| `fieldName` | string | 字段名 |
| `fieldClassName` | string | 字段所在类（静态字段用） |
| `resultValues` | string | 修改值（语法见 3.2.2） |
| `hookPoint` | string | `before` / `after`（字段模式用） |
| `returnClassName` | string | 返回值+ 模式的目标类名 |
| `fieldType` | string | 字段类型 |
| `desc` | string | 备注 |
| `enable` | bool | 启用 |

**Hook 模式（mode）**

| mode | 名称 | 必需字段 | 行为 |
|---|---|---|---|
| 0 | Hook 返回值 | className, methodName, resultValues | 方法执行前直接返回指定值 |
| 1 | Hook 参数值 | className, methodName, params, resultValues | 替换参数（空位不改） |
| 2 | 拦截执行 | className, methodName | 跳过执行，返回默认值（null/0/false） |
| 3 | Hook 静态变量 | fieldClassName, fieldName, resultValues；可选触发方法 + hookPoint | 设置静态字段 |
| 4 | Hook 实例变量 | className, methodName, fieldName, resultValues, hookPoint | 方法 before/after 时设置实例字段 |
| 5 | 记录返回值 | className, methodName | 记录返回值 |
| 6 | 记录参数值 | className, methodName | 记录参数 |
| 7 | 记录参返 | className, methodName | 记录参数+返回值 |
| 8 | 记录静态字段 | fieldClassName, fieldName；可选触发方法 | 记录静态字段 |
| 9 | 记录实例字段 | className, methodName, fieldName | 记录实例字段 |
| 10 | 返回值+ | className, methodName, returnClassName, resultValues | JSON → Gson 转目标类返回 |

**3.2.2 值语法**

| 目标 | 写法 |
|---|---|
| boolean | `true` / `false` |
| int | `42` / `-1` |
| long | `42L` |
| float / double | `3.14f` / `3.14d` |
| byte / short | `7b` / `12short` |
| char | `ac`（字符 a 后加 c） |
| null | `null` |
| 空串 | `empty` |
| 普通字符串 | 直接写，如 `premium` |
| 像数字的字符串 | `10086s` |
| 字符串 "true"/"false"/"null" | `trues` / `falses` / `nulls` |
| 空字符串列表 | `empty_list_string` |
| 随机字符串 | JSON：`{"random":"abcdefgh123456789","length":9,"key":"session-id","updateTime":60,"defaultValue":""}`（`updateTime` 秒，`-1`=每次调用重生成） |
| 对象 | JSON（配合 mode 10） |

**参数替换**：逗号分隔按位置，空位不改。例：`(Context, String, int)` → `,,99` 只改第三个；`,hello,99` 改第二、三。

**3.2.3 匹配规则**
- 方法名 `*`：遍历 `class.getDeclaredMethods()`
- 参数 `*`：遍历 `.overloads`
- 参数为空 = 无参方法
- 类型用 Java 全名：`int`、`byte[]`、`java.lang.String`、`java.util.List`
- 内部类用 `$`：`com.x.Outer$Inner`
- 构造方法 `<init>`
- 重载消歧：参数类型列表必须与声明匹配（生成器按 `overload('...','...')`）

### 3.3 扩展功能（ExtensionConfig）

对齐 SimpleHook 的"扩展页 + 总开关"结构：

| 分组 | 开关（configName） | 说明 |
|---|---|---|
| 总 | `all` | 总开关，不开所有扩展无效 |
| 算法分析 | `base64` `messageDigest` `hmac` `cipher` + options | 记录 Base64/摘要/HMAC/Cipher；options 细分（md5/sha1/.../sm3；aes/des/3des/rsa/sm2/sm4/chacha20/rc4/pbe/other） |
| 界面交互 | `recordToast` `recordDialog` `cancelDialog` `recordPopup` `cancelPopup` `recordClick` `recordIntent` `recordTextAssign` | 弹窗/Toast/点击/Intent/控件文本 |
| 弹窗拦截 | `blockDialog{enable, keywordEnable, keywords[], idEnable, ids[]}` | 按关键词/ViewId 拦截 |
| Web 与 JSON | `recordUrl` `enableWebDebug` `recordJsonObject` `recordJsonArray` | WebView URL/调试、JSON 构造 |
| 环境安全 | `recordSignature` `guiseSign{enabled, entries}` `filterClipboard{enabled, record, blockRead, blockWrite, filterKeywords[]}` `recordContacts` `disableAG` `disableSport` `blockAdb` `detectVpn` | 签名/剪贴板/联系人/传感器/ADB/VPN |
| 运行控制 | `exitConfig{enable, finish, exit, kill, recordCrash}` `fileMonitor{enable, recordCreate/Delete/Read/Write/Assets, cacheSizeKb}` `hotFix{enable, recordSuccessfulResults}` | 退出/文件监控/热修复 |
| 记录设置 | `recordSettings{enable, enableStack, enableBase64, enableHex, cacheSizeMb, maxRecordMb}` | 记录上限与格式 |

> 第一期实现子集：`all`、`recordSettings`、`base64`、`messageDigest`、`hmac`、`cipher`、`recordDialog`、`cancelDialog`、`recordToast`、`recordSignature`、`guiseSign`、`filterClipboard`、`exitConfig`、`fileMonitor`、`detectVpn`、`blockAdb`。其余按表留字段，UI 灰显"后续支持"。

### 3.4 Frida 脚本管理

| 功能 | 说明 |
|---|---|
| 仓库 | 每个目标包一个目录：`scripts/<targetPkg>/<name>.js` |
| 脚本工作台 | 页面为跨应用扁平脚本列表，单次 `scriptOverview` 请求聚合应用/注入/PID/脚本状态/最近错误/最后日志/计数；顶部“全部 / 有问题 / 运行中 / 已停用”统计筛选、搜索（脚本名/应用名/包名）与按应用筛选；问题脚本置顶 |
| 列表项 | 应用图标与名称、脚本名、状态徽标（运行中/已停用/失败/空闲）、PID、最近错误（红底）或最近日志、日志/记录计数与更新时间；行内启停开关；菜单编辑/热重载/查看日志/复制代码/删除；点击卡片进入编辑器 |
| 生成脚本 | `__generated__.js` 归入默认折叠的“自动生成的脚本”分组，只读查看/复制/查看日志 |
| 操作 | 新建（模板）、导入（文件/粘贴）、编辑、重命名、删除、启用/停用；新建/导入（含模板新建）自动选择当前已注入运行中的应用，否则最近更新的应用；保存/删除/启停发出 `scripts_changed` 事件 |
| 多脚本 | **同一目标可同时启用多个脚本**（比 SimpleHook 强）；单脚本失败不影响其它 |
| 热重载 | 保存/开关变化 → 对当前 session 卸载旧脚本 → 重新装载（无需重启目标） |
| 日志 | `console.log` / `send` / 会话事件按注入会话归档；五级分级样式，支持按会话、脚本、来源、级别、关键字筛选及导出/删除 |
| 模板 | SSL pinning 绕过、Java Hook、native Hook、空脚本 |
| prelude | 加载用户脚本前自动注入 `frida-java-bridge` bundle（Frida 17 无全局 `Java`） |

### 3.5 注入源（外接 / 内置）

| 项 | 外接（external） | 内置（embedded） |
|---|---|---|
| 连接 | `frida-server` 已在跑（如 florida-zygisk：`127.0.0.1:8848`） | App 自带 `frida-server-arm64`（assets）解压到 `/data/local/tmp/andhook/`，`su` 启动，默认端口 `27042` |
| 启停 | 不由 App 管理 | App 内开关：启动 / 停止 / 状态 / 版本 |
| 配置 | host、port | 端口、二进制版本 |
| 探测 | `frida_device_manager` 连接 + 版本协商 | 同上 + PID 文件 + 看门狗 |
| 切换 | 停止当前 session → 改模式 → 重新连接 | 同 |

**附加检测**
- 端口占用检测（失败提示）
- 已知 hook 框架冲突提醒（检测到算法助手 Pro / jshook / 其它 zygisk frida 同时存在时，UI 警告"多套注入可能冲突"）
- frida 版本兼容性检查（client major == server major）

### 3.6 进程监控 / 自动注入

| 项 | 说明 |
|---|---|
| 发现 | 轮询 `/proc/*/cmdline`（1s 间隔，仅当有启用 App）；匹配包名 / `pkg:sub`（可配子进程） |
| 冻结处理 | 读 `/proc/<pid>/cgroup` 判断 cgroup freezer；冻结则跳过（可选：自动拉起目标） |
| attach | 走 `frida_device.attach(pid)`；失败重试退避：1s → 2s → 5s → 10s |
| 崩溃 / 退出审计 | 会话意外断开时写入 `CRASH` 或 `EXIT` 记录：Frida detach 原因、crash summary/report/pid/process/parameters、存活时长、已加载脚本与最后错误、logcat crash 快照；不熔断、不因崩溃暂停注入 |
| 目标重启 | 新 pid 出现 → 重新 attach + 装载脚本 |
| 手动操作 | 详情页按钮：强制 Attach / Detach / 重启 App |

### 3.7 记录系统

**记录结构**

```
Record {
  id: int64
  pkg: string
  pid: int
  time: int64
  type: string        // HOOK_RESULT / HOOK_PARAM / HOOK_PARAM_RESULT / HOOK_FIELD /
                      // RECORD_RETURN / RECORD_PARAM / RECORD_PARAM_RESULT / RECORD_FIELD /
                      // LOG / ERROR / EXT_ALGO / EXT_DIALOG / EXT_TOAST / ...
  subType: string     // 算法名/扩展子类
  className, methodName, fieldName: string?
  params: json
  result: json
  stack: string?
  extra: json
  script: string?     // 来源脚本名
  marked: bool
  read: bool
}
```

- **存储**：SQLite（`andhook.db`），表 `records` + 索引 `(pkg, time)`、`(pkg, type)`
- **容量**：每包上限（默认 20MB，可配）；超限环形删除最旧
- **查询**：按包、类型（支持逗号多类型）、关键字（类名/方法/值/extra）、脚本、时间范围、是否标记、是否已读；游标分页
- **全局审计中心**：顶部摘要卡（未读 / CRASH / EXIT / ERROR，`recordStats` 的 `unreadAudit/byType`）；默认审计筛选 `CRASH,EXIT,ERROR`；快捷 chips 审计/全部/Hook/扩展/网络/LOG；搜索；高级筛选（应用/脚本/时间 1h·24h·7d·全部/状态未读·已标记）；按日期分组卡片；CRASH/EXIT 高亮原因摘要与 `reasonName`，提供「查看会话日志」深链（`crashRecordId` 定位会话）；点击详情自动已读；长按多选批量标已读/添加标记/删除/取消
- **详情**：结构化展示 + 调用栈折叠 + 复制；标为已读/未读、标记、删除
- **导出与清空**：按当前筛选导出 JSON / JSONL，可经系统分享（`recordExport` 的 `share=true` 写入 `cacheDir/record_exports/` 并由 `LogShareProvider` 提供 content URI）；按当前筛选清空需二次确认；单包/全部清空仍可用
- **详情页双段折叠（v0.2.28）**：记录/日志 Tab 上滑 >12px 把状态/操作卡收起为紧凑状态条（状态点+注入状态/PID+延迟/自动重挂提示+错误图标+展开），回顶/顶部下拉/点击状态条展开；日志 Tab 继续上滑 >56px 把会话卡+级别 chips+搜索+统计折叠为一行紧凑工具栏（展开/会话/级别/搜索/筛选/跟随/更多），搜索图标展开并聚焦；回顶或手动展开恢复；动作进行中不折叠，程序化刷新/新日志不触发展开
- **悬浮窗**（可选）：WindowManager overlay 实时滚动（需要 `SYSTEM_ALERT_WINDOW` 或 su）

#### 日志（会话级 + 五级分级）

- **会话模型**：每次 Frida attach/spawn 创建一条 `log_sessions` 记录（`pkg, pid, process_name, frida_session_id, started_at, ended_at, end_type, end_reason, crash_record_id, scripts`）；`end_type` 为 `RUNNING / EXIT / CRASH / DETACHED / SERVICE_RESTART`（旧数据聚合为 `LEGACY`）。服务启动时把残留 `RUNNING` 会话标记为 `SERVICE_RESTART` 并写入一条结束日志。
- **日志行**：`logs` 表扩展 `session_id, pid, source(session|script|engine), extra`。`session_id=0` 的旧日志不迁移、不丢弃，在会话列表中显示为“历史日志（未关联会话）”桶。
- **级别归一化**：`debug`（含 trace/verbose）、`info`、`warn`（warning）、`error`（exception/severe）、`fatal`（critical/assert/wtf）。亮/暗主题下各有颜色、图标、徽标；日志正文不整行染色，采用左侧等级色条，`fatal` 额外高亮。
- **界面**：会话卡片显示当前/选中会话、状态、PID、时长、脚本与各级计数；点击可切换全部会话或单会话。支持级别标签、关键字搜索、脚本/来源筛选面板、游标分页与跟随最新；暂停时显示新日志提示；日志详情可复制。
- **导出与删除**：导出 TXT（含头部元数据）或 JSONL，经 `LogShareProvider` 分享；删除需二次确认并显示范围。可删除单会话、筛选结果或清空应用日志；运行中会话条目保留，只清空其日志；任何日志清理都不删除 `records` 中的 `CRASH` / `EXIT` 审计记录。
- **MCP**：`log_list` 支持会话/来源/级别/关键字/游标筛选；新增 `log_sessions`、`log_export`、`log_delete`、`log_session_delete`。危险删除必须 `confirm:true`，`log_export` 不触发系统分享。

### 3.8 工具

| 工具 | 说明 |
|---|---|
| **Smali 转配置** | 输入 `Lme/a/B;->f(Ljava/lang/String;I)Z` 或调用语句 → 解析 → 回填 HookConfig 表单 |
| **DEX 浏览器** | 选 APK / 已装应用 → 类列表（搜索）→ 方法/字段列表 → "生成 Hook 配置" / "复制签名" / "生成脚本片段" |
| **Frida 脚本导出** | 把 App 的 HookConfig 列表编译成 Frida JS 文件（可下载/复制） |
| **配置导入导出** | JSON（单 App / 全部）+ 备份恢复；可选密码加密 |
| **插件 APK 导出** | 远期（M9），不在本期 |

### 3.9 设置

- 注入源：外接（host/port，默认 `127.0.0.1:8848`）/ 内置（开关、端口 27042）
- 行为：开机自启、自动重挂、自动拉起
- 脚本：prelude 开关、脚本目录、默认模板
- 记录：每包上限、堆栈开关、Base64/Hex 开关、脱敏开关
- 外观：主题（跟随系统/浅/深）、语言（中文/英文）
- 关于：版本、frida-core 版本、github 链接、检查更新

---

## 4. 架构设计

### 4.1 分层

```
┌──────────────────────────── Flutter (Dart) ────────────────────────────┐
│ UI 层            features/  (home, app_detail, hook_edit, scripts,    │
│                              extensions, records, dex, settings)       │
│ 状态层           Riverpod (AsyncNotifier / StateNotifier)              │
│ 模型层           freezed + json_serializable (AppConfig, HookConfig,   │
│                  ExtensionConfig, Script, Record, Settings)            │
│ 桥接层           core/bridge: MethodChannel + EventChannel 客户端       │
│ 平台服务         core/services: 权限、文件选择、分享、通知、主题         │
└──────────────────────────────────┬──────────────────────────────────────┘
                    MethodChannel andhook/core   EventChannel andhook/events
┌──────────────────────────────────▼──────────────────────────────────────┐
│                      Android Native (Kotlin)                            │
│  HookCoreService ── Foreground Service（START_STICKY，常驻）             │
│   ├─ FridaEngine      JNI → libfrida-core.so（会话/脚本/消息回调）        │
│   ├─ ServerManager    外接连接 / 内置 frida-server 启停 + 看门狗          │
│   ├─ TargetWatcher    /proc 轮询、freezer 检查、attach 重试             │
│   ├─ ScriptManager    脚本读写、prelude、多脚本装载/热重载               │
│   ├─ RecordSink       SQLite 写入、环形清理、查询                       │
│   ├─ ConfigStore      配置读写（JSON 文件，Dart 同 schema）              │
│   ├─ McpServer        streamable-http MCP（127.0.0.1:18082，Bearer）    │
│   │                   tools/list + tools/call → HookFacade（与 UI 同一入口） │
│   └─ SuManager        su 调用封装（白名单命令）                          │
│  BootReceiver / 通知渠道 / Overlay（可选）                               │
└──────────────────────────────────┬──────────────────────────────────────┘
                                   │ JNI (C shim)
                    frida-core-devkit (android-arm64)
                    ↕ frida-server (外接 8848 / 内置 27042)

   MCP 客户端（Operit / AI / 脚本）
           │  http://127.0.0.1:18082/mcp  (Bearer token)
           ▼
    McpServer（Kotlin，同进程）──► HookFacade ──► FridaEngine / ScriptManager / RecordSink
                                    ▲
    Flutter UI ──MethodChannel──────┘   （UI 与 MCP 共用同一 Facade，状态经 EventChannel 互相同步）
```

### 4.2 为什么是「Kotlin 服务 + JNI」而不是「Dart FFI 直接调 frida-core」

| 考量 | Kotlin Service + JNI | Dart FFI |
|---|---|---|
| 后台存活 | Service 稳定，可前台服务 + START_STICKY | Flutter 后台 isolate 受限 |
| frida-core 线程回调 | JNI 回调收敛到 Handler/EventChannel | GLib 线程与 Dart isolate 交互复杂 |
| 架构清晰度 | UI（Flutter）/ 引擎（Kotlin）职责分明 | 全在 Dart，调试难 |
| 后续 MCP/HTTP | Kotlin 侧加本地 HTTP 服务容易 | 需额外包 |

> 结论：**Flutter 只做 UI，引擎放 Kotlin Service**。Dart FFI 方案仅作为备选不采用。

### 4.3 frida-core 集成

- 依赖：`frida-core-devkit-17.32.x-android-arm64`（`libfrida-core.so` + `frida-core.h`），放 `android/app/src/main/jniLibs/arm64-v8a/`
- JNI shim（C，`native/frida_jni.c`）导出：
  - `init/deinit`
  - `enumerate_apps` / `enumerate_processes`
  - `device_manager_new` / `add_remote_device(host:port)` / `enumerate_devices`
  - `attach(pid)` / `spawn(pkg)` / `resume(pid)`
  - `create_script(source, name)` / `load_script` / `unload_script` / `destroy`
  - `set_message_callback(session)` / `set_detached_callback`
- 回调线程：frida 的 GLib 线程 → JNI `JNIEnv`（AttachCurrentThread）→ Kotlin 静态回调 → `Handler(Looper.getMainLooper())` → EventChannel
- 版本：frida-core 与 frida-server **major 必须一致**；锁定 17.32.x

### 4.4 数据模型（Dart / Kotlin 共用 JSON）

```jsonc
// AppConfig
{
  "pkg": "com.ss.android.ugc.aweme",
  "appName": "抖音",
  "enabled": true,
  "autoAttach": true,
  "hooks": [ /* HookConfig */ ],
  "extensions": { /* ExtensionConfig */ },
  "scripts": [ /* ScriptRef */ ],
  "createdAt": 0, "updatedAt": 0
}

// HookConfig（对齐 SimpleHook）
{
  "mode": 0,
  "className": "", "methodName": "", "params": "",
  "fieldName": "", "fieldClassName": "",
  "resultValues": "", "hookPoint": "",
  "returnClassName": "", "fieldType": "",
  "desc": "", "enable": true
}

// ScriptRef
{ "name": "dy_ssl_bypass.js", "enabled": true, "updatedAt": 0 }

// Settings
{
  "injectMode": "external",          // external | embedded
  "host": "127.0.0.1", "port": 8848,
  "embeddedPort": 27042,
  "autostart": true, "autoAttach": true,
  "prelude": true,
  "maxRecordsMb": 20,
  "recordStack": true, "recordBase64": true, "recordHex": true
}
```

**存储位置**

```
/data/data/<app>/files/
  config/apps/<pkg>.json
  config/settings.json
  scripts/<pkg>/<name>.js
  records/andhook.db          (SQLite)
  logs/engine-<date>.log
/data/local/tmp/andhook/
  frida-server                (内置模式)
  frida-server.pid
  prelude.js
```

### 4.5 通信协议

**MethodChannel `andhook/core`**（Dart → Native）

| 方法 | 参数 | 返回 |
|---|---|---|
| `getStatus` | — | `{injectMode, server:{connected, version, host, port}, apps:[{pkg, pid, injected, scriptCount, lastError}]}` |
| `setInjectMode` | `{mode, host, port}` | `{ok}` |
| `testConnection` | `{host, port}` | `{ok, version}` |
| `startEmbedded` / `stopEmbedded` | — | `{ok, pid, version}` |
| `attach` / `detach` | `{pkg}` | `{ok}` |
| `relaunch` | `{pkg}` | `{ok}` |
| `setAppEnabled` | `{pkg, enabled}` | `{ok}` |
| `saveScript` | `{pkg, name, code}` | `{ok}` |
| `deleteScript` / `setScriptEnabled` | `{pkg, name, enabled}` | `{ok}` |
| `listScripts` | `{pkg}` | `[Script]` |
| `getRecords` | `{pkg?, type?, keyword?, offset, limit}` | `[Record]` |
| `clearRecords` | `{pkg?}` | `{ok}` |
| `getEngineLogs` | `{since, limit}` | `[LogLine]` |
| `exportConfig` / `importConfig` | `{json}` | `{ok}` |

**EventChannel `andhook/events`**（Native → Dart，推送）

```jsonc
{ "type": "status",  "data": { ... } }
{ "type": "record",  "data": { /* Record */ } }
{ "type": "log",     "data": { "pkg", "script", "level", "payload", "ts" } }
{ "type": "detached","data": { "pkg", "pid", "reason" } }
{ "type": "error",   "data": { "pkg", "message" } }
{ "type": "detached", "data": { "pkg", "pid", "reason", "reasonName", "crash", "type", "crashRecordId" } }
```

**可选 HTTP API**（本地 `127.0.0.1:18082`，供 MCP/自动化，二期）
- `GET /status`、`POST /attach`、`POST /script`、`GET /records` ...

### 4.6 线程模型

- UI：Flutter main isolate
- 引擎操作：Kotlin `Executors.newSingleThreadExecutor()`（按包串行）
- frida 回调：native 线程 → `Handler(main)` → EventChannel
- Watcher：`ScheduledExecutorService` 1s
- DB 写入：单线程队列（避免锁竞争）

### 4.7 文件与目录（App 私有 vs 共享）

- 配置/脚本/记录：App 私有（`filesDir`）—— 卸载即清，安全
- 导出文件：`/sdcard/Android/data/<pkg>/files/export/` 或 SAF
- 内置 frida-server：`/data/local/tmp/andhook/`（root 可执行）

---

## 5. MCP 控制面（内置，一等公民）

> 设计目标：**App 本身就是一台可被 AI/Operit 直接驱动的 Frida 管理器**。UI 能做的，MCP 都能做；MCP 做的，UI 实时可见（EventChannel 广播）。

### 5.1 协议与接入

| 项 | 值 |
|---|---|
| 传输 | **Streamable HTTP**（JSON-RPC 2.0 over HTTP，POST + `Accept: application/json, text/event-stream`；与 HookNext/jshook/ProxyPin MCP 完全同构） |
| 地址 | `http://127.0.0.1:18082/mcp`（可配端口/监听地址） |
| 鉴权 | `Authorization: Bearer <token>`；token 首次启动随机生成 48 位 hex，存 `settings.json`，设置页可查看/重置/复制 |
| 协议版本 | 优先协商 `2025-03-26`，兼容 `2025-06-18`、`2024-11-05` |
| serverInfo | `{"name":"andhook-mcp","version":"<appVersion>"}` |
| capabilities | `{"tools":{listChanged:false},"resources":{listChanged:false},"prompts":{}}` |
| 实现 | Kotlin 侧 `MCPHttpServer`（Ktor / NanoHTTPD / 自写 `ServerSocket`），**与 UI 共用 `HookCoreService` 的同一个 Facade**，不经过 Flutter |
| 生命周期 | 随 `HookCoreService` 启停；设置页有"启动/停止/端口/复制接入配置" |
| 日志 | 每次 MCP 调用写 `engine-log`（method、耗时、结果摘要），便于排障 |

**接入示例（Operit 导入）**

```json
{
  "mcpServers": {
    "andhook": {
      "type": "http",
      "url": "http://127.0.0.1:18082/mcp",
      "headers": { "Authorization": "Bearer <token>" }
    }
  }
}
```

> 注：本机地址用 `127.0.0.1`；若从另一台设备访问，可监听 `0.0.0.0` 并在同一 Wi‑Fi 用 `http://<手机IP>:18082/mcp`（默认只监听 loopback，需在设置里显式开启"局域网访问"）。

### 5.2 设计原则

1. **能力对等**：每个 MCP 工具 ↔ 一个 Facade 方法 ↔ 一个 MethodChannel 方法 ↔ 一个 UI 动作（四者一一对应，避免两套逻辑）
2. **有界返回**：分页/限长（`limit` 默认 20、最大 100；正文按 offset/limit 分块），**不返回全量 blob**
3. **非幂等操作有回执**：`attach`/`spawn`/`relaunch`/`importScript` 明确返回 `{ok, code, message, ...}`；`app_setSwitch` 等有幂等语义
4. **可观测**：所有写操作回传后状态（如 `attach` 后附带 `pid/sessionCount/loadedScripts`）
5. **失败可解释**：返回 `error.code`（如 `SERVER_OFFLINE`/`ATTACH_FAILED`/`FROZEN`/`SCRIPT_SYNTAX`）+ `message`
6. **安全**：只监听 loopback（默认）；Bearer token；不提供"执行任意 shell"工具；`su` 命令只走内置白名单

### 5.3 工具清单（Tool Surface）

> 命名规范：`<域>_<动作>`（与现有 MCP 生态一致：snake_case）。共 **约 42 个**。

#### A. 状态与生命周期（6）

| 工具 | 入参 | 返回 |
|---|---|---|
| `server_status` | — | 服务/引擎版本、injectMode、server 连接状态与版本、frida-core 版本、已注入 App 列表、MCP 版本 |
| `server_start` | `{mode?, host?, port?}` | 切换/启动注入源并连接 |
| `server_stop` | — | 断开 server，detach 全部 |
| `embedded_status` | — | 内置 frida-server 状态/pid/端口/版本 |
| `embedded_start` / `embedded_stop` | `{port?}` | 启动/停止内置 frida-server（需 su） |
| `device_info` | — | 设备信息、Android 版本、ABI、是否 root、su 可用性 |

#### B. 应用与总开关（8）

| 工具 | 入参 | 返回 |
|---|---|---|
| `app_list` | `{query?, onlyConfigured?, limit?, offset?}` | 已安装应用（名称/包名/版本/是否配置/运行状态/pid） |
| `app_get` | `{pkg}` | 单个 AppConfig + 运行状态 |
| `app_set_enabled` | `{pkg, enabled}` | 总开关（开启即触发 attach；关闭 detach + 卸载脚本） |
| `app_set_auto_attach` | `{pkg, enabled}` | 自动重挂开关 |
| `app_attach` | `{pkg}` | 立即 attach（返回 pid/session） |
| `app_detach` | `{pkg}` | 立即 detach |
| `app_relaunch` | `{pkg}` | force-stop + 拉起（需 root/SU） |

#### C. Frida 脚本仓库（7）

| 工具 | 入参 | 返回 |
|---|---|---|
| `script_list` | `{pkg}` | `[{name, alias?, enabled, loaded, size, updatedAt, lastError}]` |
| `script_get` | `{pkg, name}` | 源码全文 |
| `script_import` | `{pkg, name, code}` | 创建/更新；若已启用 → 热重载；返回 `{ok, reloaded}` |
| `script_delete` | `{pkg, name}` | 删除（若已加载先卸载） |
| `script_set_enabled` | `{pkg, name, enabled}` | 启用=装载；停用=卸载；互不影响的**多脚本并存** |
| `script_reload` | `{pkg, name?}` | 重新装载全部/单个脚本（不重启目标） |
| `script_templates` | — | 内置模板（空脚本 / Java Hook / native Hook / SSL bypass） |

#### D. Hook 配置（HookConfig）（7）

| 工具 | 入参 | 返回 |
|---|---|---|
| `hook_list` | `{pkg}` | HookConfig 列表（含 id/enable） |
| `hook_get` | `{pkg, id}` | 单条 |
| `hook_add` | `{pkg, config}` | 新增（返回 id） |
| `hook_update` | `{pkg, id, config}` | 更新 |
| `hook_delete` | `{pkg, id}` | 删除 |
| `hook_toggle` | `{pkg, id, enabled}` | 单条开关 |
| `hook_export_js` | `{pkg, id?}` / `{pkg, all?}` | 生成 Frida JS（返回源码或写入 `generated/`） |

#### E. 扩展（Extension）（3）

| 工具 | 入参 | 返回 |
|---|---|---|
| `extension_get` | `{pkg}` | 该 App 的 ExtensionConfig |
| `extension_patch` | `{pkg, patch}` | 部分更新（只改传入字段） |
| `extension_options` | — | 配置项元数据（key/group/type/default/说明/是否已实现） |

#### F. 记录与日志（11）

| 工具 | 入参 | 返回 |
|---|---|---|
| `record_list` | `{pkg?, type?, keyword?, since?, beforeId?, limit?}` | 摘要列表（不含大字段） |
| `record_get` | `{id}` | 单条详情（参数/结果/栈/extra） |
| `record_stats` | `{pkg?}` | 计数（按包/按类型） |
| `record_set_state` | `{ids[], field:"read"\|"marked", value}` | 批量标记 |
| `record_delete` | `{pkg?, type?, beforeId?, ids?, maxAffected≤500}` | 有界删除 |
| `record_clear` | `{pkg?}` | 清空（危险，需 `confirm:true`） |
| `log_list` | `{pkg?, sessionId?, script?, source?, level?, keyword?, since?, beforeId?, limit?}` | 会话/脚本/引擎日志（最新在前，返回 items/total/hasMore） |
| `log_sessions` | `{pkg, limit?}` | 注入会话列表（PID/进程/起止/结束类型原因/脚本/分级计数，含历史桶 id=0） |
| `log_export` | `{pkg, sessionId?, script?, source?, level?, keyword?, format?}` | 导出 TXT 或 JSONL 文本（MCP 不打开系统分享） |
| `log_delete` | `{pkg, sessionId?, script?, source?, level?, keyword?, beforeId?, ids?, confirm:true}` | 按范围删除日志（不影响 CRASH/EXIT） |
| `log_session_delete` | `{pkg, sessionId, confirm:true}` | 删除已结束会话及其日志（运行中拒绝） |

#### G. 抓包式查询（复用 Frida 网络 Hook，可选阶段 M6）（2）

| 工具 | 入参 | 返回 |
|---|---|---|
| `net_capture_start` / `net_capture_stop` | `{pkg?}` | 启动/停止内置网络 Hook（基于 `okhttp`/`HttpURLConnection`/Cronet 的 JS 采集器） |
| `net_list` / `net_body` | `{sessionId, afterId?, limit?}` / `{sessionId, id, part, offset, length}` | 流量列表 / 正文分块（与 ProxyPin/算法助手 的 MCP 语义对齐） |

> 抓包这块是否纳入首版见 §14 决策：**推荐做到 `net_*` 的最小集**，因为"Frida 脚本 + 抓包"是用户当前最痛点的闭环。

#### H. 配置与导出（4）

| 工具 | 入参 | 返回 |
|---|---|---|
| `config_export` | `{pkg?}` | 导出 JSON（单包或全部） |
| `config_import` | `{json, mode:"merge"\|"replace"}` | 导入 |
| `record_export` | `{pkg?, format:"json"\|"jsonl", limit?}` | 导出文件路径 |
| `mcp_info` | — | MCP 版本、token 指纹（不返回明文）、端口、工具计数 |

#### I. 诊断（2）

| 工具 | 入参 | 返回 |
|---|---|---|
| `diag_run` | `{check:"server"\|"su"\|"frida_version"\|"conflicts"}` | 诊断结果（如检测到其它 hook 框架冲突、版本不匹配） |
| `app_pid` | `{pkg}` | 当前 pid 列表（主进程 + 子进程） |

### 5.4 工具返回规范

```jsonc
// 成功
{ "ok": true, "data": { ... } }
// 失败
{ "ok": false, "error": { "code": "ATTACH_FAILED", "message": "process frozen by cgroup freezer", "hint": "先拉起目标 App" } }
```

- MCP 层仍用标准 `content: [{type:"text", text: json}]` + `structuredContent`（与 HookNext 一致）
- 大对象一律"摘要 + 游标"：`{items:[...], nextCursor/nextAfterId, total}`

### 5.5 MCP 与 UI 的一致性

- MCP 写操作 → 发 `EventChannel` 事件 → Flutter 页面实时刷新（无需用户手动刷新）
- UI 写操作 → 同样更新 Facade 状态 → MCP 读到的就是最新状态
- 冲突：Facade 方法加互斥（按 pkg 串行队列），避免 UI 与 MCP 同时 attach 打架

### 5.6 MCP 的安全策略

| 项 | 做法 |
|---|---|
| 监听 | 默认 `127.0.0.1`；LAN 访问需显式开启（设置开关 + 提示风险） |
| 鉴权 | Bearer token（48 hex），常量时间比较；失败 401 + 限速（10 次/分/IP） |
| 危险工具 | `record_clear`、`log_delete`、`log_session_delete`、`config_import(replace)`、`script_delete` 需 `confirm:true` |
| 不提供 | shell 执行、任意文件读写、su 任意命令 |
| 审计 | 调用日志（方法/耗时/成功失败），保留 7 天 |

### 5.7 MCP 实现要点（Kotlin）

```
core/mcp/
├─ McpServer.kt          HTTP server（loopback） + streamable-http 会话
├─ McpRouter.kt          method 分发：initialize / tools/list / tools/call
├─ McpTools.kt           工具注册表（name → schema + handler）
├─ JsonRpc.kt            JSON-RPC 2.0 编解码、错误码
└─ Auth.kt               Bearer 校验、限速
```

- `tools/list` 返回 JSON Schema（与 5.3 一一对应）
- `tools/call` 参数校验（必填/类型/范围），错误用 `isError:true`
- 长任务（attach/start embedded）用**同步返回 + 超时**（一般 < 2s）；超过 2s 的直接返回"已提交"并靠 `server_status` 轮询
- HTTP 保活：`Keep-Alive`，请求体上限 1 MB（脚本上传放宽到 512 KB × 2）
- 流式 SSE：仅用于"日志/记录推送"（可选 `resources/subscribe` 或 `notifications/message`）

### 5.8 MCP 工具与 UI 动作映射表（抽查）

| MCP 工具 | UI 位置 | Facade |
|---|---|---|
| `app_set_enabled` | 首页 App 行开关 | `appSetEnabled(pkg, on)` |
| `script_import` / `script_set_enabled` | 详情 Tab2 | `scriptImport` / `scriptEnable` |
| `hook_add` / `hook_toggle` | 详情 Tab1 | `hookAdd` / `hookToggle` |
| `extension_patch` | 详情 Tab3 | `extensionPatch` |
| `record_list` / `record_get` | 详情 Tab4 / 记录中心 | `recordList` / `recordGet` |
| `server_start` / `embedded_start` | 设置 · 注入源 | `serverStart` / `embeddedStart` |

---

## 6. 关键流程

### 6.1 首次启动
```
启动 → 检查权限（通知、存储、悬浮窗[可选]、su）→ 绑定 HookCoreService
→ 读取 settings → 按 injectMode 连 server（外接：探测 8848；内置：未启动则提示）
→ EventChannel 订阅 → 首页状态更新
```

### 6.2 开启某 App 总开关
```
UI 开关 → MethodChannel setAppEnabled(pkg,true) → 写 AppConfig
→ 若目标进程在跑 → FridaEngine.attach(pid) → create/load:
     prelude(java-bridge) → 所有 enabled 脚本
→ 状态回传 → UI 显示"已注入"
（若进程未跑 → 只记录配置，等 Watcher 发现启动）
```

### 6.3 脚本保存 / 启用（热重载）
```
保存 → 写文件 → 若 session 存在：
   卸载该脚本旧实例 → 重新 load（不重启目标）→ 若有编译错误 → EventChannel error
```

### 6.4 目标重启（自动重挂）
```
Watcher 1s：/proc/*/cmdline 匹配 pkg
→ 新 pid：attach → load prelude + scripts → 状态更新
→ 旧 session 收到 detached → 清理
```

### 6.5 内置 frida-server 启停
```
开关 ON → 检查 assets 是否存在 frida-server-arm64
→ 解压到 /data/local/tmp/andhook/（chmod 755）→ su -c "nohup ... -l 127.0.0.1:27042 >/dev/null 2>&1 &"
→ 写 pid 文件 → 探活（connect + version）→ 状态"运行中"
→ 看门狗每 5s 检查进程 / 自动重启（最多 N 次）
开关 OFF → kill $(cat pid) → 清理
```

### 6.6 崩溃 / 退出审计（无熔断）
```
Frida session detached / watcher process_gone / session_dead
→ 记录 CRASH（process_terminated + 非空 crash summary）或 EXIT
→ extra: reason/reasonName/source/crash summary/report/pid/process/parameters/
         sessionUptimeMs/scripts(loadedAt, ageMs, lastError, lastLog)/
         targetAliveAtDetach/logcat
→ 写 RecordSink(CRASH/EXIT) + EngineLog；EventChannel record/detached
→ 不计数、不熔断、不暂停自动注入
```

### 6.7 记录写入
```
脚本 send({type:'record', ...}) 或 HookConfig 模板 send()
→ Kotlin RecordSink 收 → 写 SQLite（批量 200ms 落盘）+ 内存环形（UI 实时）
→ EventChannel record → Flutter 记录页增量刷新
```

---

## 7. HookConfig → Frida JS 生成规则

### 7.1 生成模板

```js
Java.perform(function () {
  var C = Java.use('com.example.Account');
  var m = C.isVip.overload();            // 无参
  m.implementation = function () {
    return true;                          // mode 0
  };
});
```

### 7.2 模式映射

| mode | 生成逻辑 |
|---|---|
| 0 返回值 | `var r = this.M.call(this, ...); return <value>;`（注意保持原调用或直接 return） |
| 1 参数值 | 保存 `arguments`，`arguments[i] = <value>`，再调用原方法 |
| 2 拦截 | 直接 `return <default>`（boolean→false, int→0, 对象→null） |
| 3 静态字段 | `C.FIELD.value = <value>;`（或绑定方法 before/after 赋值） |
| 4 实例字段 | 在方法 implementation 里 `this.FIELD.value = <value>` |
| 5~9 记录 | 调原方法后 `send({type:'record', ...})`；参数同理 |
| 10 返回值+ | `return Java.use('<returnClassName>').$new(JSON.parse('<json>'))` 或 Gson 等价；简化用 JSON 对象 |

### 7.3 值转换（生成器内）

```js
function toValue(v) {
  if (/^(true|false)$/.test(v)) return v;
  if (v === 'null') return 'null';
  if (v === 'empty') return "''";
  if (/^-?\d+L$/.test(v)) return v;                 // 42L
  if (/^-?\d+(\.\d+)?[fd]$/.test(v)) return v;      // 3.14f
  if (/^-?\d+b$/.test(v)) return v;                 // 7b
  if (/^-?\d+short$/.test(v)) return v;             // 12short
  if (/^.$c$/.test(v)) return "'" + v[0] + "'";     // ac
  if (/s$/.test(v) && /^\d+s$/.test(v)) return "'" + v.slice(0,-1) + "'"; // 10086s
  return JSON.stringify(v);
}
```

### 7.4 匹配展开

```
methodName == "*"  → C.class.getDeclaredMethods() 遍历（生成多个 overload）
params == "*"      → m.overloads 全部
params == ""       → m.overload()（无参）
否则按逗号 split → overload('java.lang.String','int')
```

### 7.5 随机字符串（返回值）

见 3.2.2 JSON；生成器内用 Frida 的 `Java.use('java.util.UUID')` 或 JS `Math.random` 实现，按 `key`/`updateTime` 缓存（简单版：每进程一个 Map）。**简化**：用 `Interceptor` 外的一个 JS Map 缓存，`updateTime=-1` 每次生成。

---

## 8. 持久化与保活

| 手段 | 说明 |
|---|---|
| Foreground Service | `startForeground` + 常驻通知；`START_STICKY` |
| BootReceiver | `RECEIVE_BOOT_COMPLETED` → 启动服务 |
| 电池优化 | 引导用户加白名单（`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` 提示） |
| root 开机脚本（可选） | 用户手动开启：`/data/adb/service.d/99-andhook.sh` 仅启动内置 server；App 侧服务仍由 BootReceiver 拉起 |
| 目标重启 | Watcher 自动 attach |
| 崩溃/退出记录 | 记录真实崩溃与退出原因，快速定位反调试或脚本问题 |

---

## 9. 安全与合规

- 仅用于**用户自有或获明确授权**应用的调试/研究；首次启动显示合规声明
- 所有数据本地存储，**不上传**；导出由用户主动触发
- 记录默认支持脱敏（Authorization/Cookie/关键字），可配
- su 命令白名单，不执行用户输入拼装命令
- 配置文件/备份可选密码加密（二期）
- 不内置任何破解目标内容（HookConfig 模板为空，由用户自建）

---

## 10. 非功能需求

| 项 | 指标 |
|---|---|
| 常驻内存 | 服务 + frida-core < 80 MB |
| 启动/attach 耗时 | attach < 1.5s；脚本 load < 500ms |
| Watcher 开销 | 轮询间隔 1s，CPU < 1% |
| 兼容 | Android 8–16（minSdk 26，targetSdk 36），arm64-v8a（首版仅 arm64） |
| 稳定性 | 单脚本异常不影响其它；引擎崩溃自重启；目标崩溃时记录而不熔断 |
| 体积 | APK < 40 MB（flutter engine + frida-core + assets frida-server ~10MB） |
| 可观测 | 引擎日志（attach/load/error/崩溃）本地文件 + UI |

---

## 11. 构建与发布（GitHub Actions，Flutter）

### 10.1 仓库结构

```
AndHook/
├─ lib/                       Flutter 代码
│  ├─ main.dart
│  ├─ app.dart (router/theme)
│  ├─ features/…              home, app_detail, hook_edit, scripts, extensions,
│  │                          records, dex, settings
│  ├─ core/models/            freezed 模型
│  ├─ core/state/             Riverpod providers
│  ├─ core/bridge/            MethodChannel / EventChannel
│  └─ core/widgets/
├─ android/
│  ├─ app/src/main/kotlin/…   HookCoreService, FridaEngine, ServerManager,
│  │                          TargetWatcher, ScriptManager, RecordSink, SuManager
│  ├─ app/src/main/jniLibs/arm64-v8a/libfrida-core.so
│  └─ app/src/main/cpp/frida_jni.c (CMake)
├─ assets/
│  ├─ frida-server-arm64      (17.32.1)
│  └─ prelude/java_bridge.js  (frida-java-bridge bundle)
├─ .github/workflows/
│  ├─ ci.yml                  analyze + test (PR)
│  └─ release.yml             tag 触发 → build APK → GitHub Release
└─ pubspec.yaml
```

### 10.2 `release.yml` 设计

```yaml
name: release
on:
  push:
    tags: ['v*']
    branches: [main]      # main 只出 debug/artifact，不打 release

jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
        with: { submodules: recursive }
      - uses: actions/setup-java@v4   # Temurin 17
        with: { distribution: temurin, java-version: 17 }
      - uses: subosito/flutter-action@v2
        with: { channel: stable, cache: true }
      - name: Fetch frida-core-devkit
        run: |
          curl -L -o /tmp/devkit.tar.xz <frida-core-devkit-17.32.x-android-arm64.tar.xz url>
          tar -xf /tmp/devkit.tar.xz -C android/app/src/main/jniLibs/arm64-v8a/
      - name: Build native shim (NDK)
        run: ./gradlew :app:externalNativeBuildRelease
      - run: flutter pub get
      - run: flutter build apk --release --split-per-abi --dart-define=APP_VERSION=${{ github.ref_name }}
      - uses: softprops/action-gh-release@v2
        with:
          files: build/app/outputs/flutter-apk/*.apk
```

- **签名**：secrets `KEYSTORE_BASE64` / `STORE_PASSWORD` / `KEY_ALIAS` / `KEY_PASSWORD` → 解码到 `android/app/keystore.jks` + `key.properties`
- **版本**：`pubspec.yaml` version；tag `v1.2.3` → versionName 1.2.3
- **CI（PR）**：`flutter analyze` + `flutter test` + `flutter build apk --debug`
- **checksum**：frida-core devkit 下载后校验 SHA-256

### 10.3 依赖（pubspec）

- `flutter_riverpod`
- `go_router`
- `freezed_annotation` + `json_annotation`（+ build_runner 生成）
- `path_provider`、`shared_preferences`（或统一 JSON 文件）
- `sqflite`（记录）
- `file_picker` / `share_plus`
- `flutter_highlight` / `code_text_field`（脚本编辑，可选）
- `permission_handler`、`flutter_overlay_window`（悬浮窗，可选）

---

## 12. 里程碑与验收

| 阶段 | 内容 | 验收 |
|---|---|---|
| **M0 骨架** | Flutter 工程 + 路由/主题/状态 + 设置页（占位） + Kotlin Service 空壳 + MethodChannel 打通 | App 能装能开，状态能刷新 |
| **M1 注入源** | 外接连接（默认 8848）+ 状态/版本；内置 server 启停（27042） | 分别连上两种 server，显示版本 |
| **M2 目标注入** | 应用列表、总开关、手动 attach/detach、运行状态 | 手动 attach 抖音成功 |
| **M3 脚本** | 脚本仓库（增删改查/启用/导入）+ prelude + 热重载 + 日志 | 抖音加载 `bypass6.js` 稳定，抓包 200 |
| **M4 记录** | 记录通道 + SQLite + 记录页（筛选/详情/清空） | 记录可查可清 |
| **M5 MCP 控制面（核心）** | Kotlin `McpServer`（streamable-http + Bearer）+ `tools/list`/`tools/call` + 工具集 A/B/C/F/H（状态、应用、脚本、记录、配置导出）+ 设置页 MCP 面板（端口/token/复制接入配置/启停）+ 调用审计 | Operit 导入 `http://127.0.0.1:18082/mcp` 后，能 `server_status`、`app_list`、`script_import`、`script_set_enabled`、`record_list`，与 UI 状态实时同步 |
| **M6 HookConfig** | 模型 + 编辑表单 + Smali 解析 + JS 生成器 + 执行 + MCP `hook_*` | mode 0/1/2/5~9 生效；MCP 可增删改配置 |
| **M7 扩展** | ExtensionConfig 模型 + 扩展页 + 子集实现 + MCP `extension_*` | 摘要/Cipher/弹窗/签名等能记录 |
| **M8 持久化** | BootReceiver、自动重挂、崩溃/退出审计、省电引导 | 重启后自动注入；崩溃原因可追溯 |
| **M9 工具与抓包** | DEX 浏览器、导入导出、Frida 脚本导出；MCP `net_capture_*`/`net_*`（可选） | 导出可用；抓包最小闭环 |
| **M10 打磨** | 悬浮窗、主题、i18n、README、MCP 工具文档；可选 zygisk gadget 注入 | — |

## 13. 风险与对策

| 风险 | 对策 |
|---|---|
| frida-core 与 frida-server 版本不匹配 | 锁 17.32.x；启动时检查 major |
| Android 16 后台限制/悬浮窗限制 | 前台服务 + 用户引导授权 |
| su 授权失败/被拒 | 明确错误提示；无 root 时仅外接模式可用（不行，内置需要 su） |
| 与已装 hook 框架冲突（算法助手 Pro/jshook/florida） | 启动时探测并警告；建议停用其它注入 |
| 脚本导致目标崩溃（如 tp-io 线程 SIGSEGV） | CRASH 记录定位崩溃前脚本；脚本错误隔离；脚本规范（attach+onLeave，不 replace） |
| 记录数据爆炸 | 每包上限 + 环形删除 + 可关闭堆栈/Base64 |
| ARM64 PAC/BTI | 脚本规范文档 + 生成器不用 `Interceptor.replace` 入口 |
| frida-java-bridge 体积 | prelude 只在有 Java Hook 时加载 |
| 多 ABI | 首版只 arm64-v8a；后续 split-per-abi |
| 记录 VS 内存 | 批量写入 + 环形缓冲 |

---
| MCP 被外部恶意调用 | 默认只监听 127.0.0.1；Bearer token；失败限速；危险工具需 confirm；LAN 开关默认关 |
| MCP 与 UI 并发写冲突 | Facade 按 pkg 串行队列 + 状态变更广播 |
| MCP 返回过大拖垮客户端 | 所有列表分页 + 正文分块；大对象只给摘要+游标 |
| 工具描述/schema 与实现不一致 | 工具注册表单一数据源（schema 由 Kotlin 生成，测试校验） |

## 14. 决策与开放问题

### 14.1 已定（按“最优”拍板）
- ✅ **MCP 纳入首版核心（M5）**：Kotlin 侧内置 streamable-http MCP，默认 `127.0.0.1:18082/mcp`，Bearer token；与 UI 共用 Facade
- ✅ **记录存储**：SQLite 主存 + 导出 JSONL
- ✅ **HookConfig → JS**：生成到内存加载，但同时在脚本列表标记 `generated`，可一键转存为普通脚本
- ✅ **prelude**：默认启用 `frida-java-bridge` bundle（仅当存在 Java Hook 配置/脚本声明需要 Java 时加载）
- ✅ **子进程**：默认只主进程；`autoAttachSubprocess` 可配
- ✅ **内置 frida-server 版本**：首版固定 17.32.x；后续允许导入替换
- ✅ **多语言**：首版中/英
- ✅ **DEX 浏览器**：轻量枚举（dex header + 类/方法/字段名 + 签名），不反编译
- ✅ **安全**：仅 loopback + token；不提供 shell 执行类工具

### 14.2 待定（不阻塞 M0–M5）
1. 悬浮窗是否需要（默认做“可选开关”，权限引导）
2. 抓包工具（`net_*`）是否纳入 M9（推荐做最小集）
3. 插件 APK 导出（SimpleHook 有）是否做（远期 M10+）
4. 是否支持 `spawn` 启动（先 attach 还是 spawn 再 resume；抖音场景 attach 足够）

## 附录 A：与 SimpleHook 的对照

| 能力 | SimpleHook | AndHook |
|---|---|---|
| 配置化 Java Hook | ✅（10 模式） | ✅（同构 11 模式） |
| 扩展功能（算法/弹窗/环境） | ✅ 很全 | ✅ 对齐字段，首版实现子集 |
| 记录/搜索/标记/悬浮窗 | ✅ | ✅ |
| 导出（Frida JS/插件 APK/配置） | ✅ | ✅ Frida JS/配置/备份（插件 APK 远期） |
| DEX 浏览器 / Smali 转配置 | ✅ | ✅ |
| Native Hook | ❌ | ✅（Frida） |
| Frida 脚本管理 | ❌（仅导出） | ✅ 多脚本仓库 + 热重载 + 日志 |
| 注入源 | LSPosed 框架 | 外接 frida-server / 内置 frida-server |
| 持久化 | 框架作用域 + 重启目标 | + 自动重挂 + 崩溃/退出审计 + 开机自启 |
| UI 技术 | Kotlin + Compose | **Flutter** |
| MCP 控制面 | ❌ | ✅ 内置 streamable-http，56 个工具 |
| AI/自动化驱动 | ❌ | ✅ Operit 等 MCP 客户端直连 |
