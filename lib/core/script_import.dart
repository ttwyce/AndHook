import 'package:flutter/services.dart';
import 'package:material_ui/material_ui.dart';

import 'bridge/core_bridge.dart';
import 'widgets/common.dart';

/// A script file returned by the Android document picker.
class ImportedScript {
  const ImportedScript(this.name, this.code);
  final String name;
  final String code;
}

class ScriptPickResult {
  const ScriptPickResult(this.scripts, this.errors);
  final List<ImportedScript> scripts;
  final List<String> errors;
}

class ScriptFilePicker {
  static const MethodChannel _channel = MethodChannel('andhook/file_picker');

  static Future<ScriptPickResult> pick() async {
    final raw = await _channel.invokeMethod<List<dynamic>>('pickScripts');
    final scripts = <ImportedScript>[];
    final errors = <String>[];
    for (final item in raw ?? const <dynamic>[]) {
      if (item is! Map) continue;
      final name = '${item['name'] ?? 'imported.js'}';
      final error = item['error'];
      if (error is String && error.isNotEmpty) {
        errors.add('$name：$error');
        continue;
      }
      final code = item['code'];
      if (code is String && code.isNotEmpty) {
        scripts.add(ImportedScript(name, code));
      }
    }
    return ScriptPickResult(scripts, errors);
  }
}

/// Mirrors Kotlin `ScriptNames.normalize` so previews/conflict checks use the
/// exact same safe file name the backend will store.
String normalizeScriptName(String raw) {
  var n = raw.trim().replaceAll('\\', '/').split('/').last;
  n = n.replaceAll(RegExp(r'[^A-Za-z0-9._-]'), '_');
  n = n.replaceAll(RegExp(r'^[._]+|[._]+$'), '');
  if (n.isEmpty) n = 'script';
  if (!n.endsWith('.js')) n = '$n.js';
  if (n.length > 64) n = '${n.substring(0, 61)}.js';
  if (!RegExp(r'^[A-Za-z0-9_][A-Za-z0-9._-]{0,58}\.js$').hasMatch(n) ||
      n == '__generated__.js') {
    n = 'script.js';
  }
  return n;
}

/// Picks a non-conflicting script file name (`foo.js` -> `foo_2.js`).
String uniqueScriptName(String raw, Set<String> used) {
  var name = normalizeScriptName(raw);
  if (name == '__generated__.js') name = 'script.js';
  if (!used.contains(name)) return name;
  final base = name.substring(0, name.length - 3);
  for (var i = 2; i < 10000; i++) {
    final suffix = '_$i';
    var stem = base;
    if (stem.length + suffix.length > 59) {
      stem = stem.substring(0, 59 - suffix.length);
    }
    final candidate = '$stem$suffix.js';
    if (!used.contains(candidate)) return candidate;
  }
  return 'script_${DateTime.now().millisecondsSinceEpoch}.js';
}

String _timestampName() {
  final now = DateTime.now();
  String two(int v) => v.toString().padLeft(2, '0');
  return 'imported_${two(now.month)}${two(now.day)}_${two(now.hour)}${two(now.minute)}${two(now.second)}.js';
}

Future<String?> _askImportName(BuildContext context, String initial) async {
  return showDialog<String>(
    context: context,
    builder: (ctx) => _ImportNameDialog(initial: initial),
  );
}

class _ImportNameDialog extends StatefulWidget {
  const _ImportNameDialog({required this.initial});
  final String initial;

  @override
  State<_ImportNameDialog> createState() => _ImportNameDialogState();
}

class _ImportNameDialogState extends State<_ImportNameDialog> {
  late final TextEditingController _ctrl = TextEditingController(text: widget.initial);
  String? _error;

  @override
  void dispose() {
    _ctrl.dispose();
    super.dispose();
  }

  void _submit() {
    final name = _ctrl.text.trim();
    if (name.isEmpty) {
      setState(() => _error = '请输入文件名');
      return;
    }
    Navigator.pop(context, name);
  }

