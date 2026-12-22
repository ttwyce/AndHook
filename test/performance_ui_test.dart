import 'dart:async';

import 'package:andhook/core/bridge/core_bridge.dart';
import 'package:andhook/core/models/models.dart';
import 'package:andhook/core/state/providers.dart';
import 'package:andhook/core/theme.dart';
import 'package:andhook/features/app_detail/app_detail_page.dart';
import 'package:andhook/features/home/home_page.dart';
import 'package:andhook/features/scripts/scripts_page.dart';
import 'package:andhook/features/shell/home_shell.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';

class _PerfBridge implements CoreBridge {
  final _events = StreamController<Map<String, dynamic>>.broadcast();
  final calls = <String>[];
  final lastArgs = <String, Map<String, dynamic>?>{};

  bool holdAppList = false;
  Completer<void>? appListGate;
  int appListInFlight = 0;
  int appListMaxInFlight = 0;

  bool holdEnable = false;
  Completer<void>? enableGate;

  int recordListCalls = 0;
  int logListCalls = 0;

  void emit(Map<String, dynamic> ev) => _events.add(ev);

  @override
  Stream<Map<String, dynamic>> get events => _events.stream;

  @override
  Future<dynamic> invoke(String method, [Map<String, dynamic>? args]) async {
    calls.add(method);
    lastArgs[method] = args == null ? null : Map<String, dynamic>.from(args);
    switch (method) {
      case 'getSettings':
        return Settings.defaults().copyWith(mcpToken: 'a' * 48, backGuard: true).toJson();
      case 'getStatus':
        return {
          'injectMode': 'external',
          'root': {'active': true, 'suPresent': true, 'manager': 'Magisk', 'reason': '已获得 root 授权', 'checkedAt': 1},
          'server': {'connected': true, 'version': '17.32.1', 'host': '127.0.0.1', 'port': 8848},
          'embedded': {'running': false, 'pid': 0, 'port': 27042},
          'mcp': {'running': false, 'port': 18082, 'lan': false, 'toolCount': 53},
          'apps': [],
          'fridaVersion': '17.32.1',
          'serviceRunning': true,
        };
      case 'appList':
        appListInFlight++;
        if (appListInFlight > appListMaxInFlight) appListMaxInFlight = appListInFlight;
        try {
          if (holdAppList) await appListGate!.future;
          return {
            'apps': [
              {
                'pkg': 'com.demo.one',
                'label': 'Demo One',
                'versionName': '1.0.0',
                'configured': true,
                'enabled': true,
                'autoAttach': true,
                'injected': true,
                'pid': 4321,
                'scriptCount': 1,
              },
              {
                'pkg': 'com.other.two',
                'label': 'Other Two',
                'versionName': '2.0',
                'configured': false,
                'enabled': false,
                'autoAttach': true,
                'injected': false,
                'pid': 0,
                'scriptCount': 0,
              },
            ],
          };
        } finally {
          appListInFlight--;
        }
      case 'appIcons':
        final pkgs = (args?['pkgs'] as List? ?? const []).map((e) => '$e').toList();
        return {'icons': {for (final p in pkgs) p: ''}};
      case 'appSetEnabled':
        if (holdEnable) await enableGate!.future;
        return {'ok': true};
      case 'appGet':
        return {
          'pkg': 'com.demo.one',
          'label': 'Demo One',
          'installed': true,
          'config': {
            'pkg': 'com.demo.one',
            'appName': 'Demo One',
            'enabled': true,
            'autoAttach': true,
            'autoAttachSubprocess': false,
            'injectDelaySec': 0,
            'processFilter': '',
            'autoDexDump': false,
          },
          'runtime': {'injected': false, 'pid': 0, 'lastError': ''},
        };
      case 'hookList':
        return {'hooks': []};
      case 'listScripts':
        return {'scripts': []};
      case 'scriptOverview':
        return {
          'apps': [
            {
              'pkg': 'com.demo.one',
              'label': 'Demo One',
              'configured': true,
              'enabled': true,
              'injected': true,
              'pid': 4321,
              'updatedAt': 1000,
              'scripts': [
                {
                  'name': 'ssl.js',
                  'enabled': true,
                  'size': 120,
                  'updatedAt': 1000,
                  'loaded': true,
                  'status': 'loaded',
                  'loadedPids': [4321],
                  'logCount': 2,
                  'recordCount': 1,
                  'lastLogMessage': 'hook ready',
                },
              ],
            },
          ],
        };
      case 'extensionGet':
        return {
          'extensions': {},
          'catalog': {'groups': [], 'switches': []},
        };
      case 'recordList':
        recordListCalls++;
        return {'items': [], 'total': 0, 'hasMore': false};
      case 'logList':
        logListCalls++;
        return {'items': []};
      default:
        return {'ok': true};
    }
  }
}

Widget _wrap(_PerfBridge bridge, Widget child) => ProviderScope(
      overrides: [bridgeProvider.overrideWithValue(bridge)],
      child: MaterialApp(theme: buildAndHookTheme(Brightness.light), home: child),
    );

