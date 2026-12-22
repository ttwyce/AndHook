/// A recorded hook/extension/log event (DESIGN §3.7).
class Record {
  const Record({
    required this.id,
    required this.pkg,
    required this.pid,
    required this.time,
    required this.type,
    this.subType = '',
    this.className = '',
    this.methodName = '',
    this.fieldName = '',
    this.params = '',
    this.result = '',
    this.stack = '',
    this.extra = '',
    this.script = '',
    this.marked = false,
    this.read = false,
  });

  final int id;
  final String pkg;
  final int pid;
  final int time;
  final String type;
  final String subType;
  final String className;
  final String methodName;
  final String fieldName;
  final String params;
  final String result;
  final String stack;
  final String extra;
  final String script;
  final bool marked;
  final bool read;

  factory Record.fromJson(Map<String, dynamic> j) => Record(
        id: j['id'] is int ? j['id'] as int : int.tryParse('${j['id']}') ?? 0,
        pkg: _s(j['pkg']),
        pid: j['pid'] is int ? j['pid'] as int : 0,
        time: j['time'] is int ? j['time'] as int : 0,
        type: _s(j['type']),
        subType: _s(j['subType']),
        className: _s(j['className']),
        methodName: _s(j['methodName']),
        fieldName: _s(j['fieldName']),
        params: _s(j['params']),
        result: _s(j['result']),
        stack: _s(j['stack']),
        extra: _s(j['extra']),
        script: _s(j['script']),
        marked: j['marked'] == true,
        read: j['read'] == true,
      );

  Record copyWith({bool? read, bool? marked}) => Record(
        id: id,
        pkg: pkg,
        pid: pid,
        time: time,
        type: type,
        subType: subType,
        className: className,
        methodName: methodName,
        fieldName: fieldName,
        params: params,
        result: result,
        stack: stack,
        extra: extra,
        script: script,
        marked: marked ?? this.marked,
        read: read ?? this.read,
      );

  Map<String, dynamic> toJson() => {
        'id': id,
        'pkg': pkg,
        'pid': pid,
        'time': time,
        'type': type,
        'subType': subType,
        'className': className,
        'methodName': methodName,
        'fieldName': fieldName,
        'params': params,
        'result': result,
        'stack': stack,
        'extra': extra,
        'script': script,
        'marked': marked,
        'read': read,
      };

  String get title {
    if (className.isNotEmpty || methodName.isNotEmpty) {
      return '$className#$methodName';
    }
    return type;
  }
}

String _s(dynamic v) => v is String ? v : (v == null ? '' : v.toString());