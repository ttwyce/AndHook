import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:material_ui/material_ui.dart';

import '../../core/bridge/core_bridge.dart';
import '../../core/state/providers.dart';
import '../../core/widgets/common.dart';

class ScriptEditPage extends ConsumerStatefulWidget {
  const ScriptEditPage({super.key, required this.pkg, this.name});
  final String pkg;
  final String? name;

  @override
  ConsumerState<ScriptEditPage> createState() => _ScriptEditPageState();
}

class _ScriptEditPageState extends ConsumerState<ScriptEditPage> {
  final _name = TextEditingController();
  final _code = TextEditingController();
  bool _enabled = true;
  bool _loading = false;
  bool _saving = false;
  bool _dirty = false;
  bool _generated = false;
  String _originalName = '';

  bool get _isEdit => _originalName.isNotEmpty;

  @override
  void initState() {
    super.initState();
    _code.addListener(() {
      if (!_dirty) setState(() => _dirty = true);
    });
    if (widget.name != null && widget.name!.isNotEmpty) {
      _originalName = widget.name!;
      _name.text = widget.name!;
      _loading = true;
      _load();
    }
  }

  Future<void> _load() async {
    try {
      final r = asMap(await ref.read(bridgeProvider).invoke('scriptGet', {'pkg': widget.pkg, 'name': _originalName}));
      if (!mounted) return;
      setState(() {
        _code.text = '${r['code'] ?? ''}';
        _enabled = r['enabled'] != false;
        _generated = r['generated'] == true;
        _loading = false;
        _dirty = false;
      });
    } catch (e) {
      if (!mounted) return;
      setState(() => _loading = false);
      showSnack(context, '$e');
    }
  }

  @override
  void dispose() {
    _name.dispose();
    _code.dispose();
    super.dispose();
  }

  Future<void> _pickTemplate() async {
    try {
      final r = await ref.read(bridgeProvider).invoke('scriptTemplates', {});
      final templates = asMapList(asMap(r)['templates']);
      if (!mounted) return;
      final picked = await showModalBottomSheet<Map<String, dynamic>>(
        context: context,
        showDragHandle: true,
        builder: (ctx) => ListView(
          shrinkWrap: true,
          children: [
            const ListTile(title: Text('选择模板', style: TextStyle(fontWeight: FontWeight.w600))),
            ...templates.map((t) => ListTile(
                  leading: const Icon(Icons.description_outlined),
                  title: Text('${t['title'] ?? t['id']}'),
                  subtitle: Text('${t['description'] ?? ''}'),
                  onTap: () => Navigator.pop(ctx, t),
                )),
          ],
        ),
      );
      if (picked == null || !mounted) return;
      if (_code.text.trim().isNotEmpty) {
        final ok = await confirmDialog(context, '替换当前代码？', message: '当前编辑内容将被模板覆盖');
        if (!ok) return;
      }
      setState(() {
        _code.text = '${picked['code'] ?? ''}';
        if (!_isEdit && _name.text.trim().isEmpty) _name.text = '${picked['id']}.js';
        _dirty = true;
      });
    } catch (e) {
      if (mounted) showSnack(context, '$e');
    }
  }

  Future<void> _save() async {
    var name = _name.text.trim();
    if (name.isEmpty) {
      showSnack(context, '请输入脚本文件名');
      return;
    }
    if (!name.endsWith('.js')) name = '$name.js';
    if (name.contains('/') || name.contains('\\')) {
      showSnack(context, '文件名不能包含路径分隔符');
      return;
    }
    if (_generated) {
      showSnack(context, '生成脚本为只读，请修改 Hook 配置或扩展开关');
      return;
    }
    setState(() => _saving = true);
    try {
      await ref.read(bridgeProvider).invoke('scriptImport', {
        'pkg': widget.pkg,
        'name': name,
        'code': _code.text,
        'enabled': _enabled,
      });
      if (!mounted) return;
      setState(() {
        _dirty = false;
        _originalName = name;
      });
      showSnack(context, '已保存并热重载（若目标已注入）');
      context.pop();
    } catch (e) {
      if (mounted) showSnack(context, '$e');
    } finally {
      if (mounted) setState(() => _saving = false);
    }
  }

