import 'dart:async';
import 'dart:convert';

import 'package:andhook/core/bridge/core_bridge.dart';
import 'package:andhook/core/models/models.dart';
import 'package:andhook/core/state/providers.dart';
import 'package:andhook/core/theme.dart';
import 'package:andhook/features/app_detail/app_detail_page.dart';
import 'package:andhook/features/records/records_page.dart';
import 'package:andhook/features/scripts/scripts_page.dart';
import 'package:andhook/features/shell/home_shell.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:go_router/go_router.dart';
import 'package:material_ui/material_ui.dart';

class _WbBridge implements CoreBridge {
  _WbBridge() {
    final now = DateTime.now().millisecondsSinceEpoch;
    records = [
      {
        'id': 101,
        'pkg': 'com.demo.one',
        'pid': 4321,
        'time': now - 2000,
        'type': 'CRASH',
        'subType': 'SIGSEGV',
        'className': '',
        'methodName': '',
        'params': '',
        'result': '目标进程崩溃：signal 11',
        'stack': 'backtrace line',
        'extra': jsonEncode({'crashSummary': 'signal 11', 'reasonName': 'SIGSEGV'}),
        'script': '',
        'marked': false,
        'read': false,
      },
      {
        'id': 100,
        'pkg': 'com.demo.one',
        'pid': 4321,
        'time': now - 3000,
        'type': 'EXIT',
        'subType': 'detached',
        'className': '',
        'methodName': '',
        'params': '',
        'result': '会话结束：detached',
        'stack': '',
        'extra': jsonEncode({'reasonName': 'detached'}),
        'script': '',
        'marked': false,
        'read': false,
      },
      {
        'id': 99,
        'pkg': 'com.demo.one',
        'pid': 4321,
        'time': now - 4000,
        'type': 'ERROR',
        'subType': 'script',
        'className': '',
        'methodName': '',
        'params': '',
        'result': 'script error: boom',
        'stack': '',
        'extra': '',
        'script': 'bad.js',
        'marked': true,
        'read': true,
      },
      {
        'id': 98,
        'pkg': 'com.shop.app',
        'pid': 3000,
        'time': now - 86400000,
        'type': 'HOOK',
        'subType': '',
        'className': 'com.a.B',
        'methodName': 'c',
        'params': 'arg1',
        'result': 'ret=1',
        'stack': '',
        'extra': '',
        'script': 'lazy.js',
        'marked': false,
        'read': true,
      },
    ];
  }

  final _events = StreamController<Map<String, dynamic>>.broadcast();
  final calls = <String>[];
  final callArgs = <String, List<Map<String, dynamic>?>>{};

  late List<Map<String, dynamic>> records;
  bool demoRunning = true;
  int unreadAudit = 2;
  bool badFailed = true;

  List<Map<String, dynamic>?> argsOf(String method) => callArgs[method] ?? const [];
  Map<String, dynamic>? lastArgs(String method) => argsOf(method).isEmpty ? null : argsOf(method).last;

  void emit(Map<String, dynamic> ev) => _events.add(ev);

  Map<String, dynamic> _script({
    required String name,
    bool enabled = true,
    bool loaded = false,
    String status = 'idle',
    String lastError = '',
    String lastLogMessage = '',
    List<int> pids = const [],
    bool generated = false,
    int updatedAt = 0,
  }) =>
      {
        'name': name,
        'enabled': enabled,
        'size': 120,
        'updatedAt': updatedAt,
        'loaded': loaded,
        'generated': generated,
        'status': status,
        'loadedPids': pids,
        'lastError': lastError,
        'lastErrorAt': lastError.isEmpty ? 0 : updatedAt,
        'lastLoadedAt': loaded ? updatedAt : 0,
        'lastLogAt': lastLogMessage.isEmpty ? 0 : updatedAt,
        'lastLogLevel': lastLogMessage.isEmpty ? '' : 'info',
        'lastLogMessage': lastLogMessage,
        'logCount': lastLogMessage.isEmpty ? 0 : 4,
        'recordCount': lastLogMessage.isEmpty ? 0 : 2,
      };

