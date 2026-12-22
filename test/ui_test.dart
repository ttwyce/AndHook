import 'dart:async';

import 'package:andhook/core/bridge/core_bridge.dart';
import 'package:andhook/core/models/models.dart';
import 'package:andhook/core/state/providers.dart';
import 'package:andhook/core/theme.dart';
import 'package:andhook/core/widgets/common.dart';
import 'package:andhook/features/home/home_page.dart';
import 'package:andhook/features/shell/home_shell.dart';
import 'package:andhook/features/logs/logs_page.dart';
import 'package:andhook/features/app_detail/app_detail_page.dart';
import 'package:andhook/features/dex/dex_browser_page.dart';
import 'package:andhook/features/dex/dex_dump_page.dart';
import 'package:andhook/features/script_edit/script_edit_page.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';

class _FakeBridge implements CoreBridge {
  _FakeBridge({this.reverseApps = false, this.backGuard = true, this.dexDumpEmpty = false, this.sessionLogs = false});
  final bool reverseApps;
  final bool backGuard;
  final bool dexDumpEmpty;
  final bool sessionLogs;
  final _events = StreamController<Map<String, dynamic>>.broadcast();
  final calls = <String>[];
  final lastArgs = <String, Map<String, dynamic>?>{};

  void emit(Map<String, dynamic> ev) => _events.add(ev);

  @override
  Stream<Map<String, dynamic>> get events => _events.stream;

