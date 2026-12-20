/// ExtensionConfig — aligned with SimpleHook extension switches (DESIGN §3.3).
/// Stored as a JSON object; unknown keys are preserved on round-trip.
class ExtensionConfig {
  ExtensionConfig(Map<String, dynamic> raw) : raw = _deepCopy(raw);

  final Map<String, dynamic> raw;

  factory ExtensionConfig.defaults() => ExtensionConfig(defaultExtensionMap());

  factory ExtensionConfig.fromJson(Map<String, dynamic> json) =>
      ExtensionConfig({...defaultExtensionMap(), ...json});

  Map<String, dynamic> toJson() => _deepCopy(raw);

  bool flag(String key) => raw[key] == true;

  Map<String, dynamic> section(String key) {
    final v = raw[key];
    return v is Map ? Map<String, dynamic>.from(v) : <String, dynamic>{};
  }

  /// Deep merge `patch` into a copy (arrays and scalars replace).
  ExtensionConfig patch(Map<String, dynamic> patch) {
    final merged = _deepMerge(_deepCopy(raw), _deepCopy(patch));
    return ExtensionConfig(merged);
  }

  ExtensionConfig copyWith({Map<String, dynamic>? values}) =>
      ExtensionConfig(values ?? raw);
}

Map<String, dynamic> defaultExtensionMap() => <String, dynamic>{
      'all': false,
      'base64': false,
      'messageDigest': {
        'enable': false,
        'md5': true,
        'sha1': true,
        'sha256': true,
        'sha512': true,
        'sm3': true,
      },
      'hmac': {
        'enable': false,
        'md5': true,
        'sha1': true,
        'sha256': true,
        'sm3': true,
      },
      'cipher': {
        'enable': false,
        'aes': true,
        'des': true,
        'des3': true,
        'rsa': true,
        'sm2': true,
        'sm4': true,
        'chacha20': true,
        'rc4': true,
        'pbe': true,
        'other': true,
      },
      'recordToast': false,
      'recordDialog': false,
      'cancelDialog': false,
      'recordPopup': false,
      'cancelPopup': false,
      'recordClick': false,
      'recordIntent': false,
      'recordTextAssign': false,
      'blockDialog': {
        'enable': false,
        'keywordEnable': false,
        'keywords': <String>[],
        'idEnable': false,
        'ids': <String>[],
      },
      'recordUrl': false,
      'enableWebDebug': false,
      'recordJsonObject': false,
      'recordJsonArray': false,
      'recordSignature': false,
      'guiseSign': {
        'enabled': false,
        'entries': <Map<String, dynamic>>[],
      },
      'filterClipboard': {
        'enabled': false,
        'record': true,
        'blockRead': false,
        'blockWrite': false,
        'filterKeywords': <String>[],
      },
      'recordContacts': false,
      'disableAG': false,
      'disableSport': false,
      'blockAdb': false,
      'detectVpn': false,
      'exitConfig': {
        'enable': false,
        'finish': false,
        'exit': false,
        'kill': false,
        'recordCrash': false,
      },
      'fileMonitor': {
        'enable': false,
        'recordCreate': false,
        'recordDelete': false,
        'recordRead': false,
        'recordWrite': false,
        'recordAssets': false,
        'cacheSizeKb': 256,
      },
      'hotFix': {
        'enable': false,
        'recordSuccessfulResults': false,
      },
      'recordSettings': {
        'enable': false,
        'enableStack': true,
        'enableBase64': true,
        'enableHex': true,
        'cacheSizeMb': 20,
        'maxRecordMb': 100,
      },
    };

Map<String, dynamic> _deepCopy(Map<String, dynamic> m) =>
    Map<String, dynamic>.from(
        m.map((k, v) => MapEntry(k, _copyValue(v))));

dynamic _copyValue(dynamic v) {
  if (v is Map) return _deepCopy(Map<String, dynamic>.from(v));
  if (v is List) return v.map(_copyValue).toList();
  return v;
}

Map<String, dynamic> _deepMerge(Map<String, dynamic> a, Map<String, dynamic> b) {
  b.forEach((k, v) {
    if (v is Map && a[k] is Map) {
      a[k] = _deepMerge(
          Map<String, dynamic>.from(a[k] as Map),
          Map<String, dynamic>.from(v));
    } else {
      a[k] = v;
    }
  });
  return a;
}