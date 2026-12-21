import 'package:andhook/core/models/models.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  group('Settings', () {
    test('defaults match DESIGN §4.4 and MCP defaults', () {
      final s = Settings.defaults();
      expect(s.injectMode, 'external');
      expect(s.host, '127.0.0.1');
      expect(s.port, 8848);
      expect(s.embeddedPort, 27042);
      expect(s.autostart, isFalse);
      expect(s.autoAttach, isTrue);
      expect(s.autoRelaunch, isFalse);
      expect(s.spawnRelaunch, isFalse);
      expect(s.autoAttachSubprocess, isFalse);
      expect(s.autoDexDumpDefault, isFalse);
      expect(s.prelude, isTrue);
      expect(s.notifyOnInjectSuccess, isTrue);
      expect(s.backGuard, isTrue);
      expect(s.maxRecordsMb, 20);
      expect(s.recordStack, isFalse);
      expect(s.recordBase64, isFalse);
      expect(s.recordHex, isFalse);
      expect(s.mcpEnabled, isFalse);
      expect(s.mcpPort, 18082);
      expect(s.mcpLan, isFalse);
      expect(s.mcpToken, '');
      expect(s.theme, 'system');
      expect(s.locale, 'zh');
    });

    test('round-trips unknown fields and tolerates missing keys', () {
      final s = Settings.fromJson({
        'injectMode': 'embedded',
        'port': 9999,
        'mcpToken': 'a' * 48,
        'futureField': 123,
      });
      expect(s.injectMode, 'embedded');
      expect(s.port, 9999);
      expect(s.embeddedPort, 27042);
      final json = s.toJson();
      expect(json['futureField'], 123);
      expect(json['mcpToken'], 'a' * 48);
      final again = Settings.fromJson(json);
      expect(again.toJson(), json);
    });

    test('validates injectMode and theme', () {
      final s = Settings.fromJson({'injectMode': 'bogus', 'theme': 'neon'});
      expect(s.injectMode, 'external');
      expect(s.theme, 'system');
    });

    test('copyWith replaces only provided fields', () {
      final s = Settings.defaults();
      final t = s.copyWith(port: 1234, mcpEnabled: false, notifyOnInjectSuccess: false, backGuard: false, spawnRelaunch: true, autoDexDumpDefault: true);
      expect(t.port, 1234);
      expect(t.mcpEnabled, isFalse);
      expect(t.notifyOnInjectSuccess, isFalse);
      expect(t.backGuard, isFalse);
      expect(t.spawnRelaunch, isTrue);
      expect(t.host, s.host);
      expect(t.mcpPort, s.mcpPort);
      expect(Settings.fromJson(t.toJson()).notifyOnInjectSuccess, isFalse);
      expect(Settings.fromJson(t.toJson()).backGuard, isFalse);
      expect(Settings.fromJson(t.toJson()).spawnRelaunch, isTrue);
      expect(Settings.fromJson({}).spawnRelaunch, isFalse);
      expect(t.autoDexDumpDefault, isTrue);
      expect(Settings.fromJson(t.toJson()).autoDexDumpDefault, isTrue);
      expect(Settings.fromJson({}).autoDexDumpDefault, isFalse);
    });
  });

  group('HookConfig', () {
    test('defaults enable=true and carries all 12 SimpleHook fields', () {
      final h = HookConfig.fromJson({});
      expect(h.id, isNotEmpty);
      expect(h.enable, isTrue);
      expect(h.mode, 0);
      expect(h.hookPoint, 'before');
      expect(h.desc, '');
      final json = h.toJson();
      for (final k in [
        'id', 'mode', 'className', 'methodName', 'params', 'fieldName',
        'fieldClassName', 'resultValues', 'hookPoint', 'returnClassName',
        'fieldType', 'desc', 'enable',
      ]) {
        expect(json.containsKey(k), isTrue, reason: 'missing $k');
      }
    });

    test('round-trips every field', () {
      final h = HookConfig(
        id: 'h1',
        mode: 10,
        className: 'com.example.Account',
        methodName: '<init>',
        params: 'java.lang.String,int',
        fieldName: 'f',
        fieldClassName: 'com.example.Outer\$Inner',
        resultValues: '{"a":1}',
        hookPoint: 'after',
        returnClassName: 'com.example.User',
        fieldType: 'java.lang.String',
        desc: 'demo',
        enable: false,
      );
      expect(HookConfig.fromJson(h.toJson()).toJson(), h.toJson());
      expect(h.withEnable(true).enable, isTrue);
      expect(h.withEnable(true).id, 'h1');
    });

    test('mode names cover all 11 modes', () {
      expect(HookMode.nameOf(0), 'Hook 返回值');
      expect(HookMode.nameOf(10), '返回值+');
      expect(HookMode.nameOf(99), contains('未知'));
    });
  });

  group('ExtensionConfig', () {
    test('defaults are populated and round-trip', () {
      final e = ExtensionConfig.defaults();
      expect(e.raw['all'], isFalse);
      expect(e.raw['recordSettings'], isA<Map>());
      expect((e.raw['recordSettings'] as Map)['enable'], isFalse);
      expect(e.raw['blockDialog'], isA<Map>());
      expect(e.raw['guiseSign'], isA<Map>());
      expect(e.raw['filterClipboard'], isA<Map>());
      expect(e.raw['exitConfig'], isA<Map>());
      expect(e.raw['fileMonitor'], isA<Map>());
      expect(ExtensionConfig.fromJson(e.toJson()).toJson(), e.toJson());
    });

    test('patch is a deep merge', () {
      final e = ExtensionConfig.defaults().patch({
        'all': true,
        'blockDialog': {'enable': true, 'keywords': ['x']},
      });
      expect(e.raw['all'], isTrue);
      expect((e.raw['blockDialog'] as Map)['enable'], isTrue);
      expect((e.raw['blockDialog'] as Map)['keywords'], ['x']);
      expect((e.raw['blockDialog'] as Map).containsKey('ids'), isTrue);
      expect((e.raw['recordSettings'] as Map)['maxRecordMb'], 100);
    });
  });

  group('AppConfig', () {
    test('round-trips', () {
      final a = AppConfig(
        pkg: 'com.demo',
        appName: 'Demo',
        enabled: true,
        autoAttach: false,
        hooks: [HookConfig(id: 'x', mode: 2, className: 'a.B', methodName: 'm')],
        extensions: ExtensionConfig.defaults(),
        createdAt: 1,
        updatedAt: 2,
      );
      final again = AppConfig.fromJson(a.toJson());
      expect(again.pkg, 'com.demo');
      expect(again.hooks.single.id, 'x');
      expect(again.extensions.raw['all'], isFalse);
      expect(again.autoAttach, isFalse);
      expect(again.injectDelaySec, 0);
      expect(again.processFilter, '');
      expect(again.autoDexDump, isFalse);
      expect(again.toJson()['autoDexDump'], isFalse);
    });

    test('inject timing fields round-trip and clamp delay', () {
      final a = AppConfig.fromJson({
        'pkg': 'com.demo',
        'injectDelaySec': 999,
        'processFilter': 'com.demo:push,com.demo:*',
      });
      expect(a.injectDelaySec, 300);
      expect(a.processFilter, 'com.demo:push,com.demo:*');
      final json = a.toJson();
      expect(json['injectDelaySec'], 300);
      expect(json['processFilter'], 'com.demo:push,com.demo:*');
      final b = a.copyWith(injectDelaySec: 5, processFilter: '抖音');
      expect(b.injectDelaySec, 5);
      expect(b.processFilter, '抖音');
      expect(a.injectDelaySec, 300);
      final negative = AppConfig.fromJson({'pkg': 'p', 'injectDelaySec': -3});
      expect(negative.injectDelaySec, 0);
    });

    test('autoDexDump defaults off and round-trips', () {
      final a = AppConfig.empty('com.demo', 'Demo');
      expect(a.autoDexDump, isFalse);
      expect(a.toJson()['autoDexDump'], isFalse);
      final on = a.copyWith(autoDexDump: true);
      expect(on.autoDexDump, isTrue);
      expect(AppConfig.fromJson(on.toJson()).autoDexDump, isTrue);
      expect(AppConfig.fromJson({'pkg': 'p', 'autoDexDump': true}).autoDexDump, isTrue);
    });
  });

  group('Record / Script / status', () {
    test('Record parses fields and tolerates nulls', () {
      final r = Record.fromJson({
        'id': 7, 'pkg': 'p', 'pid': 3, 'time': 1000, 'type': 'HOOK_RESULT',
        'subType': '', 'className': 'a.B', 'methodName': 'm',
        'params': '[1]', 'result': 'true', 'marked': true, 'read': false,
      });
      expect(r.id, 7);
      expect(r.marked, isTrue);
      expect(r.fieldName, '');
      expect(r.script, '');
    });

    test('Script and status parse', () {
      final s = Script.fromJson({'name': 'a.js', 'enabled': true, 'size': 12,
        'updatedAt': 5, 'loaded': true, 'lastError': ''});
      expect(s.name, 'a.js');
      expect(s.loaded, isTrue);
      expect(s.status, 'loaded');
      expect(s.loadedPids, isEmpty);
      expect(s.logCount, 0);
      expect(s.hasError, isFalse);
      final s2 = Script.fromJson({
        'name': 'b.js', 'enabled': true, 'loaded': false, 'status': 'failed',
        'lastError': 'SyntaxError: unexpected token', 'lastErrorAt': 1234,
        'loadedPids': [101, 102], 'logCount': 7, 'recordCount': 2,
        'lastLogLevel': 'info', 'lastLogMessage': 'ready', 'lastLogAt': 99,
      });
      expect(s2.hasError, isTrue);
      expect(s2.status, 'failed');
      expect(s2.loadedPids, [101, 102]);
      expect(s2.logCount, 7);
      expect(s2.recordCount, 2);
      expect(s2.lastErrorAt, 1234);
      expect(s2.lastLogMessage, 'ready');
      final st = EngineStatus.fromJson({
        'injectMode': 'external',
        'root': {'active': true, 'suPresent': true, 'manager': 'Magisk', 'reason': '已获得 root 授权', 'checkedAt': 123},
        'server': {'connected': true, 'version': '17.32.1'},
        'apps': [{'pkg': 'p', 'pid': 9, 'injected': true}],
      });
      expect(st.server.connected, isTrue);
      expect(st.server.host, '127.0.0.1');
      expect(st.root.active, isTrue);
      expect(st.root.manager, 'Magisk');
      expect(st.root.suPresent, isTrue);
      expect(st.apps.single.pid, 9);
      expect(st.embedded.running, isFalse);
      final app = InstalledApp.fromJson({'pkg': 'p', 'label': 'P', 'icon': 'AAAA', 'lastError': 'boom'});
      expect(app.icon, 'AAAA');
      expect(app.lastError, 'boom');
      final st2 = EngineStatus.fromJson({});
      expect(st2.root.active, isFalse);
      expect(st2.root.reason, '');
    });
  });
}