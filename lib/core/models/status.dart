// Runtime status models (engine status / installed apps / device info).

class ServerInfo {
  const ServerInfo({
    this.connected = false,
    this.version = '',
    this.host = '127.0.0.1',
    this.port = 8848,
    this.clientVersion = '',
    this.error = '',
  });

  final bool connected;
  final String version;
  final String host;
  final int port;
  final String clientVersion;
  final String error;

  factory ServerInfo.fromJson(Map<String, dynamic> j) => ServerInfo(
        connected: j['connected'] == true,
        version: _s(j['version']),
        host: j['host'] is String ? j['host'] as String : '127.0.0.1',
        port: j['port'] is int ? j['port'] as int : 8848,
        clientVersion: _s(j['clientVersion']),
        error: _s(j['error']),
      );
}

class EmbeddedInfo {
  const EmbeddedInfo({
    this.running = false,
    this.pid = 0,
    this.port = 27042,
    this.version = '',
    this.assetAvailable = false,
  });

  final bool running;
  final int pid;
  final int port;
  final String version;
  final bool assetAvailable;

  factory EmbeddedInfo.fromJson(Map<String, dynamic> j) => EmbeddedInfo(
        running: j['running'] == true,
        pid: j['pid'] is int ? j['pid'] as int : 0,
        port: j['port'] is int ? j['port'] as int : 27042,
        version: _s(j['version']),
        assetAvailable: j['assetAvailable'] == true,
      );
}

class AppRuntime {
  const AppRuntime({
    required this.pkg,
    this.pid = 0,
    this.injected = false,
    this.scriptCount = 0,
    this.loadedScripts = const [],
    this.fuse = false,
    this.fuseReason = '',
    this.lastError = '',
  });

  final String pkg;
  final int pid;
  final bool injected;
  final int scriptCount;
  final List<String> loadedScripts;
  final bool fuse;
  final String fuseReason;
  final String lastError;

  factory AppRuntime.fromJson(Map<String, dynamic> j) => AppRuntime(
        pkg: _s(j['pkg']),
        pid: j['pid'] is int ? j['pid'] as int : 0,
        injected: j['injected'] == true,
        scriptCount: j['scriptCount'] is int ? j['scriptCount'] as int : 0,
        loadedScripts: (j['loadedScripts'] as List? ?? const [])
            .map((e) => e.toString())
            .toList(),
        fuse: j['fuse'] == true,
        fuseReason: _s(j['fuseReason']),
        lastError: _s(j['lastError']),
      );
}

class McpInfo {
  const McpInfo({
    this.running = false,
    this.port = 18082,
    this.lan = false,
    this.toolCount = 0,
    this.tokenFingerprint = '',
    this.requests = 0,
  });

  final bool running;
  final int port;
  final bool lan;
  final int toolCount;
  final String tokenFingerprint;
  final int requests;

  factory McpInfo.fromJson(Map<String, dynamic> j) => McpInfo(
        running: j['running'] == true,
        port: j['port'] is int ? j['port'] as int : 18082,
        lan: j['lan'] == true,
        toolCount: j['toolCount'] is int ? j['toolCount'] as int : 0,
        tokenFingerprint: _s(j['tokenFingerprint']),
        requests: j['requests'] is int ? j['requests'] as int : 0,
      );
}

class RootInfo {
  const RootInfo({
    this.active = false,
    this.suPresent = false,
    this.manager = '',
    this.reason = '',
    this.checkedAt = 0,
  });

  final bool active;
  final bool suPresent;
  final String manager;
  final String reason;
  final int checkedAt;

  factory RootInfo.fromJson(Map<String, dynamic> j) => RootInfo(
        active: j['active'] == true,
        suPresent: j['suPresent'] == true,
        manager: _s(j['manager']),
        reason: _s(j['reason']),
        checkedAt: j['checkedAt'] is int ? j['checkedAt'] as int : 0,
      );
}

class EngineStatus {
  const EngineStatus({
    this.injectMode = 'external',
    this.root = const RootInfo(),
    this.server = const ServerInfo(),
    this.embedded = const EmbeddedInfo(),
    this.mcp = const McpInfo(),
    this.apps = const [],
    this.fridaVersion = '',
    this.serviceRunning = true,
  });