  List<Map<String, dynamic>> _overviewApps() => [
        {
          'pkg': 'com.demo.one',
          'label': 'Demo One',
          'configured': true,
          'enabled': true,
          'injected': demoRunning,
          'pid': demoRunning ? 4321 : 0,
          'updatedAt': 5000,
          'scripts': [
            _script(
              name: 'ssl.js', enabled: true, loaded: true, status: 'loaded',
              lastLogMessage: 'hook ready', pids: [4321], updatedAt: 4000,
            ),
            _script(
              name: 'bad.js', enabled: true, loaded: false, status: badFailed ? 'failed' : 'idle',
              lastError: badFailed ? 'SyntaxError: boom' : '', updatedAt: 4300,
            ),
            _script(name: 'off.js', enabled: false, status: 'idle', updatedAt: 3000),
            _script(
              name: '__generated__.js', enabled: true, loaded: true, status: 'loaded',
              generated: true, pids: [4321], updatedAt: 4100,
            ),
          ],
        },
        {
          'pkg': 'com.shop.app',
          'label': 'Shop App',
          'configured': true,
          'enabled': true,
          'injected': false,
          'pid': 0,
          'updatedAt': 1000,
          'scripts': [
            _script(name: 'lazy.js', enabled: true, status: 'idle', lastLogMessage: 'waiting for target', updatedAt: 2500),
          ],
        },
        {
          'pkg': 'com.recent.app',
          'label': 'Recent App',
          'configured': true,
          'enabled': true,
          'injected': false,
          'pid': 0,
          'updatedAt': 9000,
          'scripts': [_script(name: 'recent.js', enabled: true, status: 'idle', updatedAt: 9000)],
        },
      ];

  @override
  Stream<Map<String, dynamic>> get events => _events.stream;

