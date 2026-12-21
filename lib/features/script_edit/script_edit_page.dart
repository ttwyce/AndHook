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
  bool _checking = false;
  bool _testing = false;
  bool _dirty = false;
  bool _generated = false;
  String _originalName = '';
  Map<String, dynamic> _runtime = {};

  bool get _isEdit => _originalName.isNotEmpty;

  @override
  void initState() {
    super.initState();
    _code.addListener(() {
      if (mounted) setState(() => _dirty = true);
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
        _runtime = r['runtime'] is Map ? Map<String, dynamic>.from(r['runtime'] as Map) : Map<String, dynamic>.from(r);
        _loading = false;
        _dirty = false;
      });
    } catch (e) {
      if (!mounted) return;
      setState(() => _loading = false);
      showSnack(context, '$e');
    }
  }

  Future<void> _refreshStatus() async {
    try {
      final r = asMap(await ref.read(bridgeProvider).invoke('scriptStatus', {'pkg': widget.pkg, 'name': _originalName}));
      if (!mounted) return;
      setState(() => _runtime = Map<String, dynamic>.from(asMap(r['status'])));
    } catch (e) {
      if (mounted) showSnack(context, '$e');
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

  String _syntaxErrorText(Map<String, dynamic> r) {
    final line = r['line'] is num ? (r['line'] as num).toInt() : 0;
    final col = r['column'] is num ? (r['column'] as num).toInt() : 0;
    final err = '${r['error'] ?? '未知错误'}';
    return line > 0 ? '第 $line 行，第 $col 列\n$err' : err;
  }

  Future<Map<String, dynamic>> _runCheck() async {
    return asMap(await ref.read(bridgeProvider).invoke('scriptCheck', {'code': _code.text}));
  }

  Future<void> _precheck() async {
    if (_checking) return;
    setState(() => _checking = true);
    Map<String, dynamic>? r;
    try {
      r = await _runCheck();
    } catch (e) {
      if (mounted) showSnack(context, '预检失败：$e');
    } finally {
      if (mounted) setState(() => _checking = false);
    }
    if (r == null || !mounted) return;
    if (r['ok'] == true) {
      showSnack(context, '语法预检通过');
    } else {
      await showDialog<void>(
        context: context,
        builder: (ctx) => AlertDialog(
          icon: Icon(Icons.error_outline, color: Theme.of(ctx).colorScheme.error),
          title: const Text('语法预检未通过'),
          content: Text(_syntaxErrorText(r!), style: const TextStyle(fontFamily: 'monospace', fontSize: 13)),
          actions: [
            FilledButton(onPressed: () => Navigator.pop(ctx), child: const Text('知道了')),
          ],
        ),
      );
    }
  }

  Future<void> _testRun() async {
    if (_testing) return;
    setState(() => _testing = true);
    Map<String, dynamic>? r;
    try {
      r = asMap(await ref.read(bridgeProvider).invoke('scriptTestRun', {
        'pkg': widget.pkg,
        'name': _name.text.trim(),
        'code': _code.text,
      }));
    } catch (e) {
      if (mounted) showSnack(context, '试跑失败：$e');
    } finally {
      if (mounted) setState(() => _testing = false);
    }
    if (r == null || !mounted) return;
    await _showTestResult(r);
  }

  Future<void> _showTestResult(Map<String, dynamic> r) async {
    final ok = r['ok'] == true;
    final stage = '${r['stage'] ?? ''}';
    final error = '${r['error'] ?? ''}';
    final hint = '${r['hint'] ?? ''}';
    final warning = '${r['warning'] ?? ''}';
    final pids = (r['loadedPids'] as List? ?? const []).map((e) => '$e').where((e) => e.isNotEmpty).join(', ');
    final logs = asMapList(r['logs']);
    final errs = asMapList(r['errors']);
    final title = ok
        ? '试跑成功'
        : stage == 'syntax'
            ? '语法预检未通过'
            : stage == 'attach'
                ? '无法注入目标应用'
                : stage == 'load'
                    ? '脚本加载失败'
                    : '试跑失败';
    final lines = <String>[];
    if (error.isNotEmpty) lines.add('错误：$error');
    if (hint.isNotEmpty) lines.add('提示：$hint');
    if (warning.isNotEmpty) lines.add('部分会话加载失败：$warning');
    for (final e in errs) {
      final msg = '${e['message'] ?? ''}';
      final stack = '${e['stack'] ?? ''}';
      if (msg.isNotEmpty && msg != error) lines.add('异常：$msg');
      if (stack.isNotEmpty) lines.add(stack.split('\n').take(4).join('\n'));
    }
    final logText = logs
        .map((l) => '[${l['level'] ?? 'info'}] ${l['message'] ?? ''}')
        .join('\n');
    final scheme = Theme.of(context).colorScheme;
    await showDialog<void>(
      context: context,
      builder: (ctx) => AlertDialog(
        icon: Icon(ok ? Icons.check_circle : Icons.error_outline, color: ok ? Colors.green : scheme.error),
        title: Text(title),
        content: SizedBox(
          width: double.maxFinite,
          child: SingleChildScrollView(
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                if (pids.isNotEmpty)
                  Padding(
                    padding: const EdgeInsets.only(bottom: 6),
                    child: Text('已加载到目标会话 PID：$pids', style: const TextStyle(fontSize: 12)),
                  ),
                if (lines.isNotEmpty)
                  Container(
                    padding: const EdgeInsets.all(8),
                    decoration: BoxDecoration(
                      color: scheme.errorContainer.withValues(alpha: 0.5),
                      borderRadius: BorderRadius.circular(8),
                    ),
                    child: SelectableText(
                      lines.join('\n'),
                      style: TextStyle(fontSize: 12, color: scheme.onErrorContainer),
                    ),
                  ),
                if (logText.isNotEmpty) ...[
                  const SizedBox(height: 8),
                  Text('捕获输出（${logs.length} 条）',
                      style: TextStyle(fontSize: 12, fontWeight: FontWeight.w600, color: scheme.primary)),
                  const SizedBox(height: 4),
                  MonoBlock(logText, maxHeight: 260),
                ],
                if (ok && logText.isEmpty && lines.isEmpty)
                  const Text('脚本已成功加载，观察窗口内没有输出。', style: TextStyle(fontSize: 12)),
              ],
            ),
          ),
        ),
        actions: [
          FilledButton(onPressed: () => Navigator.pop(ctx), child: const Text('关闭')),
        ],
      ),
    );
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
      final check = await _runCheck();
      if (check['ok'] != true) {
        if (!mounted) return;
        final proceed = await confirmDialog(
          context,
          '语法预检未通过',
          message: '${_syntaxErrorText(check)}\n\n仍要保存并热重载吗？',
        );
        if (!proceed || !mounted) return;
      }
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

  Widget _statusCard(ColorScheme scheme) {
    if (!_isEdit) return const SizedBox.shrink();
    final st = '${_runtime['status'] ?? 'idle'}';
    final pids = (_runtime['loadedPids'] as List? ?? const []).map((e) => '$e').join(', ');
    final lastError = '${_runtime['lastError'] ?? ''}';
    final lastLog = '${_runtime['lastLogMessage'] ?? ''}';
    final logCount = _runtime['logCount'] is num ? (_runtime['logCount'] as num).toInt() : 0;
    final recordCount = _runtime['recordCount'] is num ? (_runtime['recordCount'] as num).toInt() : 0;
    String label;
    Color color;
    IconData icon;
    if (!_enabled) {
      label = '已停用';
      color = scheme.outline;
      icon = Icons.pause_circle_outline;
    } else if (st == 'loaded') {
      label = '运行中';
      color = Colors.green;
      icon = Icons.check_circle;
    } else if (st == 'error') {
      label = '运行报错';
      color = Colors.red;
      icon = Icons.error;
    } else if (st == 'failed') {
      label = '加载失败';
      color = Colors.red;
      icon = Icons.error_outline;
    } else {
      label = '等待注入 / 未加载';
      color = scheme.outline;
      icon = Icons.hourglass_empty;
    }
    return Padding(
      padding: const EdgeInsets.only(bottom: 6),
      child: SectionCard(
        padding: const EdgeInsets.fromLTRB(10, 8, 6, 8),
        child: Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Icon(icon, size: 20, color: color),
          const SizedBox(width: 8),
          Expanded(
            child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
              Row(children: [
                Pill(label: label, color: color),
                if (pids.isNotEmpty) ...[
                  const SizedBox(width: 6),
                  Flexible(child: Text('PID $pids', overflow: TextOverflow.ellipsis, style: const TextStyle(fontSize: 11))),
                ],
                const Spacer(),
                Text('日志 $logCount · 记录 $recordCount', style: TextStyle(fontSize: 11, color: scheme.outline)),
              ]),
              if (lastError.isNotEmpty)
                Padding(
                  padding: const EdgeInsets.only(top: 3),
                  child: Text('最近错误：$lastError',
                      maxLines: 2, overflow: TextOverflow.ellipsis, style: TextStyle(fontSize: 11, color: scheme.error)),
                )
              else if (lastLog.isNotEmpty)
                Padding(
                  padding: const EdgeInsets.only(top: 3),
                  child: Text('最近日志：$lastLog',
                      maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(fontSize: 11, color: scheme.outline)),
                ),
            ]),
          ),
          IconButton(
            tooltip: '刷新运行状态',
            visualDensity: VisualDensity.compact,
            icon: const Icon(Icons.refresh, size: 18),
            onPressed: _refreshStatus,
          ),
        ]),
      ),
    );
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
                    Padding(
                      padding: const EdgeInsets.only(bottom: 6),
                      child: Wrap(
                        spacing: 8,
                        runSpacing: 6,
                        children: [
                          OutlinedButton.icon(
                            icon: _checking
                                ? const SizedBox(width: 16, height: 16, child: CircularProgressIndicator(strokeWidth: 2))
                                : const Icon(Icons.fact_check_outlined, size: 18),
                            label: const Text('语法预检'),
                            onPressed: _checking || _saving ? null : _precheck,
                          ),
                          FilledButton.tonalIcon(
                            icon: _testing
                                ? const SizedBox(width: 16, height: 16, child: CircularProgressIndicator(strokeWidth: 2))
                                : const Icon(Icons.play_arrow_rounded, size: 20),
                            label: Text(_testing ? '试跑中…' : '一键试跑'),
                            onPressed: _testing || _saving ? null : _testRun,
                          ),
                        ],
                      ),
                    ),
                    _statusCard(scheme),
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
