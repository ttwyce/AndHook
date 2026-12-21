import 'package:andhook/core/script_import.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('script import helpers', () {
    test('normalizes names like Kotlin ScriptNames.normalize', () {
      expect(normalizeScriptName('my script'), 'my_script.js');
      expect(normalizeScriptName('a/b/ssl-pinning.js'), 'ssl-pinning.js');
      expect(normalizeScriptName('hook.JS'), 'hook.JS.js');
      expect(normalizeScriptName('  .hidden  '), 'hidden.js');
      expect(normalizeScriptName(''), 'script.js');
      expect(normalizeScriptName(r'C:\scripts\crypto.js'), 'crypto.js');
      final long = normalizeScriptName('${'a' * 80}.js');
      expect(long.length, lessThanOrEqualTo(64));
      expect(long.endsWith('.js'), isTrue);
      expect(normalizeScriptName('__generated__.js'), isNot('__generated__.js'));
    });

    test('deduplicates imported file names instead of overwriting', () {
      final used = <String>{'ssl.js', 'ssl_2.js'};
      expect(uniqueScriptName('ssl.js', used), 'ssl_3.js');
      expect(uniqueScriptName('new.js', used), 'new.js');
      final long = uniqueScriptName('${'x' * 59}.js', {'${'x' * 59}.js'});
      expect(long.length, lessThanOrEqualTo(62));
      expect(long.endsWith('_2.js'), isTrue);
    });

    test('parses picker results and collects per-file errors', () async {
      const channel = MethodChannel('andhook/file_picker');
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(channel, (call) async {
        expect(call.method, 'pickScripts');
        return [
          {'name': 'ssl.js', 'code': 'console.log("ok")'},
          {'name': 'binary.bin', 'error': '不是文本文件'},
          {'name': 'empty.js', 'error': '文件内容为空'},
        ];
      });
      final result = await ScriptFilePicker.pick();
      expect(result.scripts.length, 1);
      expect(result.scripts.single.name, 'ssl.js');
      expect(result.scripts.single.code, contains('console.log'));
      expect(result.errors.length, 2);
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(channel, null);
    });
  });
}