  @override
  Future<dynamic> invoke(String method, [Map<String, dynamic>? args]) async {
    calls.add(method);
    if (args != null) callArgs.putIfAbsent(method, () => []).add(Map<String, dynamic>.from(args));
    switch (method) {
      case 'getSettings':
        return Settings.defaults().copyWith(mcpToken: 'a' * 48, backGuard: true).toJson();
      case 'getStatus':
        return {
          'injectMode': 'external',
          'root': {'active': true, 'suPresent': true, 'manager': 'Magisk', 'reason': '已获得 root 授权', 'checkedAt': 1},
          'server': {'connected': true, 'version': '17.32.1', 'host': '127.0.0.1', 'port': 8848},
          'embedded': {'running': false, 'pid': 0, 'port': 27042},
          'mcp': {'running': false, 'port': 18082, 'lan': false, 'toolCount': 60},
          'apps': [],
          'fridaVersion': '17.32.1',
          'serviceRunning': true,
        };
      case 'appList':
        return {
          'apps': [
            {
              'pkg': 'com.demo.one', 'label': 'Demo One', 'versionName': '1.0', 'configured': true,
              'enabled': true, 'autoAttach': true, 'injected': demoRunning, 'pid': demoRunning ? 4321 : 0, 'scriptCount': 3,
            },
          ],
        };
      case 'appIcons':
        return {'icons': {'com.demo.one': ''}};
      case 'recordStats':
        return {
          'total': records.length, 'marked': records.where((r) => r['marked'] == true).length,
          'unread': records.where((r) => r['read'] != true).length,
          'unreadAudit': unreadAudit,
          'byType': {'CRASH': 1, 'EXIT': 1, 'ERROR': 1, 'HOOK': 1},
        };
      case 'recordList':
        final q = args ?? const {};
        var list = [...records];
        final type = '${q['type'] ?? ''}'.trim();
        if (type.isNotEmpty) {
          final types = type.split(',').map((e) => e.trim()).toSet();
          list = list.where((r) => types.contains(r['type'])).toList();
        }
        if ('${q['pkg'] ?? ''}'.isNotEmpty) list = list.where((r) => r['pkg'] == q['pkg']).toList();
        if ('${q['script'] ?? ''}'.isNotEmpty) list = list.where((r) => r['script'] == q['script']).toList();
        if (q['read'] is bool) list = list.where((r) => (r['read'] == true) == q['read']).toList();
        if (q['marked'] is bool) list = list.where((r) => (r['marked'] == true) == q['marked']).toList();
        if ('${q['keyword'] ?? ''}'.isNotEmpty) {
          final kw = '${q['keyword']}'.toLowerCase();
          list = list.where((r) => '${r['result']}'.toLowerCase().contains(kw)).toList();
        }
        if (q['since'] is num) list = list.where((r) => (r['time'] as int) >= (q['since'] as num).toInt()).toList();
        return {'items': list, 'total': list.length, 'hasMore': false};
      case 'recordSetState':
        final ids = <int>[];
        if (args?['ids'] is List) ids.addAll((args!['ids'] as List).map((e) => (e as num).toInt()));
        if (args?['id'] is num) ids.add((args!['id'] as num).toInt());
        for (final r in records) {
          if (ids.contains(r['id'])) {
            if (args?['read'] is bool) r['read'] = args!['read'];
            if (args?['marked'] is bool) r['marked'] = args!['marked'];
          }
        }
        return {'ok': true, 'updated': ids.length};
      case 'recordDelete':
        var deleted = 0;
        if (args?['ids'] is List) {
          final ids = (args!['ids'] as List).map((e) => (e as num).toInt()).toSet();
          final before = records.length;
          records.removeWhere((r) => ids.contains(r['id']));
          deleted = before - records.length;
        } else {
          deleted = records.where((r) => r['type'] == 'CRASH' || r['type'] == 'EXIT' || r['type'] == 'ERROR').length.clamp(0, 1);
        }
        return {'ok': true, 'deleted': deleted};
      case 'recordExport':
        return {
          'ok': true, 'format': args?['format'] ?? 'json', 'content': '[]', 'count': 1,
          'shared': true, 'shareError': '', 'name': 'andhook-records-x.json', 'bytes': 2,
        };
      case 'scriptOverview':
        return {'apps': _overviewApps()};
      case 'scriptEnable':
        return {'ok': true};
      case 'scriptReload':
        return {'ok': true};
      case 'scriptDelete':
        return {'ok': true};
      case 'scriptGet':
        return {'name': args?['name'], 'code': 'console.log("script");', 'enabled': true};
      case 'scriptImport':
        return {'ok': true, 'script': {'name': args?['name']}};
      case 'scriptTemplates':
        return {'templates': []};
      case 'appGet':
        return {
          'pkg': 'com.demo.one', 'label': 'Demo One', 'installed': true,
          'config': {
            'pkg': 'com.demo.one', 'appName': 'Demo One', 'enabled': true,
            'autoAttach': true, 'autoAttachSubprocess': false, 'injectDelaySec': 0,
            'processFilter': '', 'autoDexDump': false,
          },
          'runtime': {'injected': demoRunning, 'pid': demoRunning ? 4321 : 0, 'lastError': ''},
        };
      case 'hookList':
        return {'hooks': []};
      case 'listScripts':
        return {
          'scripts': _overviewApps().first['scripts']!.where((s) => s['generated'] != true).toList(),
        };
      case 'extensionGet':
        return {'extensions': {}, 'catalog': {'groups': [], 'switches': []}};
      case 'logSessions':
        return {
          'sessions': [
            {
              'id': 7, 'pkg': 'com.demo.one', 'pid': 4321, 'processName': 'com.demo.one',
              'startedAt': DateTime.now().millisecondsSinceEpoch - 60000,
              'endedAt': 0, 'endType': 'RUNNING', 'endReason': '', 'active': true,
              'scripts': ['ssl.js', 'bad.js'], 'counts': {'info': 20, 'error': 1, 'total': 21},
            },
            {
              'id': 6, 'pkg': 'com.demo.one', 'pid': 4100, 'processName': 'com.demo.one',
              'startedAt': DateTime.now().millisecondsSinceEpoch - 120000,
              'endedAt': DateTime.now().millisecondsSinceEpoch - 90000,
              'endType': 'CRASH', 'endReason': 'signal 11', 'crashRecordId': 6,
              'active': false, 'scripts': ['ssl.js', 'bad.js'], 'counts': {'fatal': 1, 'total': 1},
            },
          ],
        };
      case 'logList':
        final sid = args?['sessionId'] is num ? (args!['sessionId'] as num).toInt() : 7;
        final script = '${args?['script'] ?? ''}';
        final level = '${args?['level'] ?? ''}';
        final now = DateTime.now().millisecondsSinceEpoch;
        final count = sid == 7 ? 32 : 2;
        final list = List.generate(count, (i) {
          final sc = script.isNotEmpty ? script : (i.isEven ? 'ssl.js' : 'bad.js');
          final lv = level.isNotEmpty ? level : (i == 1 ? 'error' : (i == 31 ? 'fatal' : 'info'));
          if (sid != 7 && i == 1) {
            // Keep the crash session narrow when a script filter is applied.
          }
          return {
            'id': 1000 + i, 'ts': now - (count - i) * 1000, 'pkg': 'com.demo.one',
            'sessionId': sid, 'pid': sid == 7 ? 4321 : 4100, 'script': sc, 'source': 'script',
            'level': lv, 'message': 'log line $i',
          };
        });
        return {'items': list, 'total': list.length, 'hasMore': false};
      default:
        return {'ok': true};
    }
  }
}

