

/// Lightweight bilingual strings (zh / en) for the first release.
class S {
  const S(this.zh);

  final bool zh;

  String t(String cn, String en) => zh ? cn : en;

  String get appName => 'AndHook';
  String get home => t('首页', 'Home');
  String get records => t('记录', 'Records');
  String get scripts => t('脚本', 'Scripts');
  String get settings => t('设置', 'Settings');

  // Home
  String get searchApps => t('搜索应用 / 包名', 'Search app / package');
  String get onlyConfigured => t('仅已配置', 'Configured only');
  String get showSystem => t('显示系统应用', 'System apps');
  String get noApps => t('没有匹配的应用', 'No matching apps');
  String get addApp => t('添加应用', 'Add app');
  String get enabled => t('已启用', 'Enabled');
  String get disabled => t('未启用', 'Disabled');
  String get running => t('运行中', 'Running');
  String get injected => t('已注入', 'Injected');
  String get notRunning => t('未运行', 'Not running');
  String get fused => t('已熔断', 'Fused');
  String get refresh => t('刷新', 'Refresh');

  // Status card
  String get server => t('注入源', 'Injection source');
  String get external => t('外接 frida-server', 'External frida-server');
  String get embedded => t('内置 frida-server', 'Built-in frida-server');
  String get connected => t('已连接', 'Connected');
  String get disconnected => t('未连接', 'Disconnected');
  String get connect => t('连接', 'Connect');
  String get disconnect => t('断开', 'Disconnect');
  String get start => t('启动', 'Start');
  String get stop => t('停止', 'Stop');
  String get testConnection => t('测试连接', 'Test connection');
  String get host => t('主机', 'Host');
  String get port => t('端口', 'Port');
  String get rootActive => t('Root 已激活', 'Root active');
  String get rootInactive => t('Root 未激活', 'Root inactive');
  String get rootRecheck => t('重新检测 Root', 'Re-check root');
  String get rootChecking => t('正在检测 Root…', 'Checking root…');

  // App detail tabs
  String get tabHooks => t('Hook 配置', 'Hooks');
  String get tabScripts => t('Frida 脚本', 'Frida scripts');
  String get tabExtensions => t('扩展', 'Extensions');
  String get tabRecords => t('记录', 'Records');
  String get tabLogs => t('日志', 'Logs');

  // Actions
  String get attach => t('强制 Attach', 'Attach');
  String get detach => t('Detach', 'Detach');
  String get relaunch => t('重启应用', 'Relaunch');
  String get clearFuse => t('恢复熔断', 'Clear fuse');
  String get save => t('保存', 'Save');
  String get cancel => t('取消', 'Cancel');
  String get delete => t('删除', 'Delete');
  String get add => t('新增', 'Add');
  String get edit => t('编辑', 'Edit');
  String get export => t('导出', 'Export');
  String get import => t('导入', 'Import');
  String get clear => t('清空', 'Clear');
  String get copy => t('复制', 'Copy');
  String get copied => t('已复制', 'Copied');
  String get ok => t('确定', 'OK');
  String get close => t('关闭', 'Close');
  String get more => t('更多', 'More');

  // Records
  String get allTypes => t('全部类型', 'All types');
  String get keyword => t('关键字（类名 / 方法 / 值）', 'Keyword (class / method / value)');
  String get noRecords => t('暂无记录', 'No records');
  String get exportJson => t('导出 JSON', 'Export JSON');
  String get exportJsonl => t('导出 JSONL', 'Export JSONL');
  String get clearRecords => t('清空记录', 'Clear records');

  // Scripts
  String get newScript => t('新建脚本', 'New script');
  String get templates => t('模板', 'Templates');
  String get scriptName => t('脚本文件名（.js）', 'Script file name (.js)');
  String get scriptCode => t('脚本代码', 'Script code');
  String get saveAndApply => t('保存并生效', 'Save & apply');
  String get noScripts => t('暂无脚本', 'No scripts');
  String get logs => t('运行日志', 'Runtime logs');