  final String injectMode;
  final RootInfo root;
  final ServerInfo server;
  final EmbeddedInfo embedded;
  final McpInfo mcp;
  final List<AppRuntime> apps;
  final String fridaVersion;
  final bool serviceRunning;

  factory EngineStatus.fromJson(Map<String, dynamic> j) => EngineStatus(
        injectMode: _s(j['injectMode'], 'external'),
        root: j['root'] is Map
            ? RootInfo.fromJson(Map<String, dynamic>.from(j['root'] as Map))
            : const RootInfo(),
        server: j['server'] is Map
            ? ServerInfo.fromJson(Map<String, dynamic>.from(j['server'] as Map))
            : const ServerInfo(),
        embedded: j['embedded'] is Map
            ? EmbeddedInfo.fromJson(
                Map<String, dynamic>.from(j['embedded'] as Map))
            : const EmbeddedInfo(),
        mcp: j['mcp'] is Map
            ? McpInfo.fromJson(Map<String, dynamic>.from(j['mcp'] as Map))
            : const McpInfo(),
        apps: (j['apps'] as List? ?? const [])
            .whereType<Map>()
            .map((e) => AppRuntime.fromJson(Map<String, dynamic>.from(e)))
            .toList(),
        fridaVersion: _s(j['fridaVersion']),
        serviceRunning: j['serviceRunning'] is bool
            ? j['serviceRunning'] as bool
            : true,
      );
}

/// One row of the installed-app list on the home page.
class InstalledApp {
  const InstalledApp({
    required this.pkg,
    required this.label,
    this.icon = '',
    this.versionName = '',
    this.versionCode = 0,
    this.targetSdk = 0,
    this.firstInstall = 0,
    this.system = false,
    this.configured = false,
    this.enabled = false,
    this.autoAttach = true,
    this.hookCount = 0,
    this.scriptCount = 0,
    this.pid = 0,
    this.injected = false,
    this.fuse = false,
    this.lastError = '',
  });

  final String pkg;
  final String label;
  final String icon;
  final String versionName;
  final int versionCode;
  final int targetSdk;
  final int firstInstall;
  final bool system;
  final bool configured;
  final bool enabled;
  final bool autoAttach;
  final int hookCount;
  final int scriptCount;
  final int pid;
  final bool injected;
  final bool fuse;
  final String lastError;

  InstalledApp copyWith({bool? enabled, bool? injected, int? pid, bool? fuse, String? lastError}) => InstalledApp(
        pkg: pkg,
        label: label,
        icon: icon,
        versionName: versionName,
        versionCode: versionCode,
        targetSdk: targetSdk,
        firstInstall: firstInstall,
        system: system,
        configured: configured,
        enabled: enabled ?? this.enabled,
        autoAttach: autoAttach,
        hookCount: hookCount,
        scriptCount: scriptCount,
        pid: pid ?? this.pid,
        injected: injected ?? this.injected,
        fuse: fuse ?? this.fuse,
        lastError: lastError ?? this.lastError,
      );

  factory InstalledApp.fromJson(Map<String, dynamic> j) => InstalledApp(
        pkg: _s(j['pkg']),
        label: _s(j['label']),
        icon: _s(j['icon']),
        versionName: _s(j['versionName']),
        versionCode: j['versionCode'] is int ? j['versionCode'] as int : 0,
        targetSdk: j['targetSdk'] is int ? j['targetSdk'] as int : 0,
        firstInstall: j['firstInstall'] is int ? j['firstInstall'] as int : 0,
        system: j['system'] == true,
        configured: j['configured'] == true,
        enabled: j['enabled'] == true,
        autoAttach: j['autoAttach'] is bool ? j['autoAttach'] as bool : true,
        hookCount: j['hookCount'] is int ? j['hookCount'] as int : 0,
        scriptCount: j['scriptCount'] is int ? j['scriptCount'] as int : 0,
        pid: j['pid'] is int ? j['pid'] as int : 0,
        injected: j['injected'] == true,
        fuse: j['fuse'] == true,
        lastError: _s(j['lastError']),
      );
}

String _s(dynamic v, [String fallback = '']) =>
    v is String ? v : (v == null ? fallback : v.toString());