Widget _wrap(_WbBridge bridge, Widget child) => ProviderScope(
      overrides: [bridgeProvider.overrideWithValue(bridge)],
      child: MaterialApp(theme: buildAndHookTheme(Brightness.light), home: child),
    );

class _StubPage extends StatelessWidget {
  const _StubPage(this.label);
  final String label;

  @override
  Widget build(BuildContext context) => Scaffold(
        appBar: AppBar(title: Text(label)),
        body: Center(child: Text('stub $label')),
      );
}

Widget _wrapRouter(_WbBridge bridge, Widget home, {List<RouteBase> extraRoutes = const []}) {
  final router = GoRouter(routes: [
    GoRoute(path: '/', builder: (c, s) => home),
    ...extraRoutes,
  ]);
  return ProviderScope(
    overrides: [bridgeProvider.overrideWithValue(bridge)],
    child: MaterialApp.router(
      theme: buildAndHookTheme(Brightness.light),
      routerConfig: router,
    ),
  );
}

List<RouteBase> _stubRoutes() => [
      GoRoute(path: '/app/:pkg/script', builder: (c, s) => _StubPage('editor:${s.pathParameters['pkg']}:${s.uri.queryParameters['name'] ?? ''}')),
      GoRoute(path: '/app/:pkg', builder: (c, s) => _StubPage('detail:${s.pathParameters['pkg']}:${s.uri.queryParameters['tab'] ?? ''}:${s.uri.queryParameters['script'] ?? ''}:${s.uri.queryParameters['crashRecordId'] ?? ''}')),
    ];

