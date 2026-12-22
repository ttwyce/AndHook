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
    this.sessionId = 0,
    this.pid = 0,
    this.script = '',
    this.source = 'script',
    this.level = 'info',
    this.message = '',
    this.extra = '',
  });

  final int id;
  final int ts;
  final String pkg;
  final int sessionId;
  final int pid;
  final String script;
  final String source;
  final String level;
  final String message;
  final String extra;

  factory LogLine.fromJson(Map<String, dynamic> j) => LogLine(
        id: _i(j['id']),
        ts: _i(j['ts']),
        pkg: j['pkg'] is String ? j['pkg'] as String : '',
        sessionId: _i(j['sessionId']),
        pid: _i(j['pid']),
        script: j['script'] is String ? j['script'] as String : '',
        source: j['source'] is String && (j['source'] as String).isNotEmpty
            ? j['source'] as String
            : 'script',
        level: normalizeLogLevel(j['level'] is String ? j['level'] as String : 'info'),
        message: j['message'] is String ? j['message'] as String : '',
        extra: j['extra'] is String ? j['extra'] as String : '',
      );
}

/// One injection session returned by `logSessions`.
class LogSession {
  const LogSession({
    this.id = 0,
    this.pkg = '',
    this.pid = 0,
    this.processName = '',
    this.fridaSessionId = 0,
    this.startedAt = 0,
    this.endedAt = 0,
    this.endType = 'RUNNING',
    this.endReason = '',
    this.crashRecordId = 0,
    this.active = false,
    this.scripts = const [],
    this.counts = const {},
  });

  final int id;
  final String pkg;
  final int pid;
  final String processName;
  final int fridaSessionId;
  final int startedAt;
  final int endedAt;
  final String endType;
  final String endReason;
  final int crashRecordId;
  final bool active;
  final List<String> scripts;
  final Map<String, int> counts;

  int get total => counts['total'] ?? 0;
  int countOf(String level) => counts[level] ?? 0;
  int? get durationMs => endedAt > 0 && startedAt > 0 ? endedAt - startedAt : null;
  bool get legacy => id == 0 || endType == 'LEGACY';

  factory LogSession.fromJson(Map<String, dynamic> j) {
    final rawCounts = j['counts'];
    final counts = <String, int>{};
    if (rawCounts is Map) {
      rawCounts.forEach((key, value) => counts['$key'] = _i(value));
    }
    final rawScripts = j['scripts'];
    return LogSession(
      id: _i(j['id']),
      pkg: j['pkg'] is String ? j['pkg'] as String : '',
      pid: _i(j['pid']),
      processName: j['processName'] is String ? j['processName'] as String : '',
      fridaSessionId: _i(j['fridaSessionId']),
      startedAt: _i(j['startedAt']),
      endedAt: _i(j['endedAt']),
      endType: j['endType'] is String ? j['endType'] as String : 'RUNNING',
      endReason: j['endReason'] is String ? j['endReason'] as String : '',
      crashRecordId: _i(j['crashRecordId']),
      active: j['active'] == true || j['endType'] == 'RUNNING',
      scripts: rawScripts is List ? rawScripts.map((e) => '$e').where((e) => e.isNotEmpty).toList() : const [],
      counts: counts,
    );
  }
}

const logLevelOrder = ['debug', 'info', 'warn', 'error', 'fatal'];

String normalizeLogLevel(String raw) {
  switch (raw.trim().toLowerCase()) {
    case 'debug':
    case 'verbose':
    case 'trace':
      return 'debug';
    case 'warn':
    case 'warning':
      return 'warn';
    case 'error':
    case 'exception':
    case 'severe':
      return 'error';
    case 'fatal':
    case 'critical':
    case 'assert':
    case 'wtf':
      return 'fatal';
    default:
      return 'info';
  }
}

int _i(dynamic v) => v is int ? v : (v is num ? v.toInt() : int.tryParse('$v') ?? 0);
