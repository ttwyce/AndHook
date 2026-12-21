import 'dart:async';

import 'package:andhook/core/bridge/core_bridge.dart';
import 'package:andhook/core/models/models.dart';
import 'package:andhook/core/state/providers.dart';
import 'package:andhook/core/theme.dart';
import 'package:andhook/core/widgets/common.dart';
import 'package:andhook/features/home/home_page.dart';
import 'package:andhook/features/logs/logs_page.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';

class _FakeBridge implements CoreBridge {
  _FakeBridge({this.reverseApps = false});
  final bool reverseApps;
  final _events = StreamController<Map<String, dynamic>>.broadcast();
  final calls = <String>[];

  void emit(Map<String, dynamic> ev) => _events.add(ev);

  @override
  Stream<Map<String, dynamic>> get events => _events.stream;

  @override
  Future<dynamic> invoke(String method, [Map<String, dynamic>? args]) async {
    calls.add(method);
    switch (method) {
      case 'getSettings':
        return Settings.defaults().copyWith(mcpToken: 'a' * 48).toJson();
      case 'getStatus':
        return {
          'injectMode': 'external',
          'root': {'active': true, 'suPresent': true, 'manager': 'Magisk', 'reason': '已获得 root 授权', 'checkedAt': 1},
          'server': {'connected': true, 'version': '17.32.1', 'host': '127.0.0.1', 'port': 8848},
          'embedded': {'running': false, 'pid': 0, 'port': 27042},
          'mcp': {'running': true, 'port': 18082, 'lan': false, 'toolCount': 49, 'tokenFingerprint': 'abcdef012345', 'requests': 3},
          'apps': [],
          'fridaVersion': '17.32.1',
          'serviceRunning': true,
        };
      case 'appList':
        final apps = [
          {
            'pkg': 'com.demo.one',
            'label': 'Demo One',
            'system': false,
            'versionName': '1.0.0',
            'configured': true,
            'enabled': true,
            'autoAttach': true,
            'injected': true,
            'pid': 4321,
            'scriptCount': 2,
            'fuse': false,
          },
          {
            'pkg': 'com.other.two',
            'label': 'Other Two',
            'system': false,
            'versionName': '2.0',
            'configured': false,
            'enabled': false,
            'autoAttach': true,
            'injected': false,
            'pid': 0,
            'scriptCount': 0,
            'fuse': true,
          },
        ];
        return {'apps': reverseApps ? apps.reversed.toList() : apps};
      case 'appSetEnabled':
        return {'ok': true};
      case 'getEngineLogs':
        return {
          'items': [
            {
              'id': 1,
              'ts': 1766300000000,
              'pkg': '',
              'script': '',
              'level': 'info',
              'message': 'HookFacade started',
            }
          ]
        };
      case 'diagnosticsExport':
        return {
          'ok': true,
          'name': 'andhook-diagnostics-20261221-120000.txt',
          'bytes': 4096,
          'lines': 42,
          'shared': true,
          'content': 'AndHook 诊断报告',
        };
      default:
        return {'ok': true};
    }
  }
}