  @override
  Widget build(BuildContext context) {
    return AlertDialog(
      title: const Text('脚本文件名'),
      content: TextField(
        controller: _ctrl,
        autofocus: true,
        onChanged: (_) {
          if (_error != null) setState(() => _error = null);
        },
        decoration: InputDecoration(hintText: 'my_hook.js', errorText: _error),
      ),
      actions: [
        TextButton(onPressed: () => Navigator.pop(context), child: const Text('取消')),
        FilledButton(onPressed: _submit, child: const Text('导入')),
      ],
    );
  }
}

/// Bottom sheet offering "import from file" (Android document picker, multi-select)
/// and "import from clipboard", then saves scripts into [pkg] as enabled.
Future<int> showImportScriptSheet({
  required BuildContext context,
  required CoreBridge bridge,
  required String pkg,
  required List<String> existingNames,
  required Future<void> Function() onImported,
}) async {
  final source = await showModalBottomSheet<String>(
    context: context,
    showDragHandle: true,
    builder: (ctx) => SafeArea(
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          const ListTile(
            title: Text('导入 Frida 脚本', style: TextStyle(fontWeight: FontWeight.w600)),
            subtitle: Text('导入后自动启用，目标已注入时会热重载'),
          ),
          ListTile(
            leading: const Icon(Icons.file_open_outlined),
            title: const Text('从文件导入'),
            subtitle: const Text('支持 .js / .txt，可一次选择多个文件'),
            onTap: () => Navigator.pop(ctx, 'file'),
          ),
          ListTile(
            leading: const Icon(Icons.content_paste_outlined),
            title: const Text('从剪贴板导入'),
            subtitle: const Text('读取剪贴板中的 Frida JS 代码'),
            onTap: () => Navigator.pop(ctx, 'clipboard'),
          ),
          const SizedBox(height: 8),
        ],
      ),
    ),
  );
  if (source == null || !context.mounted) return 0;

  final used = existingNames.toSet();
  var imported = 0;
  final errors = <String>[];

  if (source == 'file') {
    ScriptPickResult picked;
    try {
      picked = await ScriptFilePicker.pick();
    } on MissingPluginException {
      if (context.mounted) showSnack(context, '当前环境不支持文件选择');
      return 0;
    } catch (e) {
      if (context.mounted) showSnack(context, '选择文件失败：$e');
      return 0;
    }
    errors.addAll(picked.errors);
    for (final file in picked.scripts) {
      if (used.length > 500) break;
      final name = uniqueScriptName(file.name, used);
      try {
        await bridge.invoke('scriptImport', {
          'pkg': pkg,
          'name': name,
          'code': file.code,
          'enabled': true,
        });
        used.add(name);
        imported++;
      } catch (e) {
        errors.add('${file.name}：$e');
      }
    }
  } else if (source == 'clipboard') {
    String? text;
    try {
      final data = await Clipboard.getData(Clipboard.kTextPlain);
      text = data?.text;
    } catch (e) {
      if (context.mounted) showSnack(context, '读取剪贴板失败：$e');
      return 0;
    }
    if (text == null || text.trim().isEmpty) {
      if (context.mounted) showSnack(context, '剪贴板里没有可导入的脚本代码');
      return 0;
    }
    if (!context.mounted) return 0;
    final rawName = await _askImportName(context, _timestampName());
    if (rawName == null || !context.mounted) return 0;
    final name = uniqueScriptName(rawName, used);
    try {
      await bridge.invoke('scriptImport', {
        'pkg': pkg,
        'name': name,
        'code': text,
        'enabled': true,
      });
      imported = 1;
      used.add(name);
    } catch (e) {
      errors.add('$e');
    }
  }

  if (imported > 0) {
    await onImported();
    if (context.mounted) {
      showSnack(
        context,
        errors.isEmpty
            ? '已导入 $imported 个脚本并启用'
            : '已导入 $imported 个脚本，${errors.length} 个失败',
      );
    }
  } else if (errors.isNotEmpty && context.mounted) {
    showSnack(context, '导入失败：${errors.first}');
  }
  return imported;
}
