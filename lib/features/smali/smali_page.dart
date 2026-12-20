import 'dart:convert';

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:material_ui/material_ui.dart';

import '../../core/bridge/core_bridge.dart';
import '../../core/models/models.dart';
import '../../core/state/providers.dart';
import '../../core/widgets/common.dart';

class SmaliPage extends ConsumerStatefulWidget {
  const SmaliPage({super.key});

  @override
  ConsumerState<SmaliPage> createState() => _SmaliPageState();
}

class _SmaliPageState extends ConsumerState<SmaliPage> {
  final _ctrl = TextEditingController();
  Map<String, dynamic>? _hook;
  String? _error;
  bool _busy = false;

  @override
  void dispose() {
    _ctrl.dispose();
    super.dispose();
  }

  Future<void> _parse() async {
    setState(() {
      _busy = true;
      _error = null;
      _hook = null;
    });
    try {
      final r = asMap(await ref.read(bridgeProvider).invoke('smaliParse', {'text': _ctrl.text}));
      if (!mounted) return;
      setState(() {
        _hook = asMap(r['hook']);
        _busy = false;
      });
    } catch (e) {
      if (!mounted) return;
      setState(() {
        _busy = false;
        _error = '$e';
      });
    }
  }

  Future<void> _createHook() async {
    final hook = _hook;
    if (hook == null) return;
    try {
      final raw = await ref.read(bridgeProvider).invoke('appList', {'includeSystem': false, 'limit': 500});
      final apps = asMapList(asMap(raw)['apps']).map(InstalledApp.fromJson).toList();
      if (!mounted) return;
      final pkg = await showModalBottomSheet<String>(
        context: context,
        showDragHandle: true,
        isScrollControlled: true,
        builder: (ctx) => DraggableScrollableSheet(
          expand: false,
          initialChildSize: 0.6,
          builder: (c2, controller) => ListView(
            controller: controller,
            children: [
              const ListTile(title: Text('选择要写入 Hook 配置的应用', style: TextStyle(fontWeight: FontWeight.w600))),
              ...apps.map((a) => ListTile(
                    leading: CircleAvatar(child: Text((a.label.isNotEmpty ? a.label : a.pkg).substring(0, 1).toUpperCase())),
                    title: Text(a.label.isNotEmpty ? a.label : a.pkg),
                    subtitle: Text(a.pkg),
                    trailing: a.enabled ? const Icon(Icons.check_circle, size: 18) : null,
                    onTap: () => Navigator.pop(ctx, a.pkg),
                  )),
            ],
          ),
        ),
      );
      if (pkg == null || !mounted) return;
      final q = <String, String>{
        'className': '${hook['className'] ?? ''}',
        'methodName': '${hook['methodName'] ?? ''}',
        'params': '${hook['params'] ?? ''}',
        'mode': '${hook['mode'] ?? 0}',
        'fieldName': '${hook['fieldName'] ?? ''}',
        'fieldType': '${hook['fieldType'] ?? ''}',
      };
      final uri = Uri(path: '/app/${Uri.encodeComponent(pkg)}/hook', queryParameters: q);
      context.push(uri.toString());
    } catch (e) {
      if (mounted) showSnack(context, '$e');
    }
  }

  @override
  Widget build(BuildContext context) {
    final s = ref.watch(stringsProvider);
    final scheme = Theme.of(context).colorScheme;
    final hook = _hook;
    return Scaffold(
      appBar: AppBar(title: Text(s.smaliToConfig)),
      body: ListView(
        padding: const EdgeInsets.fromLTRB(12, 8, 12, 32),
        children: [
          Text(
            '粘贴 smali 方法/字段引用或 invoke 指令，自动解析出类名、方法名、参数与字段，可直接保存为 HookConfig。',
            style: TextStyle(fontSize: 12, color: scheme.outline),
          ),
          const SizedBox(height: 8),
          TextField(
            controller: _ctrl,
            minLines: 4,
            maxLines: 8,
            style: const TextStyle(fontFamily: 'monospace', fontSize: 12),
            decoration: const InputDecoration(
              border: OutlineInputBorder(),
              hintText: 'invoke-virtual {v0, v1}, Lcom/demo/A;->check(Ljava/lang/String;I)Z\nLcom/demo/A;->count:I',
            ),
          ),
          const SizedBox(height: 8),
          Row(children: [
            FilledButton.icon(icon: const Icon(Icons.play_arrow), label: const Text('解析'), onPressed: _busy ? null : _parse),
            const SizedBox(width: 8),
            OutlinedButton.icon(
              icon: const Icon(Icons.clear),
              label: const Text('清空'),
              onPressed: () => setState(() {
                _ctrl.clear();
                _hook = null;
                _error = null;
              }),
            ),
          ]),
          if (_error != null) Padding(padding: const EdgeInsets.only(top: 10), child: Text(_error!, style: TextStyle(color: scheme.error, fontSize: 12))),
          if (hook != null) ...[
            const SizedBox(height: 12),
            SectionCard(
              title: '解析结果',
              child: Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
                MonoBlock(const JsonEncoder.withIndent('  ').convert(hook)),
                const SizedBox(height: 8),
                Wrap(spacing: 8, runSpacing: 6, children: [
                  Pill(label: HookMode.nameOf(hook['mode'] is int ? hook['mode'] as int : 0), color: scheme.primary),
                  Pill(label: '${hook['className']}', color: scheme.secondary),
                  if ('${hook['methodName'] ?? ''}'.isNotEmpty) Pill(label: '${hook['methodName']}(${hook['params'] ?? ''})', color: scheme.tertiary),
                  if ('${hook['fieldName'] ?? ''}'.isNotEmpty) Pill(label: '${hook['fieldName']}: ${hook['fieldType'] ?? ''}', color: scheme.tertiary),
                ]),
                const SizedBox(height: 10),
                Row(children: [
                  Expanded(
                    child: OutlinedButton.icon(
                      icon: const Icon(Icons.copy, size: 18),
                      label: const Text('复制 JSON'),
                      onPressed: () => copyToClipboard(context, const JsonEncoder.withIndent('  ').convert(hook)),
                    ),
                  ),
                  const SizedBox(width: 8),
                  Expanded(
                    child: FilledButton.icon(
                      icon: const Icon(Icons.add, size: 18),
                      label: const Text('创建 Hook'),
                      onPressed: _createHook,
                    ),
                  ),
                ]),
              ]),
            ),
          ],
        ],
      ),
    );
  }
}
