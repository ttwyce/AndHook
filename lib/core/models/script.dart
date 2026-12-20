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
  });

  final String name;
  final bool enabled;
  final int size;
  final int updatedAt;
  final bool loaded;
  final String lastError;
  final bool generated;

  factory Script.fromJson(Map<String, dynamic> j) => Script(
        name: j['name'] is String ? j['name'] as String : '',
        enabled: j['enabled'] is bool ? j['enabled'] as bool : true,
        size: j['size'] is int ? j['size'] as int : 0,
        updatedAt: j['updatedAt'] is int ? j['updatedAt'] as int : 0,
        loaded: j['loaded'] == true,
        lastError: j['lastError'] is String ? j['lastError'] as String : '',
        generated: j['generated'] == true,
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