  @override
  Future<dynamic> invoke(String method, [Map<String, dynamic>? args]) async {
    calls.add(method);
    lastArgs[method] = args == null ? null : Map<String, dynamic>.from(args);
    switch (method) {
      case 'getSettings':
        return Settings.defaults().copyWith(mcpToken: 'a' * 48, backGuard: backGuard).toJson();
      case 'getStatus':
        return {
          'injectMode': 'external',
          'root': {'active': true, 'suPresent': true, 'manager': 'Magisk', 'reason': '已获得 root 授权', 'checkedAt': 1},
          'server': {'connected': true, 'version': '17.32.1', 'host': '127.0.0.1', 'port': 8848},
          'embedded': {'running': false, 'pid': 0, 'port': 27042},
          'mcp': {'running': true, 'port': 18082, 'lan': false, 'toolCount': 53, 'tokenFingerprint': 'abcdef012345', 'requests': 3},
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
          },
        ];
        return {'apps': reverseApps ? apps.reversed.toList() : apps};
      case 'appSetEnabled':
        return {'ok': true};
      case 'appSetAutoDexDump':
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
            'injectDelaySec': 3,
            'processFilter': 'com.demo.one:push',
            'autoDexDump': false,
          },
          'runtime': {'injected': false, 'pid': 0, 'lastError': ''},
        };
      case 'hookList':
        return {'hooks': []};
      case 'listScripts':
        return {
          'scripts': [
            {
              'name': 'ssl.js', 'enabled': true, 'size': 120, 'updatedAt': 1000,
              'loaded': true, 'status': 'loaded', 'loadedPids': [4321],
              'logCount': 2, 'recordCount': 1, 'lastLogMessage': 'hook ready',
              'lastLogLevel': 'info', 'lastError': '',
            },
            {
              'name': 'bad.js', 'enabled': true, 'size': 40, 'updatedAt': 2000,
              'loaded': false, 'status': 'failed', 'loadedPids': [],
              'logCount': 0, 'recordCount': 0,
              'lastError': 'SyntaxError: boom', 'lastErrorAt': 3000,
            },
          ]
        };
      case 'extensionGet':
        return {
          'extensions': {},
          'catalog': {'groups': [], 'switches': []},
        };
      case 'recordList':
        return {'items': []};
      case 'logSessions':
        if (!sessionLogs) return {'sessions': []};
        return {
          'sessions': [
            {
              'id': 7, 'pkg': 'com.demo.one', 'pid': 4321, 'processName': 'com.demo.one',
              'startedAt': 1766300000000, 'endedAt': 0, 'endType': 'RUNNING', 'endReason': '',
              'active': true, 'scripts': ['ssl.js'],
              'counts': {'debug': 0, 'info': 1, 'warn': 0, 'error': 1, 'fatal': 0, 'total': 2},
            },
            {
              'id': 6, 'pkg': 'com.demo.one', 'pid': 4100, 'processName': 'com.demo.one',
              'startedAt': 1766299000000, 'endedAt': 1766299060000, 'endType': 'CRASH',
              'endReason': 'signal 11', 'active': false, 'scripts': ['ssl.js', 'other.js'],
              'counts': {'debug': 0, 'info': 1, 'warn': 0, 'error': 0, 'fatal': 1, 'total': 2},
            },
          ],
        };
      case 'logExport':
        return {'ok': true, 'shared': true, 'name': 'andhook-test.txt', 'content': 'exported'};
      case 'logList':
        final all = sessionLogs
            ? [
                {'id': 1, 'ts': 1766300000000, 'pkg': 'com.demo.one', 'sessionId': 7, 'pid': 4321, 'script': 'ssl.js', 'source': 'script', 'level': 'info', 'message': 'hook ready'},
                {'id': 2, 'ts': 1766300001000, 'pkg': 'com.demo.one', 'sessionId': 7, 'pid': 4321, 'script': 'ssl.js', 'source': 'script', 'level': 'error', 'message': 'ssl failed'},
                {'id': 3, 'ts': 1766300002000, 'pkg': 'com.demo.one', 'sessionId': 6, 'pid': 4100, 'script': 'other.js', 'source': 'script', 'level': 'info', 'message': 'other msg'},
                {'id': 4, 'ts': 1766300003000, 'pkg': 'com.demo.one', 'sessionId': 6, 'pid': 4100, 'script': 'ssl.js', 'source': 'script', 'level': 'fatal', 'message': 'fatal crash'},
              ]
            : [
                {'id': 1, 'ts': 1766300000000, 'pkg': 'com.demo.one', 'script': 'ssl.js', 'level': 'info', 'message': 'hook ready'},
                {'id': 2, 'ts': 1766300001000, 'pkg': 'com.demo.one', 'script': 'ssl.js', 'level': 'error', 'message': 'ssl failed'},
                {'id': 3, 'ts': 1766300002000, 'pkg': 'com.demo.one', 'script': 'other.js', 'level': 'info', 'message': 'other msg'},
              ];
        final script = args?['script'];
        final level = args?['level'];
        final sid = args?['sessionId'];
        final filtered = all.where((e) => (script == null || e['script'] == script) &&
            (level == null || e['level'] == level) &&
            (sid == null || (e['sessionId'] ?? 0) == sid)).toList();
        return {'items': filtered, 'total': filtered.length, 'hasMore': false};
      case 'scriptCheck':
        final code = '${args?['code'] ?? ''}';
        if (code.contains('BROKEN')) {
          return {'ok': false, 'error': "意外的 '}'，没有匹配的 '{'", 'line': 2, 'column': 1};
        }
        return {'ok': true, 'error': '', 'line': 0, 'column': 0};
      case 'scriptTestRun':
        return {
          'ok': true,
          'stage': 'done',
          'loadedPids': [4321],
          'logs': [
            {'level': 'info', 'message': 'hook ready'},
          ],
          'errors': [],
        };
      case 'dexDumpProfiles':
        return {
          'profiles': [
            {'id': 'auto', 'label': '自动识别', 'description': '自动选择策略', 'tip': ''},
            {'id': 'bangcle', 'label': '梆梆', 'description': '梆梆专版策略', 'tip': '先点遍目标页面'},
            {'id': '360', 'label': '360加固', 'description': '360 基础策略', 'tip': ''},
            {'id': 'tencent', 'label': '腾讯乐固', 'description': '乐固基础策略', 'tip': ''},
            {'id': 'ijiami', 'label': '爱加密', 'description': '爱加密基础策略', 'tip': ''},
            {'id': 'naga', 'label': '娜迦', 'description': '娜迦基础策略', 'tip': ''},
            {'id': 'self', 'label': '自研/其他', 'description': '通用策略', 'tip': ''},
          ],
          'detected': {'packer': 'bangcle', 'label': '梆梆加固企业版', 'evidence': ['lib/libDexHelper.so'], 'confidence': 90},
          'apkCount': 1,
        };
      case 'dexDumpList':
        return {
          'pkg': args?['pkg'],
          'batches': [
            {
              'id': 'b123abc',
              'pkg': 'com.demo.one',
              'pid': 4321,
              'createdAt': 1766300000000,
              'durationMs': 1200,
              'totalBytes': 2048,
              'packer': 'bangcle',
              'packerLabel': '梆梆加固企业版',
              'source': 'auto',
              'stats': {'ranges': 12, 'saved': 1, 'duplicates': 2, 'invalidDex': 1, 'truncated': 0, 'scannedBytes': 1048576},
              'dexes': [
                {'file': 'dex_1.dex', 'size': 2048, 'md5': 'abcdef0123456789', 'classes': 2, 'methods': 4, 'address': '0x1000', 'shell': true, 'stubMethods': 3},
              ],
            }
          ],
        };
      case 'dexDumpRun':
        if (dexDumpEmpty) {
          return {
            'ok': true,
            'saved': 0,
            'batch': null,
            'durationMs': 41000,
            'stats': {
              'ranges': 88, 'scannedBytes': 536870912, 'found': 2, 'deepCandidates': 6,
              'deepInvalid': 4, 'saved': 0, 'repaired': 0, 'duplicates': 0, 'invalidDex': 2,
              'truncated': 1, 'errors': 0, 'timedOut': true,
            },
            'message': '扫描超时（仅扫描了部分内存），未在内存中找到可导出的 DEX',
          };
        }
        final requested = '${args?['packer'] ?? 'auto'}';
        final resolved = requested == 'auto' ? 'bangcle' : requested;
        return {
          'ok': true,
          'saved': 1,
          'batch': {'id': 'b123abc'},
          'packer': resolved,
          'packerLabel': resolved == 'bangcle' ? '梆梆加固企业版' : requested,
          'durationMs': 1200,
          'stats': {'saved': 1, 'duplicates': 2, 'invalidDex': 1, 'truncated': 0, 'scannedBytes': 1048576, 'found': 3, 'deepCandidates': 1, 'corruptMagicHits': 1, 'repaired': 1, 'pathSent': 1, 'shellDexes': 1, 'stubMethods': 3},
          'message': '已提取 1 个 DEX',
        };
      case 'dexDumpParse':
        return {
          'ok': true,
          'totalClasses': 2,
          'totalMethods': 4,
          'matched': 1,
          'returned': 1,
          'truncated': false,
          'classes': [
            {
              'javaName': 'com.demo.Test',
              'descriptor': 'Lcom/demo/Test;',
              'superclass': 'java.lang.Object',
              'isInterface': false,
              'methodCount': 1,
              'fieldCount': 0,
              'methods': [
                {'name': 'add', 'descriptor': '()V', 'accessFlags': 1, 'static': false},
              ],
              'fields': [],
            }
          ],
        };
      case 'dexDumpExport':
        return {'ok': true, 'name': 'andhook-dump-com.demo.one-b123abc.zip', 'size': 1024, 'shared': true};
      case 'dexDumpDelete':
        return {'ok': true, 'deleted': true};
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

  testWidgets('ScriptEditPage prechecks syntax and runs one-tap trial on unsaved code', (tester) async {
    final bridge = _FakeBridge();
    await tester.pumpWidget(ProviderScope(
      overrides: [bridgeProvider.overrideWithValue(bridge)],
      child: const MaterialApp(home: ScriptEditPage(pkg: 'com.demo.one')),
    ));
    await tester.pumpAndSettle();
    expect(find.text('语法预检'), findsOneWidget);
    expect(find.text('一键试跑'), findsOneWidget);

    // A broken script is reported with line/column info by the pre-check.
    await tester.enterText(find.byType(TextField).last, 'function f() {\n  BROKEN');
    await tester.tap(find.text('语法预检'));
    await tester.pumpAndSettle();
    expect(find.text('语法预检未通过'), findsOneWidget);
    expect(find.textContaining('第 2 行，第 1 列'), findsOneWidget);
    await tester.tap(find.text('知道了'));
    await tester.pumpAndSettle();

    // A valid script passes pre-check and the trial run shows captured output.
    await tester.enterText(find.byType(TextField).last, 'console.log("hello")');
    await tester.tap(find.text('语法预检'));
    await tester.pumpAndSettle();
    expect(find.text('语法预检通过'), findsOneWidget);

    await tester.tap(find.text('一键试跑'));
    await tester.pumpAndSettle();
    expect(find.text('试跑成功'), findsOneWidget);
    expect(find.textContaining('已加载到目标会话 PID：4321'), findsOneWidget);
    expect(find.textContaining('[info] hook ready'), findsOneWidget);
    expect(bridge.calls.where((c) => c == 'scriptTestRun').length, 1);
    await tester.tap(find.text('关闭'));
    await tester.pumpAndSettle();
  });

  testWidgets('AppDetailPage shows script status, filters logs per script and saves inject timing', (tester) async {
    final bridge = _FakeBridge();
    await tester.binding.setSurfaceSize(const Size(430, 900));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    await tester.pumpWidget(ProviderScope(
      overrides: [bridgeProvider.overrideWithValue(bridge)],
      child: const MaterialApp(home: AppDetailPage(pkg: 'com.demo.one')),
    ));
    await tester.pumpAndSettle();

    // Header shows configured injection timing and the dump entry.
    expect(find.text('延迟 3s'), findsOneWidget);
    expect(find.text('脱壳'), findsOneWidget);
    expect(find.textContaining('仅进程 com.demo.one:push'), findsOneWidget);

    // Scripts tab shows per-script runtime status, PID, last error and counters.
    await tester.tap(find.text('脚本 2'));
    await tester.pumpAndSettle();
    expect(find.text('运行中'), findsOneWidget);
    expect(find.text('异常'), findsOneWidget);
    expect(find.textContaining('最近错误：SyntaxError: boom'), findsOneWidget);
    expect(find.textContaining('PID 4321'), findsWidgets);
    expect(find.textContaining('日志 2 · 记录 1'), findsOneWidget);

    // "查看日志" jumps to the Logs tab pre-filtered to ssl.js.
    await tester.tap(find.byType(PopupMenuButton<String>).first);
    await tester.pumpAndSettle();
    await tester.tap(find.text('查看日志'));
    await tester.pumpAndSettle();
    expect(bridge.lastArgs['logList']?['script'], 'ssl.js');
    expect(find.textContaining('hook ready'), findsOneWidget);
    expect(find.textContaining('ssl failed'), findsOneWidget);
    expect(find.textContaining('other msg'), findsNothing);

    // Level filter narrows to errors.
    final errorChip = find.widgetWithText(ChoiceChip, 'ERROR');
    await tester.ensureVisible(errorChip);
    await tester.pumpAndSettle();
    await tester.tap(errorChip);
    await tester.pumpAndSettle();
    expect(bridge.lastArgs['logList']?['level'], 'error');
    expect(find.textContaining('ssl failed'), findsOneWidget);
    expect(find.textContaining('hook ready'), findsNothing);

    // Reset clears both script and level filters.
    await tester.tap(find.text('重置过滤'));
    await tester.pumpAndSettle();
    expect(bridge.lastArgs['logList']?['level'], isNull);
    expect(find.textContaining('other msg'), findsOneWidget);

    // Inject timing dialog saves delay + process filter.
    await tester.tap(find.text('注入时机'));
    await tester.pumpAndSettle();
    final fields = find.descendant(of: find.byType(AlertDialog), matching: find.byType(TextField));
    await tester.enterText(fields.at(0), '5');
    await tester.enterText(fields.at(1), 'com.demo.one:*');
    await tester.tap(find.text('保存'));
    await tester.pumpAndSettle();
    expect(bridge.lastArgs['appSetInjectTiming']?['delaySec'], 5);
    expect(bridge.lastArgs['appSetInjectTiming']?['processFilter'], 'com.demo.one:*');

    // Auto dex dump switch calls appSetAutoDexDump with the target pkg.
    await tester.tap(find.byType(Switch).first);
    await tester.pumpAndSettle();
    expect(bridge.lastArgs['appSetAutoDexDump']?['pkg'], 'com.demo.one');
    expect(bridge.lastArgs['appSetAutoDexDump']?['autoDexDump'], isTrue);
  });


  testWidgets('Session logs select sessions, show level badges, filter and export', (tester) async {
    final bridge = _FakeBridge(sessionLogs: true);
    await tester.binding.setSurfaceSize(const Size(430, 900));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    await tester.pumpWidget(ProviderScope(
      overrides: [bridgeProvider.overrideWithValue(bridge)],
      child: const MaterialApp(home: AppDetailPage(pkg: 'com.demo.one')),
    ));
    await tester.pumpAndSettle();

    await tester.tap(find.text('日志'));
    await tester.pumpAndSettle();
    expect(find.text('会话 #7'), findsOneWidget);
    expect(find.text('运行中'), findsWidgets);
    expect(find.textContaining('PID 4321'), findsWidgets);
    expect(bridge.lastArgs['logList']?['sessionId'], 7);
    expect(find.textContaining('hook ready'), findsOneWidget);
    expect(find.textContaining('ssl failed'), findsOneWidget);
    expect(find.textContaining('other msg'), findsNothing);
    expect(find.text('INFO 1'), findsOneWidget);
    expect(find.text('ERROR 1'), findsOneWidget);

    // Switch to the crashed historical session via the session picker.
    await tester.tap(find.text('会话 #7'));
    await tester.pumpAndSettle();
    expect(find.text('选择会话日志'), findsOneWidget);
    expect(find.text('会话 #6'), findsOneWidget);
    await tester.tap(find.text('会话 #6'));
    await tester.pumpAndSettle();
    expect(bridge.lastArgs['logList']?['sessionId'], 6);
    expect(find.textContaining('other msg'), findsOneWidget);
    expect(find.textContaining('fatal crash'), findsOneWidget);
    expect(find.textContaining('hook ready'), findsNothing);

    // Level filter narrows the selected session to FATAL.
    await tester.drag(find.text('全部'), const Offset(-320, 0), warnIfMissed: false);
    await tester.pumpAndSettle();
    final fatalChip = find.widgetWithText(ChoiceChip, 'FATAL');
    expect(fatalChip, findsOneWidget);
    await tester.tap(fatalChip);
    await tester.pumpAndSettle();
    expect(bridge.lastArgs['logList']?['level'], 'fatal');
    expect(find.textContaining('fatal crash'), findsOneWidget);
    expect(find.textContaining('other msg'), findsNothing);
    await tester.tap(find.text('重置过滤'));
    await tester.pumpAndSettle();

    // Export the selected session through the system share path.
    await tester.tap(find.byTooltip('导出与清理'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('导出当前会话日志…'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('TXT 文本日志'));
    await tester.pumpAndSettle();
    expect(bridge.lastArgs['logExport']?['sessionId'], 6);
    expect(bridge.lastArgs['logExport']?['format'], 'txt');
    expect(bridge.lastArgs['logExport']?['share'], isTrue);
    expect(find.textContaining('已打开分享面板'), findsOneWidget);
  });

  testWidgets('HomeShell back guard requires two presses on Home and returns Home from other tabs', (tester) async {
    final popCalls = <String>[];
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.setMockMethodCallHandler(
      SystemChannels.platform,
      (call) async {
        if (call.method == 'SystemNavigator.pop') popCalls.add(call.method);
        return null;
      },
    );
    addTearDown(() => TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(SystemChannels.platform, null));

    GoRouter makeRouter(String initial) => GoRouter(
          initialLocation: initial,
          routes: [
            GoRoute(path: '/', builder: (c, s) => const HomeShell(tab: 0)),
            GoRoute(path: '/records', builder: (c, s) => const HomeShell(tab: 1)),
            GoRoute(path: '/scripts', builder: (c, s) => const HomeShell(tab: 2)),
            GoRoute(path: '/settings', builder: (c, s) => const HomeShell(tab: 3)),
          ],
        );

    // First back press on Home only shows the hint; second press within 2s exits.
    final router = makeRouter('/');
    await tester.pumpWidget(ProviderScope(
      overrides: [bridgeProvider.overrideWithValue(_FakeBridge())],
      child: MaterialApp.router(
        theme: buildAndHookTheme(Brightness.light),
        routerConfig: router,
      ),
    ));
    await tester.pumpAndSettle();
    await tester.binding.handlePopRoute();
    await tester.pump();
    expect(find.text('再按一次返回键退出 AndHook'), findsOneWidget);
    expect(popCalls, isEmpty);
    await tester.binding.handlePopRoute();
    await tester.pump();
    expect(popCalls, hasLength(1));

    // Back on a non-home tab returns to Home instead of exiting.
    await tester.pumpWidget(const SizedBox.shrink());
    await tester.pumpAndSettle();
    final router2 = makeRouter('/records');
    await tester.pumpWidget(ProviderScope(
      overrides: [bridgeProvider.overrideWithValue(_FakeBridge())],
      child: MaterialApp.router(
        key: const ValueKey('records-app'),
        theme: buildAndHookTheme(Brightness.light),
        routerConfig: router2,
      ),
    ));
    await tester.pumpAndSettle();
    await tester.binding.handlePopRoute();
    await tester.pumpAndSettle();
    expect(router2.routerDelegate.currentConfiguration.uri.path, '/');
    expect(popCalls, hasLength(1));
    expect(find.text('再按一次返回键退出 AndHook'), findsNothing);
  });

  testWidgets('HomeShell back guard can be turned off in settings', (tester) async {
    final popCalls = <String>[];
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.setMockMethodCallHandler(
      SystemChannels.platform,
      (call) async {
        if (call.method == 'SystemNavigator.pop') popCalls.add(call.method);
        return null;
      },
    );
    addTearDown(() => TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(SystemChannels.platform, null));

    final router = GoRouter(
      initialLocation: '/',
      routes: [GoRoute(path: '/', builder: (c, s) => const HomeShell(tab: 0))],
    );
    await tester.pumpWidget(ProviderScope(
      overrides: [bridgeProvider.overrideWithValue(_FakeBridge(backGuard: false))],
      child: MaterialApp.router(
        theme: buildAndHookTheme(Brightness.light),
        routerConfig: router,
      ),
    ));
    await tester.pumpAndSettle();
    await tester.binding.handlePopRoute();
    await tester.pump();
    expect(popCalls, hasLength(1));
    expect(find.text('再按一次返回键退出 AndHook'), findsNothing);
  });


  testWidgets('DexDumpPage lists results, runs dump, exports and deletes', (tester) async {
    final bridge = _FakeBridge();
    await tester.binding.setSurfaceSize(const Size(430, 900));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    await tester.pumpWidget(ProviderScope(
      overrides: [bridgeProvider.overrideWithValue(bridge)],
      child: MaterialApp(
        theme: buildAndHookTheme(Brightness.light),
        home: const DexDumpPage(pkg: 'com.demo.one'),
      ),
    ));
    await tester.pumpAndSettle();
    expect(bridge.calls.where((c) => c == 'dexDumpList').length, 1);
    expect(bridge.calls.where((c) => c == 'dexDumpProfiles').length, 1);
    expect(find.textContaining('已识别：梆梆加固企业版'), findsOneWidget);
    expect(find.text('脱壳分类'), findsOneWidget);
    expect(find.text('梆梆'), findsOneWidget);
    expect(find.text('360加固'), findsOneWidget);
    expect(find.text('腾讯乐固'), findsOneWidget);
    expect(find.text('爱加密'), findsOneWidget);
    expect(find.text('娜迦'), findsOneWidget);
    expect(find.text('自研/其他'), findsOneWidget);
    expect(find.text('批次 b123abc'), findsOneWidget);
    expect(find.text('自动脱壳'), findsWidgets);
    expect(bridge.calls.where((c) => c == 'appGet').length, greaterThanOrEqualTo(1));
    expect(find.text('dex_1.dex'), findsOneWidget);
    expect(find.textContaining('2 类 · 4 方法'), findsOneWidget);
    expect(find.textContaining('md5 abcdef01'), findsOneWidget);
    expect(find.textContaining('疑似壳 DEX'), findsOneWidget);
    expect(find.textContaining('方法未还原 3'), findsOneWidget);

    await tester.tap(find.text('开始脱壳'));
    await tester.pumpAndSettle();
    expect(bridge.calls.where((c) => c == 'dexDumpRun').length, 1);
    expect(bridge.lastArgs['dexDumpRun']?['packer'], 'auto');
    expect(find.text('本次结果'), findsOneWidget);
    expect(find.text('保存 1'), findsOneWidget);
    expect(find.text('策略 梆梆加固企业版'), findsOneWidget);
    expect(find.text('损坏魔数命中 1'), findsOneWidget);
    expect(find.text('疑似壳 DEX 1'), findsOneWidget);
    expect(find.text('方法未还原 3'), findsOneWidget);
    expect(find.textContaining('未还原（抽取/NOP）'), findsOneWidget);
    expect(find.textContaining('超限'), findsNothing);

    await tester.ensureVisible(find.text('导出 ZIP'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('导出 ZIP'));
    await tester.pumpAndSettle();
    expect(bridge.calls.where((c) => c == 'dexDumpExport').length, 1);

    await tester.ensureVisible(find.byTooltip('删除'));
    await tester.pumpAndSettle();
    await tester.tap(find.byTooltip('删除'));
    await tester.pumpAndSettle();
    expect(find.text('确定'), findsOneWidget);
    await tester.tap(find.text('确定'));
    await tester.pumpAndSettle();
    expect(bridge.calls.where((c) => c == 'dexDumpDelete').length, 1);
  });

  testWidgets('DexDumpPage lets user pick a packer profile and sends it to dump', (tester) async {
    final bridge = _FakeBridge();
    await tester.binding.setSurfaceSize(const Size(430, 1000));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    await tester.pumpWidget(ProviderScope(
      overrides: [bridgeProvider.overrideWithValue(bridge)],
      child: MaterialApp(
        theme: buildAndHookTheme(Brightness.light),
        home: const DexDumpPage(pkg: 'com.demo.one'),
      ),
    ));
    await tester.pumpAndSettle();
    await tester.tap(find.text('梆梆'));
    await tester.pumpAndSettle();
    expect(find.textContaining('当前策略：梆梆 · 增强'), findsOneWidget);
    expect(find.textContaining('先点遍目标页面'), findsWidgets);
    await tester.tap(find.text('开始脱壳'));
    await tester.pumpAndSettle();
    expect(bridge.lastArgs['dexDumpRun']?['packer'], 'bangcle');
  });

  testWidgets('DexDumpPage shows zero-result summary with deep-search diagnostics', (tester) async {
    final bridge = _FakeBridge(dexDumpEmpty: true);
    await tester.binding.setSurfaceSize(const Size(430, 1200));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    await tester.pumpWidget(ProviderScope(
      overrides: [bridgeProvider.overrideWithValue(bridge)],
      child: MaterialApp(
        theme: buildAndHookTheme(Brightness.light),
        home: const DexDumpPage(pkg: 'com.demo.one'),
      ),
    ));
    await tester.pumpAndSettle();
    await tester.ensureVisible(find.text('开始脱壳'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('开始脱壳'));
    await tester.pumpAndSettle();
    expect(find.text('本次结果'), findsOneWidget);
    expect(find.text('保存 0'), findsOneWidget);
    expect(find.text('扫描超时（部分内存）'), findsOneWidget);
    expect(find.text('深度候选 6'), findsOneWidget);
    expect(find.text('DEX 头命中 2'), findsOneWidget);
    expect(find.textContaining('先把目标应用各页面点一遍'), findsOneWidget);
  });

  testWidgets('DexBrowserPage dump mode loads and filters dumped DEX classes', (tester) async {
    final bridge = _FakeBridge();
    await tester.pumpWidget(ProviderScope(
      overrides: [bridgeProvider.overrideWithValue(bridge)],
      child: MaterialApp(
        theme: buildAndHookTheme(Brightness.light),
        home: const DexBrowserPage(initialPkg: 'com.demo.one', dumpBatch: 'b123abc', dumpFile: 'dex_1.dex'),
      ),
    ));
    await tester.pumpAndSettle();
    expect(bridge.calls.where((c) => c == 'dexFiles').length, 0);
    expect(bridge.lastArgs['dexDumpParse']?['pkg'], 'com.demo.one');
    expect(bridge.lastArgs['dexDumpParse']?['batch'], 'b123abc');
    expect(bridge.lastArgs['dexDumpParse']?['file'], 'dex_1.dex');
    expect(find.textContaining('内存脱壳 · com.demo.one'), findsOneWidget);
    expect(find.textContaining('com.demo.Test'), findsOneWidget);

    await tester.enterText(find.byType(TextField), 'Test');
    await tester.tap(find.byIcon(Icons.arrow_forward));
    await tester.pumpAndSettle();
    expect(bridge.lastArgs['dexDumpParse']?['query'], 'Test');
  });
}
