/// Global settings stored at `filesDir/config/settings.json`.
/// Schema mirrors DESIGN.md §4.4 and is shared with Kotlin `ConfigStore`.
class Settings {
  const Settings({
    required this.injectMode,
    required this.host,
    required this.port,
    required this.embeddedPort,
    required this.autostart,
    required this.autoAttach,
    required this.autoRelaunch,
    required this.spawnRelaunch,
    required this.autoAttachSubprocess,
    this.autoDexDumpDefault = false,
    required this.prelude,
    required this.notifyOnInjectSuccess,
    required this.backGuard,
    required this.maxRecordsMb,
    required this.recordStack,
    required this.recordBase64,
    required this.recordHex,
    required this.redact,
    required this.fuseThreshold,
    required this.mcpEnabled,
    required this.mcpPort,
    required this.mcpLan,
    required this.mcpToken,
    required this.theme,
    required this.locale,
    Map<String, dynamic>? extra,
  }) : _extra = extra ?? const {};

  final String injectMode; // external | embedded
  final String host;
  final int port;
  final int embeddedPort;
  final bool autostart;
  final bool autoAttach;
  final bool autoRelaunch;
  final bool spawnRelaunch;
  final bool autoAttachSubprocess;
  /// Default for newly configured apps (off by default; existing app choices are unchanged).
  final bool autoDexDumpDefault;
  final bool prelude;
  final bool notifyOnInjectSuccess;
  final bool backGuard;
  final int maxRecordsMb;
  final bool recordStack;
  final bool recordBase64;
  final bool recordHex;
  final bool redact;
  final int fuseThreshold;
  final bool mcpEnabled;
  final int mcpPort;
  final bool mcpLan;
  final String mcpToken;
  final String theme; // system | light | dark
  final String locale; // zh | en
  final Map<String, dynamic> _extra;

  factory Settings.defaults() => const Settings(
        injectMode: 'external',
        host: '127.0.0.1',
        port: 8848,
        embeddedPort: 27042,
        autostart: false,
        autoAttach: true,
        autoRelaunch: false,
        spawnRelaunch: false,
        autoAttachSubprocess: false,
        prelude: true,
        notifyOnInjectSuccess: true,
        backGuard: true,
        maxRecordsMb: 20,
        recordStack: false,
        recordBase64: false,
        recordHex: false,
        redact: false,
        fuseThreshold: 3,
        mcpEnabled: false,
        mcpPort: 18082,
        mcpLan: false,
        mcpToken: '',
        theme: 'system',
        locale: 'zh',
      );

  static const _known = <String>{
    'injectMode', 'host', 'port', 'embeddedPort', 'autostart', 'autoAttach',
    'autoRelaunch', 'spawnRelaunch', 'autoAttachSubprocess', 'autoDexDumpDefault', 'prelude', 'notifyOnInjectSuccess', 'backGuard', 'maxRecordsMb',
    'recordStack', 'recordBase64', 'recordHex', 'redact', 'fuseThreshold',
    'mcpEnabled', 'mcpPort', 'mcpLan', 'mcpToken', 'theme', 'locale',
  };

  factory Settings.fromJson(Map<String, dynamic> json) {
    final d = Settings.defaults();
    final extra = <String, dynamic>{};
    json.forEach((k, v) {
      if (!_known.contains(k)) extra[k] = v;
    });
    String mode = _str(json['injectMode'], d.injectMode);
    if (mode != 'external' && mode != 'embedded') mode = 'external';
    String theme = _str(json['theme'], d.theme);
    if (!const ['system', 'light', 'dark'].contains(theme)) theme = 'system';
    return Settings(
      injectMode: mode,
      host: _str(json['host'], d.host),
      port: _int(json['port'], d.port),
      embeddedPort: _int(json['embeddedPort'], d.embeddedPort),
      autostart: _bool(json['autostart'], d.autostart),
      autoAttach: _bool(json['autoAttach'], d.autoAttach),
      autoRelaunch: _bool(json['autoRelaunch'], d.autoRelaunch),
      spawnRelaunch: _bool(json['spawnRelaunch'], d.spawnRelaunch),
      autoAttachSubprocess:
          _bool(json['autoAttachSubprocess'], d.autoAttachSubprocess),
      autoDexDumpDefault:
          _bool(json['autoDexDumpDefault'], d.autoDexDumpDefault),
      prelude: _bool(json['prelude'], d.prelude),
      notifyOnInjectSuccess: _bool(json['notifyOnInjectSuccess'], d.notifyOnInjectSuccess),
      backGuard: _bool(json['backGuard'], d.backGuard),
      maxRecordsMb: _int(json['maxRecordsMb'], d.maxRecordsMb),
      recordStack: _bool(json['recordStack'], d.recordStack),
      recordBase64: _bool(json['recordBase64'], d.recordBase64),
      recordHex: _bool(json['recordHex'], d.recordHex),
      redact: _bool(json['redact'], d.redact),
      fuseThreshold: _int(json['fuseThreshold'], d.fuseThreshold),
      mcpEnabled: _bool(json['mcpEnabled'], d.mcpEnabled),
      mcpPort: _int(json['mcpPort'], d.mcpPort),
      mcpLan: _bool(json['mcpLan'], d.mcpLan),
      mcpToken: _str(json['mcpToken'], d.mcpToken),
      theme: theme,
      locale: _str(json['locale'], d.locale),
      extra: extra,
    );
  }