void main() {
  group('descriptor helpers', () {
    test('paramsFromMethodDescriptor', () {
      expect(paramsFromMethodDescriptor('(Ljava/lang/String;I)V'), 'java.lang.String,int');
      expect(paramsFromMethodDescriptor('(Ljava/lang/String;[I)Z'), 'java.lang.String,int[]');
      expect(paramsFromMethodDescriptor('()V'), '');
      expect(paramsFromMethodDescriptor('(Lcom/a/B\$C;[[D)Ljava/lang/Object;'), 'com.a.B\$C,double[][]');
      expect(paramsFromMethodDescriptor('bad'), '');
    });

    test('descriptorToJavaType', () {
      expect(descriptorToJavaType('Lcom/a/B;'), 'com.a.B');
      expect(descriptorToJavaType('I'), 'int');
      expect(descriptorToJavaType('[[B'), 'byte[][]');
      expect(descriptorToJavaType('V'), 'void');
    });

    test('formatters', () {
      expect(formatTime(0), '-');
      expect(formatBytes(512), '512 B');
      expect(formatBytes(2048), '2.0 KB');
      expect(formatBytes(3 * 1024 * 1024), '3.00 MB');
    });
  });

  testWidgets('HomePage lists apps, shows status and toggles switch', (tester) async {
    final bridge = _FakeBridge();
    await tester.pumpWidget(ProviderScope(
      overrides: [bridgeProvider.overrideWithValue(bridge)],
      child: MaterialApp(
        theme: buildAndHookTheme(Brightness.light),
        home: const HomePage(),
      ),
    ));
    await tester.pumpAndSettle();

    expect(find.text('Demo One'), findsOneWidget);
    expect(find.text('Other Two'), findsOneWidget);
    expect(find.textContaining('com.demo.one'), findsOneWidget);
    expect(find.textContaining('frida 17.32.1'), findsOneWidget);
    expect(find.textContaining('Root 已激活 · Magisk'), findsOneWidget);
    expect(find.byType(Switch), findsNWidgets(2));
    expect(find.textContaining('pid 4321'), findsOneWidget);
    expect(find.text('已熔断'), findsWidgets);

    // search filter
    await tester.enterText(find.byType(TextField).first, 'other');
    await tester.pumpAndSettle();
    expect(find.text('Other Two'), findsOneWidget);
    expect(find.text('Demo One'), findsNothing);

    // clear search and toggle the second app
    await tester.enterText(find.byType(TextField).first, '');
    await tester.pumpAndSettle();
    await tester.tap(find.byType(Switch).last);
    await tester.pumpAndSettle();
    expect(bridge.calls.contains('appSetEnabled'), isTrue);
  });

  test('PlatformCoreBridge shares one event stream across subscribers', () {
    final bridge = PlatformCoreBridge();
    expect(identical(bridge.events, bridge.events), isTrue);
  });

  testWidgets('HomePage puts enabled apps above disabled apps', (tester) async {
    final bridge = _FakeBridge(reverseApps: true);
    await tester.pumpWidget(ProviderScope(
      overrides: [bridgeProvider.overrideWithValue(bridge)],
      child: MaterialApp(
        theme: buildAndHookTheme(Brightness.light),
        home: const HomePage(),
      ),
    ));
    await tester.pumpAndSettle();
    final enabledY = tester.getTopLeft(find.text('Demo One')).dy;
    final disabledY = tester.getTopLeft(find.text('Other Two')).dy;
    expect(enabledY, lessThan(disabledY));
  });

  testWidgets('LogsPage shows engine logs and exports diagnostics in one tap', (tester) async {
    final bridge = _FakeBridge();
    await tester.pumpWidget(ProviderScope(
      overrides: [bridgeProvider.overrideWithValue(bridge)],
      child: MaterialApp(
        theme: buildAndHookTheme(Brightness.light),
        home: const LogsPage(),
      ),
    ));
    await tester.pumpAndSettle();
    expect(find.text('软件内日志'), findsOneWidget);
    expect(find.textContaining('HookFacade started'), findsOneWidget);
    expect(find.text('一键导出并分享'), findsOneWidget);
    await tester.tap(find.text('一键导出并分享'));
    await tester.pumpAndSettle();
    expect(bridge.calls.contains('diagnosticsExport'), isTrue);
  });

  testWidgets('HomePage reloads appList when a status event arrives', (tester) async {
    final bridge = _FakeBridge();
    await tester.pumpWidget(ProviderScope(
      overrides: [bridgeProvider.overrideWithValue(bridge)],
      child: MaterialApp(
        theme: buildAndHookTheme(Brightness.light),
        home: const HomePage(),
      ),
    ));
    await tester.pumpAndSettle();
    final before = bridge.calls.where((c) => c == 'appList').length;
    expect(before, 1);
    bridge.emit({'type': 'status', 'data': <String, dynamic>{}});
    await tester.pump(const Duration(milliseconds: 600));
    await tester.pumpAndSettle();
    expect(bridge.calls.where((c) => c == 'appList').length, before + 1);
  });
}
