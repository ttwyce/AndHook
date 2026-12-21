/// Script repository entry (DESIGN §3.4) and engine log line.
class Script {
  const Script({
    required this.name,
    this.enabled = true,
    this.size = 0,
    this.updatedAt = 0,
    this.loaded = false,
    this.lastError = '',
    this.generated = false,
    this.status = 'idle',
    this.loadedPids = const [],
    this.lastErrorAt = 0,
    this.lastLoadedAt = 0,
    this.lastUnloadedAt = 0,
    this.lastLogAt = 0,
    this.lastLogLevel = '',
    this.lastLogMessage = '',
    this.logCount = 0,
    this.recordCount = 0,
    this.lastRecordAt = 0,
  });

  final String name;
  final bool enabled;
  final int size;
  final int updatedAt;
  final bool loaded;
  final String lastError;
  final bool generated;

  /// Runtime status from the engine: idle | loaded | error | failed.
  final String status;
  final List<int> loadedPids;
  final int lastErrorAt;
  final int lastLoadedAt;
  final int lastUnloadedAt;
  final int lastLogAt;
  final String lastLogLevel;
  final String lastLogMessage;
  final int logCount;
  final int recordCount;
  final int lastRecordAt;

  bool get hasError => lastError.isNotEmpty;

  Script copyWith({bool? enabled, bool? loaded, String? status, List<int>? loadedPids, String? lastError}) => Script(
        name: name,
        enabled: enabled ?? this.enabled,
        size: size,
        updatedAt: updatedAt,
        loaded: loaded ?? this.loaded,
        lastError: lastError ?? this.lastError,
        generated: generated,
        status: status ?? this.status,
        loadedPids: loadedPids ?? this.loadedPids,
        lastErrorAt: lastErrorAt,
        lastLoadedAt: lastLoadedAt,
        lastUnloadedAt: lastUnloadedAt,
        lastLogAt: lastLogAt,
        lastLogLevel: lastLogLevel,
        lastLogMessage: lastLogMessage,
        logCount: logCount,
        recordCount: recordCount,
        lastRecordAt: lastRecordAt,
      );

  factory Script.fromJson(Map<String, dynamic> j) => Script(
        name: j['name'] is String ? j['name'] as String : '',
        enabled: j['enabled'] is bool ? j['enabled'] as bool : true,
        size: j['size'] is int ? j['size'] as int : 0,
        updatedAt: j['updatedAt'] is int ? j['updatedAt'] as int : 0,
        loaded: j['loaded'] == true,
        lastError: j['lastError'] is String ? j['lastError'] as String : '',
        generated: j['generated'] == true,
        status: j['status'] is String ? j['status'] as String : (j['loaded'] == true ? 'loaded' : 'idle'),
        loadedPids: (j['loadedPids'] as List? ?? const [])
            .whereType<num>()
            .map((e) => e.toInt())
            .toList(),
        lastErrorAt: _i(j['lastErrorAt']),
        lastLoadedAt: _i(j['lastLoadedAt']),
        lastUnloadedAt: _i(j['lastUnloadedAt']),
        lastLogAt: _i(j['lastLogAt']),
        lastLogLevel: j['lastLogLevel'] is String ? j['lastLogLevel'] as String : '',
        lastLogMessage: j['lastLogMessage'] is String ? j['lastLogMessage'] as String : '',
        logCount: _i(j['logCount']),
        recordCount: _i(j['recordCount']),
        lastRecordAt: _i(j['lastRecordAt']),
      );
}

class LogLine {
  const LogLine({
    this.id = 0,
    this.ts = 0,
    this.pkg = '',
    this.script = '',
    this.level = 'info',
    this.message = '',
  });

  final int id;
  final int ts;
  final String pkg;
  final String script;
  final String level;
  final String message;

  factory LogLine.fromJson(Map<String, dynamic> j) => LogLine(
        id: j['id'] is int ? j['id'] as int : 0,
        ts: j['ts'] is int ? j['ts'] as int : 0,
        pkg: j['pkg'] is String ? j['pkg'] as String : '',
        script: j['script'] is String ? j['script'] as String : '',
        level: j['level'] is String ? j['level'] as String : 'info',
        message: j['message'] is String ? j['message'] as String : '',
      );
}
int _i(dynamic v) => v is int ? v : (v is num ? v.toInt() : int.tryParse('$v') ?? 0);