void main() {
  testWidgets('RecordsPage defaults to audit types and shows summary, grouping and crash links', (tester) async {
    final bridge = _WbBridge();
    await tester.binding.setSurfaceSize(const Size(430, 1100));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    await tester.pumpWidget(_wrap(bridge, const RecordsPage()));
    await tester.pumpAndSettle();

    final q = bridge.lastArgs('recordList')!;
    expect(q['type'], 'CRASH,EXIT,ERROR');
    expect(q['limit'], 50);
    expect(find.text('全局审计'), findsOneWidget);
    expect(find.text('未读'), findsOneWidget);
    expect(find.text('Demo One'), findsWidgets);
    expect(find.text('目标进程崩溃：signal 11'), findsOneWidget);
    expect(find.text('查看会话日志'), findsNWidgets(2)); // only CRASH/EXIT cards deep-link to session logs
    expect(find.text('今天'), findsOneWidget);
    expect(find.text('昨天'), findsNothing);
    expect(find.text('已选'), findsNothing);
  });

  testWidgets('RecordsPage tap marks read and opens detail; long-press batch actions send ids', (tester) async {
    final bridge = _WbBridge();
    await tester.binding.setSurfaceSize(const Size(430, 1100));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    await tester.pumpWidget(_wrap(bridge, const RecordsPage()));
    await tester.pumpAndSettle();

    await tester.tap(find.text('目标进程崩溃：signal 11'));
    await tester.pumpAndSettle();
    expect(bridge.argsOf('recordSetState').any((a) => a?['id'] == 101 && a?['read'] == true), isTrue);
    expect(find.text('标为未读'), findsOneWidget);
    expect(find.textContaining('signal 11'), findsWidgets);
    // Close the detail sheet.
    await tester.tap(find.text('标为未读'));
    await tester.pumpAndSettle();

    await tester.longPress(find.text('目标进程崩溃：signal 11'));
    await tester.pump();
    expect(find.text('已选 1 条'), findsOneWidget);
    await tester.tap(find.text('会话结束：detached'));
    await tester.pump();
    expect(find.text('已选 2 条'), findsOneWidget);

    await tester.tap(find.byTooltip('标为已读'));
    await tester.pumpAndSettle();
    final batch = bridge.argsOf('recordSetState').lastWhere((a) => a?['ids'] is List);
    expect((batch?['ids'] as List).toSet(), {101, 100});
    expect(batch?['read'], true);

    await tester.longPress(find.text('目标进程崩溃：signal 11'));
    await tester.pump();
    await tester.tap(find.byTooltip('删除所选'));
    await tester.pumpAndSettle();
    expect(find.text('删除选中的 1 条记录？'), findsOneWidget);
    await tester.tap(find.text('确定'));
    await tester.pumpAndSettle();
    expect(bridge.argsOf('recordDelete').any((a) => a?['ids'] != null), isTrue);
  });

  testWidgets('RecordsPage advanced filters, share export and filtered clear pass the filter query', (tester) async {
    final bridge = _WbBridge();
    await tester.pumpWidget(_wrap(bridge, const RecordsPage()));
    await tester.pumpAndSettle();

    await tester.tap(find.byTooltip('高级筛选'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('全部应用').last);
    await tester.pumpAndSettle();
    await tester.tap(find.text('Demo One · com.demo.one').last);
    await tester.pumpAndSettle();
    await tester.tap(find.text('最近 24 小时'));
    await tester.pumpAndSettle();
    await tester.tap(find.widgetWithText(ChoiceChip, '未读'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('应用筛选'));
    await tester.pumpAndSettle();

    final q = bridge.lastArgs('recordList')!;
    expect(q['pkg'], 'com.demo.one');
    expect(q['read'], false);
    expect(q['since'], isA<int>());
    expect(q['since'] as int, greaterThan(DateTime.now().millisecondsSinceEpoch - 90000000));
    expect(q['type'], 'CRASH,EXIT,ERROR');

    await tester.tap(find.byTooltip('导出与清理'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('导出 JSON（当前筛选）…'));
    await tester.pumpAndSettle();
    final exp = bridge.lastArgs('recordExport')!;
    expect(exp['format'], 'json');
    expect(exp['share'], true);
    expect(exp['pkg'], 'com.demo.one');
    expect(exp['read'], false);
    expect(exp['since'], isA<int>());

    await tester.tap(find.byTooltip('导出与清理'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('清空当前筛选记录…'));
    await tester.pumpAndSettle();
    expect(find.text('清空当前筛选命中的 2 条记录？'), findsOneWidget);
    await tester.tap(find.text('确定'));
    await tester.pumpAndSettle();
    final del = bridge.lastArgs('recordDelete')!;
    expect(del['pkg'], 'com.demo.one');
    expect(del['read'], false);
    expect(del['type'], 'CRASH,EXIT,ERROR');
  });

  testWidgets('RecordsPage session-log deep link carries tab, script and crash record id', (tester) async {
    final bridge = _WbBridge();
    await tester.binding.setSurfaceSize(const Size(430, 1100));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    await tester.pumpWidget(_wrapRouter(bridge, const RecordsPage(), extraRoutes: _stubRoutes()));
    await tester.pumpAndSettle();

    await tester.tap(find.text('查看会话日志').first);
    await tester.pumpAndSettle();
    expect(find.text('detail:com.demo.one:logs::101'), findsOneWidget);
  });

  testWidgets('ScriptsPage renders one flat workbench, issue-first, filters and toggles inline', (tester) async {
    final bridge = _WbBridge();
    await tester.binding.setSurfaceSize(const Size(430, 1600));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    await tester.pumpWidget(_wrapRouter(bridge, const ScriptsPage(), extraRoutes: _stubRoutes()));
    await tester.pumpAndSettle();

    expect(bridge.calls.where((c) => c == 'scriptOverview').length, 1);
    expect(bridge.calls.contains('listScripts'), isFalse);
    expect(find.text('脚本工作台'), findsOneWidget);
    expect(find.text('全部 5'), findsOneWidget);
    expect(find.text('有问题 1'), findsOneWidget);
    expect(find.text('运行中 1'), findsOneWidget);
    expect(find.text('已停用 1'), findsOneWidget);
    expect(find.textContaining('最近错误：SyntaxError: boom'), findsOneWidget);
    expect(find.textContaining('最近日志 [info]：hook ready'), findsOneWidget);
    expect(find.text('PID 4321'), findsOneWidget);
    expect(find.textContaining('自动生成的脚本（1）'), findsOneWidget);
    expect(find.text('__generated__.js'), findsNothing);

    // Issue script is sorted above healthy running scripts.
    expect(tester.getTopLeft(find.text('bad.js')).dy, lessThan(tester.getTopLeft(find.text('ssl.js')).dy));

    // Issue filter narrows the list.
    await tester.tap(find.text('有问题 1'));
    await tester.pumpAndSettle();
    expect(find.text('bad.js'), findsOneWidget);
    expect(find.text('ssl.js'), findsNothing);
    await tester.tap(find.text('全部 5'));
    await tester.pumpAndSettle();

    // Inline switch is optimistic and calls scriptEnable.
    final sslCard = find.ancestor(of: find.text('ssl.js'), matching: find.byType(Card));
    await tester.tap(find.descendant(of: sslCard, matching: find.byType(Switch)));
    await tester.pumpAndSettle();
    final en = bridge.argsOf('scriptEnable').last;
    expect(en?['pkg'], 'com.demo.one');
    expect(en?['name'], 'ssl.js');
    expect(en?['enabled'], false);

    // Generated section expands on demand.
    await tester.tap(find.textContaining('自动生成的脚本（1）'));
    await tester.pumpAndSettle();
    expect(find.text('__generated__.js'), findsOneWidget);
  });

  testWidgets('ScriptsPage menus edit/reload/logs/copy/delete and generated view', (tester) async {
    final bridge = _WbBridge();
    await tester.binding.setSurfaceSize(const Size(430, 1600));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    await tester.pumpWidget(_wrapRouter(bridge, const ScriptsPage(), extraRoutes: _stubRoutes()));
    await tester.pumpAndSettle();

    final sslCard = find.ancestor(of: find.text('ssl.js'), matching: find.byType(Card));
    await tester.tap(find.descendant(of: sslCard, matching: find.byTooltip('脚本操作')));
    await tester.pumpAndSettle();
    expect(find.text('编辑'), findsOneWidget);
    expect(find.text('热重载'), findsOneWidget);
    expect(find.text('查看日志'), findsOneWidget);
    expect(find.text('复制代码'), findsOneWidget);
    expect(find.text('删除'), findsOneWidget);
    await tester.tap(find.text('查看日志'));
    await tester.pumpAndSettle();
    expect(find.text('detail:com.demo.one:logs:ssl.js:'), findsOneWidget);

    await tester.pageBack();
    await tester.pumpAndSettle();

    // Edit opens the editor for the same app and script.
    final sslCard2 = find.ancestor(of: find.text('ssl.js'), matching: find.byType(Card));
    await tester.tap(find.descendant(of: sslCard2, matching: find.byTooltip('脚本操作')));
    await tester.pumpAndSettle();
    await tester.tap(find.text('编辑'));
    await tester.pumpAndSettle();
    expect(find.text('editor:com.demo.one:ssl.js'), findsOneWidget);
    await tester.pageBack();
    await tester.pumpAndSettle();

    // Reload + copy + delete.
    final badCard = find.ancestor(of: find.text('bad.js'), matching: find.byType(Card));
    await tester.tap(find.descendant(of: badCard, matching: find.byTooltip('脚本操作')));
    await tester.pumpAndSettle();
    await tester.tap(find.text('热重载'));
    await tester.pumpAndSettle();
    expect(bridge.argsOf('scriptReload').last?['name'], 'bad.js');

    await tester.tap(find.descendant(of: badCard, matching: find.byTooltip('脚本操作')));
    await tester.pumpAndSettle();
    await tester.tap(find.text('复制代码'));
    await tester.pumpAndSettle();
    expect(bridge.argsOf('scriptGet').last?['name'], 'bad.js');

    await tester.tap(find.descendant(of: badCard, matching: find.byTooltip('脚本操作')));
    await tester.pumpAndSettle();
    await tester.tap(find.text('删除'));
    await tester.pumpAndSettle();
    expect(find.text('删除脚本 bad.js？'), findsOneWidget);
    await tester.tap(find.text('确定'));
    await tester.pumpAndSettle();
    expect(bridge.argsOf('scriptDelete').last?['name'], 'bad.js');
  });

  testWidgets('ScriptsPage new and import auto-select the currently injected app rather than recent', (tester) async {
    final bridge = _WbBridge();
    await tester.binding.setSurfaceSize(const Size(430, 1200));
    addTearDown(() => tester.binding.setSurfaceSize(null));

    const channel = MethodChannel('andhook/file_picker');
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'pickScripts') {
        return [
          {'name': 'imported.js', 'code': 'Java.perform(function () {});'},
        ];
      }
      return null;
    });
    addTearDown(() {
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.setMockMethodCallHandler(channel, null);
    });

    await tester.pumpWidget(_wrapRouter(bridge, const ScriptsPage(), extraRoutes: _stubRoutes()));
    await tester.pumpAndSettle();

    await tester.tap(find.text('新建脚本'));
    await tester.pumpAndSettle();
    expect(find.text('editor:com.demo.one:'), findsOneWidget);
    await tester.pageBack();
    await tester.pumpAndSettle();

    await tester.tap(find.byTooltip('导入 Frida 脚本'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('从文件导入'));
    await tester.pumpAndSettle();
    final imp = bridge.lastArgs('scriptImport')!;
    expect(imp['pkg'], 'com.demo.one');
    expect(imp['name'], 'imported.js');
    expect(imp['enabled'], true);
  });

  testWidgets('ScriptsPage falls back to the most recently updated app when nothing is injected', (tester) async {
    final bridge = _WbBridge()..demoRunning = false;
    await tester.binding.setSurfaceSize(const Size(430, 1200));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    await tester.pumpWidget(_wrapRouter(bridge, const ScriptsPage(), extraRoutes: _stubRoutes()));
    await tester.pumpAndSettle();

    await tester.tap(find.text('新建脚本'));
    await tester.pumpAndSettle();
    expect(find.text('editor:com.recent.app:'), findsOneWidget);
  });

  testWidgets('HomeShell shows unread audit and failed-script badges without eager list loads', (tester) async {
    final bridge = _WbBridge();
    await tester.pumpWidget(_wrap(bridge, const HomeShell(tab: 0)));
    await tester.pumpAndSettle();

    expect(bridge.calls.contains('recordList'), isFalse);
    expect(bridge.calls.contains('listScripts'), isFalse);
    expect(find.byKey(const Key('nav-records-badge')), findsOneWidget);
    expect(tester.widget<Badge>(find.byKey(const Key('nav-records-badge'))).label, isA<Text>());
    expect((tester.widget<Badge>(find.byKey(const Key('nav-records-badge'))).label as Text).data, '2');
    expect((tester.widget<Badge>(find.byKey(const Key('nav-scripts-badge'))).label as Text).data, '1');

    bridge.unreadAudit = 7;
    bridge.badFailed = false;
    bridge.emit({'type': 'scripts_changed', 'data': {'pkg': 'com.demo.one'}});
    await tester.pump(const Duration(milliseconds: 900));
    await tester.pumpAndSettle();
    expect((tester.widget<Badge>(find.byKey(const Key('nav-records-badge'))).label as Text).data, '7');
    expect(find.byKey(const Key('nav-scripts-badge')), findsNothing);
  });

  testWidgets('AppDetailPage deep-links to records and crash session logs with script filter', (tester) async {
    final bridge = _WbBridge();
    await tester.binding.setSurfaceSize(const Size(430, 900));
    addTearDown(() => tester.binding.setSurfaceSize(null));

    await tester.pumpWidget(_wrap(bridge, const AppDetailPage(pkg: 'com.demo.one', initialTab: 3)));
    await tester.pumpAndSettle();
    expect(bridge.calls.where((c) => c == 'recordList').length, 1);
    expect(bridge.calls.contains('logList'), isFalse);
    expect(find.textContaining('目标进程崩溃：signal 11'), findsOneWidget);

    final bridge2 = _WbBridge();
    await tester.pumpWidget(_wrap(
      bridge2,
      const AppDetailPage(
        key: ValueKey('detail-logs'),
        pkg: 'com.demo.one',
        initialTab: 4,
        initialLogScript: 'bad.js',
        initialCrashRecordId: 6,
      ),
    ));
    await tester.pumpAndSettle();
    expect(bridge2.calls.contains('logSessions'), isTrue);
    final lg = bridge2.lastArgs('logList')!;
    expect(lg['sessionId'], 6);
    expect(lg['script'], 'bad.js');
    expect(find.text('bad.js'), findsWidgets);
  });

  testWidgets('AppDetailPage collapses top header when the records list scrolls and expands on tap', (tester) async {
    final bridge = _WbBridge();
    final base = bridge.records.first;
    bridge.records = List.generate(28, (i) => {
          ...base,
          'id': 500 + i,
          'time': DateTime.now().millisecondsSinceEpoch - i * 60000,
          'result': 'crash #$i',
          'read': true,
        });
    await tester.binding.setSurfaceSize(const Size(430, 800));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    await tester.pumpWidget(_wrap(bridge, const AppDetailPage(pkg: 'com.demo.one', initialTab: 3)));
    await tester.pumpAndSettle();

    expect(find.text('展开'), findsNothing);
    await tester.drag(find.byType(ListView).last, const Offset(0, -260));
    await tester.pumpAndSettle();
    expect(find.text('展开'), findsOneWidget);
    await tester.tap(find.text('展开'));
    await tester.pumpAndSettle();
    expect(find.text('展开'), findsNothing);
  });

  testWidgets('AppDetailPage logs tab collapses header and log toolbar at two thresholds', (tester) async {
    final bridge = _WbBridge();
    await tester.binding.setSurfaceSize(const Size(430, 800));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    await tester.pumpWidget(_wrap(bridge, const AppDetailPage(pkg: 'com.demo.one', initialTab: 4)));
    await tester.pumpAndSettle();

    expect(find.byTooltip('展开日志工具条'), findsNothing);
    final logList = find.byWidgetPredicate((w) => w is ListView && w.scrollDirection == Axis.vertical);
    expect(logList, findsOneWidget);
    await tester.drag(logList, const Offset(0, -320));
    await tester.pumpAndSettle();
    expect(find.byTooltip('展开日志工具条'), findsOneWidget);
    expect(find.text('展开'), findsOneWidget);
    await tester.tap(find.byTooltip('展开日志工具条'));
    await tester.pumpAndSettle();
    expect(find.byTooltip('展开日志工具条'), findsNothing);
  });
}