  Future<void> _delete() async {
    final ok = await confirmDialog(context, '删除脚本 $_originalName？', destructive: true);
    if (!ok) return;
    try {
      await ref.read(bridgeProvider).invoke('scriptDelete', {'pkg': widget.pkg, 'name': _originalName});
      if (mounted) context.pop();
    } catch (e) {
      if (mounted) showSnack(context, '$e');
    }
  }

  @override
  Widget build(BuildContext context) {
    final s = ref.watch(stringsProvider);
    final scheme = Theme.of(context).colorScheme;
    return PopScope(
      canPop: !_dirty,
      onPopInvokedWithResult: (didPop, _) async {
        if (didPop) return;
        final nav = Navigator.of(context);
        final leave = await confirmDialog(context, '放弃未保存的修改？');
        if (leave && mounted) nav.pop();
      },
      child: Scaffold(
        appBar: AppBar(
          title: Text(_isEdit ? _originalName : s.newScript),
          actions: [
            if (_isEdit && !_generated)
              IconButton(icon: const Icon(Icons.delete_outline), tooltip: s.delete, onPressed: _delete),
            IconButton(
              icon: _saving
                  ? const SizedBox(width: 18, height: 18, child: CircularProgressIndicator(strokeWidth: 2))
                  : const Icon(Icons.save_outlined),
              tooltip: s.saveAndApply,
              onPressed: _saving || _generated ? null : _save,
            ),
          ],
        ),
        body: _loading
            ? const Center(child: CircularProgressIndicator())
            : Padding(
                padding: const EdgeInsets.fromLTRB(12, 8, 12, 12),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.stretch,
                  children: [
                    TextField(
                      controller: _name,
                      readOnly: _isEdit,
                      style: const TextStyle(fontSize: 13),
                      decoration: const InputDecoration(
                        labelText: '脚本文件名（.js）',
                        isDense: true,
                        border: OutlineInputBorder(),
                      ),
                    ),
                    Row(children: [
                      Expanded(
                        child: SwitchListTile(
                          dense: true,
                          contentPadding: EdgeInsets.zero,
                          title: const Text('启用（注入时自动加载）', style: TextStyle(fontSize: 13)),
                          value: _enabled,
                          onChanged: _generated ? null : (v) => setState(() => _enabled = v),
                        ),
                      ),
                      OutlinedButton.icon(
                        icon: const Icon(Icons.auto_fix_high, size: 18),
                        label: Text(s.templates),
                        onPressed: _pickTemplate,
                      ),
                    ]),
                    if (_generated)
                      Padding(
                        padding: const EdgeInsets.only(bottom: 6),
                        child: Text(
                          '这是由 Hook 配置与扩展开关自动生成的脚本（只读）。在“Hook / 扩展”Tab 修改即可。',
                          style: TextStyle(fontSize: 12, color: scheme.tertiary),
                        ),
                      ),
                    Expanded(
                      child: TextField(
                        controller: _code,
                        readOnly: _generated,
                        expands: true,
                        maxLines: null,
                        minLines: null,
                        textAlignVertical: TextAlignVertical.top,
                        style: const TextStyle(fontFamily: 'monospace', fontSize: 12, height: 1.4),
                        decoration: InputDecoration(
                          labelText: s.scriptCode,
                          alignLabelWithHint: true,
                          border: const OutlineInputBorder(),
                          fillColor: scheme.surfaceContainerHighest.withValues(alpha: 0.35),
                          filled: true,
                        ),
                      ),
                    ),
                    const SizedBox(height: 6),
                    Row(children: [
                      Text('${widget.pkg} · ${_code.text.length} chars${_dirty ? ' · 未保存' : ''}',
                          style: TextStyle(fontSize: 11, color: _dirty ? Colors.orange : scheme.outline)),
                      const Spacer(),
                      FilledButton.icon(
                        icon: const Icon(Icons.save_outlined, size: 18),
                        label: Text(s.saveAndApply),
                        onPressed: _saving || _generated ? null : _save,
                      ),
                    ]),
                  ],
                ),
              ),
      ),
    );
  }
}
