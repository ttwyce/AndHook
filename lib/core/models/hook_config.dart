/// HookConfig — aligned with SimpleHook's 12-field model plus a stable `id`.
class HookConfig {
  const HookConfig({
    this.id = '',
    this.mode = 0,
    this.className = '',
    this.methodName = '',
    this.params = '',
    this.fieldName = '',
    this.fieldClassName = '',
    this.resultValues = '',
    this.hookPoint = 'before',
    this.returnClassName = '',
    this.fieldType = '',
    this.desc = '',
    this.enable = true,
  });

  final String id;
  final int mode;
  final String className;
  final String methodName;
  final String params;
  final String fieldName;
  final String fieldClassName;
  final String resultValues;
  final String hookPoint; // before | after
  final String returnClassName;
  final String fieldType;
  final String desc;
  final bool enable;

  factory HookConfig.fromJson(Map<String, dynamic> json) => HookConfig(
        id: json['id'] is String && (json['id'] as String).isNotEmpty
            ? json['id'] as String
            : newHookId(),
        mode: _i(json['mode'], 0).clamp(0, 10),
        className: _s(json['className']),
        methodName: _s(json['methodName']),
        params: _s(json['params']),
        fieldName: _s(json['fieldName']),
        fieldClassName: _s(json['fieldClassName']),
        resultValues: _s(json['resultValues']),
        hookPoint: _s(json['hookPoint']) == 'after' ? 'after' : 'before',
        returnClassName: _s(json['returnClassName']),
        fieldType: _s(json['fieldType']),
        desc: _s(json['desc']),
        enable: json['enable'] is bool ? json['enable'] as bool : true,
      );

  Map<String, dynamic> toJson() => {
        'id': id,
        'mode': mode,
        'className': className,
        'methodName': methodName,
        'params': params,
        'fieldName': fieldName,
        'fieldClassName': fieldClassName,
        'resultValues': resultValues,
        'hookPoint': hookPoint,
        'returnClassName': returnClassName,
        'fieldType': fieldType,
        'desc': desc,
        'enable': enable,
      };

  HookConfig copyWith({
    String? id,
    int? mode,
    String? className,
    String? methodName,
    String? params,
    String? fieldName,
    String? fieldClassName,
    String? resultValues,
    String? hookPoint,
    String? returnClassName,
    String? fieldType,
    String? desc,
    bool? enable,
  }) =>
      HookConfig(
        id: id ?? this.id,
        mode: mode ?? this.mode,
        className: className ?? this.className,
        methodName: methodName ?? this.methodName,
        params: params ?? this.params,
        fieldName: fieldName ?? this.fieldName,
        fieldClassName: fieldClassName ?? this.fieldClassName,
        resultValues: resultValues ?? this.resultValues,
        hookPoint: hookPoint ?? this.hookPoint,
        returnClassName: returnClassName ?? this.returnClassName,
        fieldType: fieldType ?? this.fieldType,
        desc: desc ?? this.desc,
        enable: enable ?? this.enable,
      );

  HookConfig withEnable(bool value) => copyWith(enable: value);
}

String _s(dynamic v) => v is String ? v : (v == null ? '' : v.toString());
int _i(dynamic v, int fallback) =>
    v is int ? v : (v is num ? v.toInt() : fallback);

int _idSeq = 0;
String newHookId() {
  _idSeq++;
  return 'h${DateTime.now().microsecondsSinceEpoch.toRadixString(36)}$_idSeq';
}

/// Mode metadata from DESIGN.md §3.2.
class HookMode {
  static const names = <int, String>{
    0: 'Hook 返回值',
    1: 'Hook 参数值',
    2: '拦截执行',
    3: 'Hook 静态变量',
    4: 'Hook 实例变量',
    5: '记录返回值',
    6: '记录参数值',
    7: '记录参返',
    8: '记录静态字段',
    9: '记录实例字段',
    10: '返回值+',
  };

  static String nameOf(int mode) => names[mode] ?? '未知模式($mode)';

  static String summary(int mode) {
    switch (mode) {
      case 0:
        return '方法执行前直接返回指定值';
      case 1:
        return '替换参数（空位不改）';
      case 2:
        return '跳过执行，返回默认值';
      case 3:
        return '设置静态字段（可选触发方法 + hookPoint）';
      case 4:
        return '方法 before/after 时设置实例字段';
      case 5:
        return '记录返回值';
      case 6:
        return '记录参数';
      case 7:
        return '记录参数 + 返回值';
      case 8:
        return '记录静态字段';
      case 9:
        return '记录实例字段';
      case 10:
        return 'JSON → 目标类实例返回';
      default:
        return '';
    }
  }

  /// Which editable fields each mode needs (DESIGN §3.2 table).
  static bool needsMethod(int mode) =>
      mode != 3 && mode != 8;

  static bool needsParams(int mode) => mode == 1;

  static bool needsField(int mode) => mode == 3 || mode == 4 || mode == 9;

  static bool needsFieldClass(int mode) => mode == 3 || mode == 8;

  static bool needsResult(int mode) => mode <= 4 || mode == 10;

  static bool needsReturnClass(int mode) => mode == 10;

  static bool needsHookPoint(int mode) => mode == 4;
}