void main() {
  testWidgets('HomeShell lazily builds only the active tab', (tester) async {
    final bridge = _PerfBridge();
    await tester.pumpWidget(_wrap(bridge, const HomeShell(tab: 0)));
    await tester.pumpAndSettle();

    expect(bridge.calls.where((c) => c == 'appList').length, 1);
    expect(bridge.calls.where((c) => c == 'recordList'), isEmpty);
    expect(bridge.calls.where((c) => c == 'listScripts'), isEmpty);
  });

  testWidgets('HomePage fetches a lightweight app list and loads icons separately', (tester) async {
    final bridge = _PerfBridge();
    await tester.pumpWidget(_wrap(bridge, const HomePage()));
    await tester.pumpAndSettle();

    expect(bridge.lastArgs['appList']?['includeIcons'], isFalse);
    expect(bridge.calls.contains('appIcons'), isTrue);
    expect(find.text('Demo One'), findsOneWidget);
  });

  testWidgets('HomePage coalesces overlapping appList reloads', (tester) async {
    final bridge = _PerfBridge();
    await tester.pumpWidget(_wrap(bridge, const HomePage()));
    await tester.pumpAndSettle();
    expect(bridge.calls.where((c) => c == 'appList').length, 1);

    bridge.holdAppList = true;
    bridge.appListGate = Completer<void>();
    bridge.emit({'type': 'status', 'data': <String, dynamic>{}});
    await tester.pump(const Duration(milliseconds: 550));
    expect(bridge.calls.where((c) => c == 'appList').length, 2);
    expect(bridge.appListInFlight, 1);

    // A second event arrives while the reload is still in flight. It must not
    // start a parallel appList request.
    bridge.emit({'type': 'status', 'data': <String, dynamic>{}});
    await tester.pump(const Duration(milliseconds: 650));
    expect(bridge.calls.where((c) => c == 'appList').length, 2);
    expect(bridge.appListMaxInFlight, 1);

    bridge.holdAppList = false;
    bridge.appListGate!.complete();
    await tester.pumpAndSettle();
    expect(bridge.calls.where((c) => c == 'appList').length, 3);
    expect(bridge.appListMaxInFlight, 1);
  });

  testWidgets('HomePage switch flips optimistically while appSetEnabled is pending', (tester) async {
    final bridge = _PerfBridge();
    await tester.pumpWidget(_wrap(bridge, const HomePage()));
    await tester.pumpAndSettle();

    final tile = find.ancestor(of: find.text('Other Two'), matching: find.byType(ListTile));
    final sw = find.descendant(of: tile, matching: find.byType(Switch));
    expect(tester.widget<Switch>(sw).value, isFalse);

    bridge.holdEnable = true;
    bridge.enableGate = Completer<void>();
    await tester.tap(sw);
    await tester.pump();

    // The UI reflects the new value immediately and blocks duplicate taps
    // while the platform call is still running.
    expect(tester.widget<Switch>(sw).value, isTrue);
    expect(tester.widget<Switch>(sw).onChanged, isNull);

    bridge.enableGate!.complete();
    await tester.pumpAndSettle();
    expect(bridge.calls.where((c) => c == 'appSetEnabled').length, 1);
    expect(tester.widget<Switch>(sw).value, isTrue);
  });

  testWidgets('ScriptsPage uses one scriptOverview request instead of appList + listScripts', (tester) async {
    final bridge = _PerfBridge();
    await tester.pumpWidget(_wrap(bridge, const ScriptsPage()));
    await tester.pumpAndSettle();

    expect(bridge.calls.where((c) => c == 'scriptOverview').length, 1);
    expect(bridge.calls.contains('appList'), isFalse);
    expect(bridge.calls.contains('listScripts'), isFalse);
    expect(find.text('ssl.js'), findsOneWidget);
    expect(find.text('运行中'), findsOneWidget);
  });

  testWidgets('AppDetailPage loads core data first and activity tabs lazily', (tester) async {
    final bridge = _PerfBridge();
    await tester.binding.setSurfaceSize(const Size(430, 900));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    await tester.pumpWidget(_wrap(bridge, const AppDetailPage(pkg: 'com.demo.one')));
    await tester.pumpAndSettle();

    expect(bridge.calls.contains('appGet'), isTrue);
    expect(bridge.calls.contains('hookList'), isTrue);
    expect(bridge.calls.contains('listScripts'), isTrue);
    expect(bridge.calls.contains('extensionGet'), isTrue);
    expect(bridge.recordListCalls, 0);
    expect(bridge.logListCalls, 0);

    // A log event must not force records/logs refresh while those tabs were
    // never opened.
    bridge.emit({
      'type': 'log',
      'data': {'pkg': 'com.demo.one', 'script': 'ssl.js', 'level': 'info', 'payload': 'hi'},
    });
    await tester.pump(const Duration(milliseconds: 700));
    await tester.pumpAndSettle();
    expect(bridge.recordListCalls, 0);
    expect(bridge.logListCalls, 0);

    await tester.tap(find.text('记录'));
    await tester.pumpAndSettle();
    expect(bridge.recordListCalls, 1);
    expect(bridge.logListCalls, 0);

    await tester.tap(find.text('日志'));
    await tester.pumpAndSettle();
    expect(bridge.logListCalls, 1);
  });
}