import 'dart:async';

import 'package:flutter/services.dart';

/// Client side of the `andhook/core` MethodChannel and `andhook/events`
/// EventChannel (DESIGN.md §4.5).
abstract class CoreBridge {
  Future<dynamic> invoke(String method, [Map<String, dynamic>? args]);

  Stream<Map<String, dynamic>> get events;
}

class PlatformCoreBridge implements CoreBridge {
  PlatformCoreBridge();

  static const MethodChannel _method = MethodChannel('andhook/core');
  static const EventChannel _events = EventChannel('andhook/events');

  /// One shared broadcast stream for the whole app. Calling
  /// `receiveBroadcastStream()` per subscriber overwrites the platform message
  /// handler for the same channel, so only the last subscriber would get
  /// events (and cancelling it would kill events for everyone). Sharing one
  /// stream keeps a single native listen/cancel lifecycle and fans events out
  /// to every provider/page.
  static final Stream<Map<String, dynamic>> _sharedEvents =
      _events.receiveBroadcastStream().map((e) {
    if (e is Map) return Map<String, dynamic>.from(e);
    return <String, dynamic>{};
  });

  @override
  Future<dynamic> invoke(String method, [Map<String, dynamic>? args]) {
    return _method.invokeMethod<dynamic>(method, args);
  }

  @override
  Stream<Map<String, dynamic>> get events => _sharedEvents;
}

/// Converts a platform reply (Map/List/scalars) to a plain Dart map.
Map<String, dynamic> asMap(dynamic value) {
  if (value is Map) return Map<String, dynamic>.from(value);
  return <String, dynamic>{};
}

List<Map<String, dynamic>> asMapList(dynamic value) {
  if (value is List) {
    return value.whereType<Map>().map((e) => Map<String, dynamic>.from(e)).toList();
  }
  return <Map<String, dynamic>>[];
}

List<String> asStringList(dynamic value) {
  if (value is List) return value.map((e) => '$e').toList();
  return const <String>[];
}

/// Thrown when the native side reports `{ok:false, error:{...}}`.
class CoreException implements Exception {
  CoreException(this.code, this.message, {this.hint = ''});

  final String code;
  final String message;
  final String hint;

  @override
  String toString() => hint.isEmpty ? '$code: $message' : '$code: $message ($hint)';
}

/// Unwraps `{ok:true, data:...}` / `{ok:false, error:{...}}` envelopes.
dynamic unwrap(dynamic reply) {
  if (reply is Map && reply.containsKey('ok')) {
    final ok = reply['ok'] == true;
    if (!ok) {
      final err = reply['error'];
      if (err is Map) {
        throw CoreException(
          '${err['code'] ?? 'ERROR'}',
          '${err['message'] ?? ''}',
          hint: '${err['hint'] ?? ''}',
        );
      }
      throw CoreException('ERROR', 'operation failed');
    }
    return reply['data'];
  }
  return reply;
}