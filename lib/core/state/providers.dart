import 'dart:async';

import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../bridge/core_bridge.dart';
import '../i18n.dart';
import '../models/models.dart';

/// Overridden in tests with a fake bridge.
final bridgeProvider = Provider<CoreBridge>((ref) => PlatformCoreBridge());

final stringsProvider = Provider<S>((ref) {
  final settings = ref.watch(settingsProvider).value;
  return stringsFor(settings?.locale ?? 'zh');
});

final settingsProvider =
    AsyncNotifierProvider<SettingsNotifier, Settings>(SettingsNotifier.new);

class SettingsNotifier extends AsyncNotifier<Settings> {
  @override
  Future<Settings> build() async {
    final raw = await ref.watch(bridgeProvider).invoke('getSettings');
    return Settings.fromJson(asMap(raw));
  }

  Future<void> reload() async {
    final raw = await ref.read(bridgeProvider).invoke('getSettings');
    state = AsyncData(Settings.fromJson(asMap(raw)));
  }

  Future<Settings> save(Settings next) async {
    final raw = await ref
        .read(bridgeProvider)
        .invoke('setSettings', {'settings': next.toJson()});
    final saved = Settings.fromJson(asMap(raw));
    state = AsyncData(saved);
    return saved;
  }

  Future<Settings> patch(Settings Function(Settings current) change) async {
    final current = state.value ?? Settings.defaults();
    return save(change(current));
  }
}

final statusProvider =
    AsyncNotifierProvider<StatusNotifier, EngineStatus>(StatusNotifier.new);

class StatusNotifier extends AsyncNotifier<EngineStatus> {
  StreamSubscription<Map<String, dynamic>>? _sub;

  @override
  Future<EngineStatus> build() async {
    final bridge = ref.watch(bridgeProvider);
    _sub = bridge.events.listen((ev) {
      if (ev['type'] == 'status' && ev['data'] is Map) {
        state = AsyncData(
            EngineStatus.fromJson(Map<String, dynamic>.from(ev['data'] as Map)));
      }
    });
    ref.onDispose(() => _sub?.cancel());
    final raw = await bridge.invoke('getStatus');
    return EngineStatus.fromJson(asMap(raw));
  }

  Future<void> refresh() async {
    final raw = await ref.read(bridgeProvider).invoke('getStatus');
    state = AsyncData(EngineStatus.fromJson(asMap(raw)));
  }
}

final appsProvider =
    AsyncNotifierProvider<AppsNotifier, List<InstalledApp>>(AppsNotifier.new);

class AppsNotifier extends AsyncNotifier<List<InstalledApp>> {
  @override
  Future<List<InstalledApp>> build() async {
    final bridge = ref.watch(bridgeProvider);
    // Refresh when the engine reports runtime changes.
    final sub = bridge.events.listen((ev) {
      if (ev['type'] == 'status' || ev['type'] == 'app_changed') {
        ref.invalidateSelf();
      }
    });
    ref.onDispose(sub.cancel);
    return _load(includeSystem: false);
  }

  Future<List<InstalledApp>> _load({bool includeSystem = false}) async {
    final raw = await ref
        .read(bridgeProvider)
        .invoke('appList', {'includeSystem': includeSystem, 'limit': 500});
    return asMapList(asMap(raw)['apps']).map(InstalledApp.fromJson).toList();
  }

  Future<List<InstalledApp>> load({bool includeSystem = false}) =>
      _load(includeSystem: includeSystem);

  Future<void> reload({bool includeSystem = false}) async {
    state = AsyncData(await _load(includeSystem: includeSystem));
  }
}

/// Increments whenever the native side pushes a records/scripts/logs event so
/// list pages can refetch cheaply.
final eventTickProvider = StreamProvider<Map<String, dynamic>>((ref) {
  return ref.watch(bridgeProvider).events;
});

/// Helper to call the bridge and convert `{ok,data}` style replies.
Future<dynamic> callCore(Ref ref, String method, [Map<String, dynamic>? args]) {
  return ref.read(bridgeProvider).invoke(method, args);
}