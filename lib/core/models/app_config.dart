import 'extension_config.dart';
import 'hook_config.dart';

/// ScriptRef — index entry for a Frida script in the repository.
class ScriptRef {
  const ScriptRef({required this.name, this.enabled = true, this.updatedAt = 0});
  final String name;
  final bool enabled;
  final int updatedAt;

  factory ScriptRef.fromJson(Map<String, dynamic> j) => ScriptRef(
        name: j['name'] is String ? j['name'] as String : '',
        enabled: j['enabled'] is bool ? j['enabled'] as bool : true,
        updatedAt: j['updatedAt'] is int ? j['updatedAt'] as int : 0,
      );

  Map<String, dynamic> toJson() =>
      {'name': name, 'enabled': enabled, 'updatedAt': updatedAt};
}

/// AppConfig stored at `filesDir/config/apps/<pkg>.json`.
class AppConfig {
  const AppConfig({
    required this.pkg,
    required this.appName,
    required this.enabled,
    required this.autoAttach,
    required this.hooks,
    required this.extensions,
    this.scripts = const [],
    this.createdAt = 0,
    this.updatedAt = 0,
    this.autoAttachSubprocess = false,
    this.injectDelaySec = 0,
    this.processFilter = '',
    this.autoDexDump = false,
  });

  final String pkg;
  final String appName;
  final bool enabled;
  final bool autoAttach;
  final bool autoAttachSubprocess;
  final List<HookConfig> hooks;
  final ExtensionConfig extensions;
  final List<ScriptRef> scripts;
  final int createdAt;
  final int updatedAt;
  /// Seconds to wait after a new target process appears before auto-attach (0 = immediate).
  final int injectDelaySec;
  /// Comma-separated process name patterns (supports `*`); empty = default package matching.
  final String processFilter;
  /// Run one automatic dex dump right after a successful injection (default off).
  final bool autoDexDump;

  factory AppConfig.empty(String pkg, String appName) => AppConfig(
        pkg: pkg,
        appName: appName,
        enabled: false,
        autoAttach: true,
        hooks: const [],
        extensions: ExtensionConfig.defaults(),
      );

  factory AppConfig.fromJson(Map<String, dynamic> json) => AppConfig(
        pkg: json['pkg'] is String ? json['pkg'] as String : '',
        appName: json['appName'] is String ? json['appName'] as String : '',
        enabled: json['enabled'] == true,
        autoAttach: json['autoAttach'] is bool ? json['autoAttach'] as bool : true,
        autoAttachSubprocess: json['autoAttachSubprocess'] == true,
        hooks: (json['hooks'] as List? ?? const [])
            .whereType<Map>()
            .map((e) => HookConfig.fromJson(Map<String, dynamic>.from(e)))
            .toList(),
        extensions: json['extensions'] is Map
            ? ExtensionConfig.fromJson(
                Map<String, dynamic>.from(json['extensions'] as Map))
            : ExtensionConfig.defaults(),
        scripts: (json['scripts'] as List? ?? const [])
            .whereType<Map>()
            .map((e) => ScriptRef.fromJson(Map<String, dynamic>.from(e)))
            .toList(),
        createdAt: json['createdAt'] is int ? json['createdAt'] as int : 0,
        updatedAt: json['updatedAt'] is int ? json['updatedAt'] as int : 0,
        injectDelaySec: json['injectDelaySec'] is num
            ? (json['injectDelaySec'] as num).toInt().clamp(0, 300)
            : 0,
        processFilter: json['processFilter'] is String ? json['processFilter'] as String : '',
        autoDexDump: json['autoDexDump'] == true,
      );

  Map<String, dynamic> toJson() => {
        'pkg': pkg,
        'appName': appName,
        'enabled': enabled,
        'autoAttach': autoAttach,
        'autoAttachSubprocess': autoAttachSubprocess,
        'hooks': hooks.map((h) => h.toJson()).toList(),
        'extensions': extensions.toJson(),
        'scripts': scripts.map((s) => s.toJson()).toList(),
        'createdAt': createdAt,
        'updatedAt': updatedAt,
        'injectDelaySec': injectDelaySec,
        'processFilter': processFilter,
        'autoDexDump': autoDexDump,
      };

  AppConfig copyWith({
    String? appName,
    bool? enabled,
    bool? autoAttach,
    bool? autoAttachSubprocess,
    List<HookConfig>? hooks,
    ExtensionConfig? extensions,
    List<ScriptRef>? scripts,
    int? createdAt,
    int? updatedAt,
    int? injectDelaySec,
    String? processFilter,
    bool? autoDexDump,
  }) =>
      AppConfig(
        pkg: pkg,
        appName: appName ?? this.appName,
        enabled: enabled ?? this.enabled,
        autoAttach: autoAttach ?? this.autoAttach,
        autoAttachSubprocess: autoAttachSubprocess ?? this.autoAttachSubprocess,
        hooks: hooks ?? this.hooks,
        extensions: extensions ?? this.extensions,
        scripts: scripts ?? this.scripts,
        createdAt: createdAt ?? this.createdAt,
        updatedAt: updatedAt ?? this.updatedAt,
        injectDelaySec: injectDelaySec ?? this.injectDelaySec,
        processFilter: processFilter ?? this.processFilter,
        autoDexDump: autoDexDump ?? this.autoDexDump,
      );
}