  Map<String, dynamic> toJson() => {
        ..._extra,
        'injectMode': injectMode,
        'host': host,
        'port': port,
        'embeddedPort': embeddedPort,
        'autostart': autostart,
        'autoAttach': autoAttach,
        'autoRelaunch': autoRelaunch,
        'spawnRelaunch': spawnRelaunch,
        'autoAttachSubprocess': autoAttachSubprocess,
        'autoDexDumpDefault': autoDexDumpDefault,
        'prelude': prelude,
        'notifyOnInjectSuccess': notifyOnInjectSuccess,
        'backGuard': backGuard,
        'maxRecordsMb': maxRecordsMb,
        'recordStack': recordStack,
        'recordBase64': recordBase64,
        'recordHex': recordHex,
        'redact': redact,
        'fuseThreshold': fuseThreshold,
        'mcpEnabled': mcpEnabled,
        'mcpPort': mcpPort,
        'mcpLan': mcpLan,
        'mcpToken': mcpToken,
        'theme': theme,
        'locale': locale,
      };

  Settings copyWith({
    String? injectMode,
    String? host,
    int? port,
    int? embeddedPort,
    bool? autostart,
    bool? autoAttach,
    bool? autoRelaunch,
    bool? spawnRelaunch,
    bool? autoAttachSubprocess,
    bool? autoDexDumpDefault,
    bool? prelude,
    bool? notifyOnInjectSuccess,
    bool? backGuard,
    int? maxRecordsMb,
    bool? recordStack,
    bool? recordBase64,
    bool? recordHex,
    bool? redact,
    int? fuseThreshold,
    bool? mcpEnabled,
    int? mcpPort,
    bool? mcpLan,
    String? mcpToken,
    String? theme,
    String? locale,
  }) =>
      Settings(
        injectMode: injectMode ?? this.injectMode,
        host: host ?? this.host,
        port: port ?? this.port,
        embeddedPort: embeddedPort ?? this.embeddedPort,
        autostart: autostart ?? this.autostart,
        autoAttach: autoAttach ?? this.autoAttach,
        autoRelaunch: autoRelaunch ?? this.autoRelaunch,
        spawnRelaunch: spawnRelaunch ?? this.spawnRelaunch,
        autoAttachSubprocess: autoAttachSubprocess ?? this.autoAttachSubprocess,
        autoDexDumpDefault: autoDexDumpDefault ?? this.autoDexDumpDefault,
        prelude: prelude ?? this.prelude,
        notifyOnInjectSuccess: notifyOnInjectSuccess ?? this.notifyOnInjectSuccess,
        backGuard: backGuard ?? this.backGuard,
        maxRecordsMb: maxRecordsMb ?? this.maxRecordsMb,
        recordStack: recordStack ?? this.recordStack,
        recordBase64: recordBase64 ?? this.recordBase64,
        recordHex: recordHex ?? this.recordHex,
        redact: redact ?? this.redact,
        fuseThreshold: fuseThreshold ?? this.fuseThreshold,
        mcpEnabled: mcpEnabled ?? this.mcpEnabled,
        mcpPort: mcpPort ?? this.mcpPort,
        mcpLan: mcpLan ?? this.mcpLan,
        mcpToken: mcpToken ?? this.mcpToken,
        theme: theme ?? this.theme,
        locale: locale ?? this.locale,
        extra: _extra,
      );
}

String _str(dynamic v, String fallback) => v is String ? v : fallback;
int _int(dynamic v, int fallback) =>
    v is int ? v : (v is num ? v.toInt() : fallback);
bool _bool(dynamic v, bool fallback) => v is bool ? v : fallback;