  // Settings
  String get settingsInjection => t('注入源', 'Injection');
  String get settingsBehavior => t('行为', 'Behavior');
  String get settingsScript => t('脚本', 'Scripts');
  String get settingsRecord => t('记录', 'Records');
  String get settingsMcp => t('MCP 控制面', 'MCP control plane');
  String get settingsAppearance => t('外观', 'Appearance');
  String get settingsAbout => t('关于', 'About');
  String get autostart => t('开机自启', 'Start on boot');
  String get autoAttach => t('自动重挂', 'Auto re-attach');
  String get injectSuccessNotify => t('注入成功弹窗提示', 'Popup on injection success');
  String get injectSuccessNotifyDesc => t('整体注入成功时弹出系统通知横幅，便于确认是否注入成功', 'Show a heads-up notification when injection succeeds');
  String get backGuard => t('返回键防误触', 'Prevent accidental back exit');
  String get backGuardDesc => t('主界面需在 2 秒内连续按两次返回键才退出；其他主 Tab 按返回先回到首页', 'On the Home tab, press Back twice within 2 seconds to exit; other main tabs return to Home first');
  String get pressBackAgainToExit => t('再按一次返回键退出 AndHook', 'Press Back again to exit AndHook');
  String get autoRelaunch => t('自动拉起目标', 'Auto relaunch target');
  String get spawnRelaunch => t('重启时抢先注入（spawn）', 'Early inject on relaunch (spawn)');
  String get spawnRelaunchDesc => t('用 Frida spawn 在应用启动前注入；部分加固/反调试应用会闪退，默认关闭，改为系统启动后自动注入（更稳）', 'Inject via Frida spawn before app start; some hardened apps exit immediately. Default off — cold start then auto-attach is safer.');
  String get prelude => t('注入 prelude（frida-java-bridge）', 'Inject prelude (frida-java-bridge)');
  String get maxRecordsMb => t('每包记录上限 (MB)', 'Max records per package (MB)');
  String get recordStack => t('记录堆栈', 'Record stack traces');
  String get recordBase64 => t('Base64 辅助', 'Base64 helper');
  String get recordHex => t('Hex 辅助', 'Hex helper');
  String get mcpEnabled => t('启用 MCP 服务', 'Enable MCP server');
  String get mcpLan => t('允许局域网访问（有风险）', 'Allow LAN access (risky)');
  String get mcpToken => t('Bearer Token', 'Bearer Token');
  String get reset => t('重置', 'Reset');
  String get theme => t('主题', 'Theme');
  String get language => t('语言', 'Language');
  String get themeSystem => t('跟随系统', 'System');
  String get themeLight => t('浅色', 'Light');
  String get themeDark => t('深色', 'Dark');
  String get chinese => t('中文', '中文');
  String get english => t('English', 'English');
  String get fuseThreshold => t('熔断阈值（连续失败次数）', 'Fuse threshold (failures)');
  String get mcpCopyConfig => t('复制接入配置', 'Copy client config');
  String get mcpRunning => t('运行中', 'Running');
  String get mcpStopped => t('已停止', 'Stopped');
  String get mcpTools => t('已注册工具', 'Registered tools');
  String get aboutVersion => t('版本', 'Version');
  String get aboutFrida => t('frida-core 版本', 'frida-core version');
  String get github => t('GitHub 仓库', 'GitHub repository');
  String get dexBrowser => t('DEX 浏览器', 'DEX browser');
  String get smaliToConfig => t('Smali 转配置', 'Smali to config');

  // Common hints
  String get loading => t('加载中…', 'Loading…');
  String get failed => t('操作失败', 'Operation failed');
  String get saved => t('已保存', 'Saved');
  String get confirmDelete => t('确认删除？', 'Delete?');
  String get complianceNotice => t(
        '仅用于你自有或已获明确授权的应用调试与研究，所有数据仅保存在本机。',
        'For debugging/research on apps you own or are authorized to test. All data stays on this device.',
      );
  String get accept => t('我已了解', 'I understand');
}

const zhStrings = S(true);
const enStrings = S(false);

S stringsFor(String locale) => locale == 'en' ? enStrings : zhStrings;