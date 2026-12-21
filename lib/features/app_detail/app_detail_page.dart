import 'dart:async';
import 'dart:convert';

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:material_ui/material_ui.dart';

import '../../core/bridge/core_bridge.dart';
import '../../core/i18n.dart';
import '../../core/models/models.dart';
import '../../core/theme.dart';
import '../../core/state/providers.dart';
import '../../core/script_import.dart';
import '../../core/widgets/common.dart';
import '../records/record_detail.dart';

class AppDetailPage extends ConsumerStatefulWidget {
  const AppDetailPage({super.key, required this.pkg});
  final String pkg;

  @override
  ConsumerState<AppDetailPage> createState() => _AppDetailPageState();
}

class _AppDetailPageState extends ConsumerState<AppDetailPage> with SingleTickerProviderStateMixin {
  Map<String, dynamic> _detail = {};
  List<Map<String, dynamic>> _hooks = [];
  List<Script> _scripts = [];
  Map<String, dynamic> _extValues = {};
  Map<String, dynamic> _extCatalog = {};
  List<Record> _records = [];
  List<LogLine> _logs = [];
  bool _loading = true;
  String? _error;
  String? _action;
  Timer? _debounce;
  StreamSubscription<Map<String, dynamic>>? _sub;
  late final TabController _tabs;
  String _logScriptFilter = '';
  String _logLevelFilter = '';
  String _recordScriptFilter = '';

  String get pkg => widget.pkg;

  @override
  void initState() {
    super.initState();
    _tabs = TabController(length: 5, vsync: this);
    _loadAll();
    _sub = ref.read(bridgeProvider).events.listen((ev) {
      final t = ev['type'];
      if (t == 'status' || t == 'record' || t == 'log' || t == 'detached' || t == 'net') {
        final evPkg = ev['data'] is Map ? (ev['data'] as Map)['pkg'] : null;
        if (evPkg != null && evPkg != pkg && t != 'status') return;
        _debounce?.cancel();
        _debounce = Timer(const Duration(milliseconds: 600), () {
          if (mounted) _loadAll(silent: true);
        });
      }
    });
  }

  @override
  void dispose() {
    _debounce?.cancel();
    _sub?.cancel();
    _tabs.dispose();
    super.dispose();
  }

  Future<dynamic> _invoke(String method, Map<String, dynamic> args) async {
    try {
      final r = await ref.read(bridgeProvider).invoke(method, args);
      ref.read(statusProvider.notifier).refresh();
      return r;
    } catch (e) {
      if (mounted) showSnack(context, '$e');
      return null;
    }
  }

  Future<void> _loadAll({bool silent = false}) async {
    if (!silent && mounted) setState(() => _loading = true);
    final bridge = ref.read(bridgeProvider);
    try {
      final results = await Future.wait([
        bridge.invoke('appGet', {'pkg': pkg}),
        bridge.invoke('hookList', {'pkg': pkg}),
        bridge.invoke('listScripts', {'pkg': pkg}),
        bridge.invoke('extensionGet', {'pkg': pkg}),
        bridge.invoke('recordList', {'pkg': pkg, 'limit': 50}),
        bridge.invoke('logList', {
          'pkg': pkg,
          'limit': 100,
          if (_logScriptFilter.isNotEmpty) 'script': _logScriptFilter,
          if (_logLevelFilter.isNotEmpty) 'level': _logLevelFilter,
        }),
      ]);
      if (!mounted) return;
      final ext = asMap(results[3]);
      setState(() {
        _detail = asMap(results[0]);
        _hooks = asMapList(asMap(results[1])['hooks']);
        _scripts = asMapList(asMap(results[2])['scripts']).map(Script.fromJson).toList();
        _extValues = Map<String, dynamic>.from(asMap(ext['extensions']));
        _extCatalog = asMap(ext['catalog']);
        _records = asMapList(asMap(results[4])['items']).map(Record.fromJson).toList();
        _logs = asMapList(asMap(results[5])['items']).map(LogLine.fromJson).toList();
        _loading = false;
        _error = null;
      });
    } catch (e) {
      if (!mounted) return;
      setState(() {
        _loading = false;
        _error = '$e';
      });
    }
  }

  // ---- header actions -------------------------------------------------------

  /// Serializes header actions in the UI so impatient taps cannot queue multiple
  /// relaunch/attach requests while the first one is still running.
  Future<void> _runAction(String key, Future<void> Function() body) async {
    if (_action != null) return;
    setState(() => _action = key);
    try {
      await body();
    } finally {
      if (mounted) setState(() => _action = null);
    }
  }

  Widget _actionIcon(String key, IconData icon) {
    if (_action == key) {
      return const SizedBox(
        width: 16,
        height: 16,
        child: CircularProgressIndicator(strokeWidth: 2),
      );
    }
    return Icon(icon, size: 18);
  }

  Future<void> _attach() => _runAction('attach', () async {
        final r = await _invoke('appAttach', {'pkg': pkg});
        if (r != null && mounted) showSnack(context, '已发起注入');
        await _loadAll(silent: true);
      });

  Future<void> _detach() => _runAction('detach', () async {
        await _invoke('appDetach', {'pkg': pkg});
        await _loadAll(silent: true);
      });

  Future<void> _relaunch() => _runAction('relaunch', () async {
        await _invoke('appRelaunch', {'pkg': pkg});
        await _loadAll(silent: true);
      });

  Future<void> _clearFuse() => _runAction('clearFuse', () async {
        await _invoke('appClearFuse', {'pkg': pkg});
        await _loadAll(silent: true);
      });

  Future<void> _setAutoAttach(bool v) => _runAction('autoAttach', () async {
        await _invoke('appSetAutoAttach', {'pkg': pkg, 'autoAttach': v});
        await _loadAll(silent: true);
      });

  Future<void> _setAutoDexDump(bool v) => _runAction('autoDexDump', () async {
        final r = await _invoke('appSetAutoDexDump', {'pkg': pkg, 'autoDexDump': v});
        if (r != null && mounted) {
          showSnack(context, v ? '已开启自动脱壳：注入成功后自动脱壳一次' : '已关闭自动脱壳');
        }
        await _loadAll(silent: true);
      });

  Future<void> _editInjectTiming() async {
    final cfg = asMap(_detail['config']);
    final result = await showDialog<({int delay, String filter})>(
      context: context,
      builder: (ctx) => _InjectTimingDialog(
        delaySec: cfg['injectDelaySec'] is num ? (cfg['injectDelaySec'] as num).toInt() : 0,
        processFilter: '${cfg['processFilter'] ?? ''}',
      ),
    );
    if (result == null || !mounted) return;
    await _runAction('injectTiming', () async {
      final r = await _invoke('appSetInjectTiming', {
        'pkg': pkg,
        'delaySec': result.delay,
        'processFilter': result.filter,
      });
      if (r != null && mounted) showSnack(context, '注入时机已保存');
      await _loadAll(silent: true);
    });
  }

  String _shortText(String v, [int max = 26]) => v.length <= max ? v : '${v.substring(0, max)}…';

  // ---- hook actions ---------------------------------------------------------

  Future<void> _toggleHook(Map<String, dynamic> h, bool v) async {
    await _invoke('hookToggle', {'pkg': pkg, 'id': h['id'], 'enable': v});
    await _loadAll(silent: true);
  }

  Future<void> _deleteHook(Map<String, dynamic> h) async {
    final ok = await confirmDialog(context, '删除 Hook 配置？', message: '${h['className']}#${h['methodName']}', destructive: true);
    if (!ok) return;
    await _invoke('hookDelete', {'pkg': pkg, 'id': h['id']});
    await _loadAll(silent: true);
  }

  Future<void> _exportJs() async {
    final r = await _invoke('hookExportJs', {'pkg': pkg});
    if (r == null || !mounted) return;
    final code = '${asMap(r)['code'] ?? ''}';
    await showDialog<void>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('生成的 Frida JS'),
        content: SizedBox(
          width: double.maxFinite,
          child: code.isEmpty
              ? const Text('当前没有启用的 Hook 或扩展开关，生成结果为空。')
              : MonoBlock(code, maxHeight: 380),
        ),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx), child: const Text('关闭')),
          if (code.isNotEmpty)
            FilledButton.icon(
              icon: const Icon(Icons.copy),
              label: const Text('复制'),
              onPressed: () => copyToClipboard(ctx, code),
            ),
        ],
      ),
    );
  }

  // ---- script actions -------------------------------------------------------

  Future<void> _toggleScript(Script s, bool v) async {
    final r = await _invoke('scriptEnable', {'pkg': pkg, 'name': s.name, 'enabled': v});
    if (r == null && mounted) showSnack(context, '操作失败');
    await _loadAll(silent: true);
  }

  Future<void> _reloadScript([String? name]) async {
    await _invoke('scriptReload', {'pkg': pkg, 'name': ?name});
    if (mounted) showSnack(context, name == null ? '已重载全部脚本' : '已重载 $name');
    await _loadAll(silent: true);
  }

  void _openScriptLogs(String name) {
    setState(() {
      _logScriptFilter = name;
      _logLevelFilter = '';
      _recordScriptFilter = name;
    });
    _tabs.animateTo(4);
    _loadAll(silent: true);
  }

  Future<void> _deleteScript(Script s) async {
    final ok = await confirmDialog(context, '删除脚本 ${s.name}？', destructive: true);
    if (!ok) return;
    await _invoke('scriptDelete', {'pkg': pkg, 'name': s.name});
    await _loadAll(silent: true);
  }

  Future<void> _showGenerated() async {
    final r = await _invoke('scriptGet', {'pkg': pkg, 'name': '__generated__.js'});
    if (r == null || !mounted) return;
    final code = '${asMap(r)['code'] ?? ''}';
    await showDialog<void>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('__generated__.js'),
        content: SizedBox(width: double.maxFinite, child: MonoBlock(code.isEmpty ? '// 空' : code, maxHeight: 380)),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx), child: const Text('关闭')),
          FilledButton.icon(
            icon: const Icon(Icons.copy),
            label: const Text('复制'),
            onPressed: () => copyToClipboard(ctx, code),
          ),
        ],
      ),
    );
  }

  Future<void> _importScript() async {
    final count = await showImportScriptSheet(
      context: context,
      bridge: ref.read(bridgeProvider),
      pkg: pkg,
      existingNames: _scripts.where((e) => !e.generated).map((e) => e.name).toList(),
      onImported: () async {},
    );
    if (count > 0) {
      ref.read(statusProvider.notifier).refresh();
      if (mounted) await _loadAll(silent: true);
    }
  }

  Future<void> _newScriptFromTemplate() async {
    final r = await _invoke('scriptTemplates', {});
    if (r == null || !mounted) return;
    final templates = asMapList(asMap(r)['templates']);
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
    final name = await _askScriptName('${picked['id']}.js');
    if (name == null || !mounted) return;
    final r2 = await _invoke('scriptImport', {
      'pkg': pkg,
      'name': name,
      'code': '${picked['code'] ?? ''}',
      'enabled': true,
    });
    if (r2 != null) await _loadAll(silent: true);
  }

  Future<String?> _askScriptName(String initial) async {
    final name = await showDialog<String>(
      context: context,
      builder: (ctx) => _ScriptNameDialog(initial: initial),
    );
    if (name == null || name.isEmpty) return null;
    return name.endsWith('.js') ? name : '$name.js';
  }

  // ---- extension actions ----------------------------------------------------

  Future<void> _toggleExtension(Map<String, dynamic> sw, bool v) async {
    final key = '${sw['key']}';
    final current = _extValues[key];
    Object value;
    if (current is Map) {
      value = {...Map<String, dynamic>.from(current), if (current.containsKey('enable')) 'enable': v else 'enabled': v};
    } else {
      value = v;
    }
    final r = await _invoke('extensionPatch', {'pkg': pkg, 'patch': {key: value}});
    if (r == null && mounted) showSnack(context, '操作失败');
    await _loadAll(silent: true);
  }

  Future<void> _editExtensionJson() async {
    final ctrl = TextEditingController(text: const JsonEncoder.withIndent('  ').convert(_extValues));
    final ok = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('扩展配置 JSON'),
        content: SizedBox(
          width: double.maxFinite,
          child: TextField(
            controller: ctrl,
            maxLines: 14,
            style: const TextStyle(fontFamily: 'monospace', fontSize: 12),
            decoration: const InputDecoration(border: OutlineInputBorder()),
          ),
        ),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx, false), child: const Text('取消')),
          FilledButton(onPressed: () => Navigator.pop(ctx, true), child: const Text('应用')),
        ],
      ),
    );
    if (ok != true || !mounted) return;
    try {
      final parsed = jsonDecode(ctrl.text);
      if (parsed is! Map) throw const FormatException('需要 JSON 对象');
      final r = await _invoke('extensionPatch', {'pkg': pkg, 'patch': Map<String, dynamic>.from(parsed)});
      if (r != null) await _loadAll(silent: true);
    } catch (e) {
      if (mounted) showSnack(context, 'JSON 解析失败: $e');
    }
  }

  // ---- build ----------------------------------------------------------------

  @override
  Widget build(BuildContext context) {
    final s = ref.watch(stringsProvider);
    final label = '${_detail['label'] ?? pkg}';
    return Scaffold(
        appBar: AppBar(
          title: Row(
            children: [
              AppIcon(icon: '${_detail['icon'] ?? ''}', label: label, size: 34),
              const SizedBox(width: 8),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(label, overflow: TextOverflow.ellipsis, style: const TextStyle(fontSize: 17)),
                    Text(pkg, overflow: TextOverflow.ellipsis, style: const TextStyle(fontSize: 11, fontWeight: FontWeight.normal)),
                  ],
                ),
              ),
            ],
          ),
          actions: [
            IconButton(icon: const Icon(Icons.refresh), tooltip: s.refresh, onPressed: () => _loadAll(silent: true)),
          ],
          bottom: TabBar(
            controller: _tabs,
            isScrollable: true,
            tabAlignment: TabAlignment.start,
            tabs: [
              Tab(text: 'Hook ${_hooks.length}'),
              Tab(text: '脚本 ${_scripts.length}'),
              Tab(text: s.tabExtensions),
              Tab(text: s.tabRecords),
              Tab(text: s.tabLogs),
            ],
          ),
        ),
        body: _loading
            ? const Center(child: CircularProgressIndicator())
            : _error != null
                ? EmptyState(icon: Icons.error_outline, title: s.failed, subtitle: _error!)
                : Column(
                    children: [
                      _header(context, s),
                      Expanded(
                        child: TabBarView(
                          controller: _tabs,
                          children: [
                            _hooksTab(context, s),
                            _scriptsTab(context, s),
                            _extensionsTab(context, s),
                            _recordsTab(context, s),
                            _logsTab(context, s),
                          ],
                        ),
                      ),
                    ],
                  ),
    );
  }

  Widget _header(BuildContext context, S s) {
    final scheme = Theme.of(context).colorScheme;
    final cfg = asMap(_detail['config']);
    final rt = asMap(_detail['runtime']);
    final injected = rt['injected'] == true || _detail['injected'] == true;
    final fuse = rt['fuse'] == true;
    final lastError = '${rt['lastError'] ?? ''}';
    final pid = (rt['pid'] is int) ? rt['pid'] as int : 0;
    final delaySec = cfg['injectDelaySec'] is num ? (cfg['injectDelaySec'] as num).toInt() : 0;
    final processFilter = '${cfg['processFilter'] ?? ''}';
    return SectionCard(
      padding: const EdgeInsets.fromLTRB(12, 10, 12, 8),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Wrap(spacing: 6, runSpacing: 4, crossAxisAlignment: WrapCrossAlignment.center, children: [
            Pill(
              label: injected ? '${s.injected}${pid > 0 ? ' · pid $pid' : ''}' : (_detail['installed'] == true ? s.notRunning : s.t('未安装', 'Not installed')),
              color: injected ? Colors.green : scheme.outline,
              icon: injected ? Icons.bolt : Icons.circle_outlined,
            ),
            if (cfg['enabled'] == true) Pill(label: s.enabled, color: scheme.primary),
            if (delaySec > 0) Pill(label: '延迟 ${delaySec}s', color: scheme.tertiary, icon: Icons.timer_outlined),
            if (processFilter.isNotEmpty) Pill(label: '仅进程 ${_shortText(processFilter)}', color: scheme.secondary, icon: Icons.filter_alt_outlined),
            if (cfg['autoDexDump'] == true) Pill(label: '自动脱壳', color: scheme.primary, icon: Icons.auto_fix_high),
            if (fuse) const Pill(label: '已熔断', color: Colors.red, icon: Icons.warning_amber),
            ActionChip(
              avatar: const Icon(Icons.schedule, size: 16),
              label: const Text('注入时机', style: TextStyle(fontSize: 12)),
              visualDensity: VisualDensity.compact,
              materialTapTargetSize: MaterialTapTargetSize.shrinkWrap,
              onPressed: _action != null ? null : _editInjectTiming,
            ),
            ActionChip(
              avatar: const Icon(Icons.inventory_2_outlined, size: 16),
              label: const Text('脱壳', style: TextStyle(fontSize: 12)),
              visualDensity: VisualDensity.compact,
              materialTapTargetSize: MaterialTapTargetSize.shrinkWrap,
              onPressed: () => context.push('/app/${Uri.encodeComponent(pkg)}/dump'),
            ),
            if (_detail['installed'] != true) Pill(label: s.t('未安装', 'Missing'), color: Colors.orange),
          ]),
          if (fuse && '${rt['fuseReason'] ?? ''}'.isNotEmpty)
            Padding(
              padding: const EdgeInsets.only(top: 4),
              child: Text('熔断原因：${rt['fuseReason']}', style: TextStyle(color: scheme.error, fontSize: 12)),
            ),
          if (lastError.isNotEmpty)
            Padding(
              padding: const EdgeInsets.only(top: 4),
              child: Text(lastError, style: TextStyle(color: scheme.error, fontSize: 12), maxLines: 2, overflow: TextOverflow.ellipsis),
            ),
          if (injected && rt['mainArtLikely'] == false)
            Padding(
              padding: const EdgeInsets.only(top: 4),
              child: Text(
                '当前注入的是回退进程（可能是壳的幽灵进程，非 ART 主进程），脱壳可能失败；建议将应用切到前台后重试注入。',
                style: TextStyle(color: Colors.orange.shade800, fontSize: 12),
              ),
            ),
          const SizedBox(height: 6),
          Row(children: [
            Icon(Icons.auto_fix_high, size: 18, color: scheme.primary),
            const SizedBox(width: 8),
            const Expanded(
              child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                Text('自动脱壳', style: TextStyle(fontSize: 13, fontWeight: FontWeight.w600)),
                Text('注入成功后自动在目标进程内完成脱壳（推荐加固应用开启）', style: TextStyle(fontSize: 11)),
              ]),
            ),
            Switch(
              value: cfg['autoDexDump'] == true,
              onChanged: _action != null ? null : (v) => _setAutoDexDump(v),
            ),
          ]),
          const SizedBox(height: 6),
          SingleChildScrollView(
            scrollDirection: Axis.horizontal,
            child: Row(children: [
              if (injected)
                FilledButton.tonalIcon(
                  icon: _actionIcon('detach', Icons.link_off),
                  label: Text(s.detach),
                  onPressed: _action != null ? null : _detach,
                )
              else
                FilledButton.icon(
                  icon: _actionIcon('attach', Icons.bolt),
                  label: Text(s.attach),
                  onPressed: _action != null ? null : _attach,
                ),
              const SizedBox(width: 6),
              OutlinedButton.icon(
                icon: _actionIcon('relaunch', Icons.restart_alt),
                label: Text(_action == 'relaunch' ? '重启中…' : s.relaunch),
                onPressed: _action != null ? null : _relaunch,
              ),
              if (fuse) ...[
                const SizedBox(width: 6),
                OutlinedButton.icon(
                  icon: _actionIcon('clearFuse', Icons.healing),
                  label: Text(s.clearFuse),
                  onPressed: _action != null ? null : _clearFuse,
                ),
              ],
              const SizedBox(width: 6),
              OutlinedButton.icon(
                icon: _actionIcon('autoAttach', Icons.sync),
                label: Text('自动重挂'),
                onPressed: _action != null ? null : () => _setAutoAttach(!(cfg['autoAttach'] != false)),
              ),
            ]),
          ),
        ],
      ),
    );
  }

  Widget _hooksTab(BuildContext context, S s) {
    final scheme = Theme.of(context).colorScheme;
    return Column(children: [
      Padding(
        padding: const EdgeInsets.fromLTRB(12, 4, 12, 4),
        child: Row(children: [
          FilledButton.icon(
            icon: const Icon(Icons.add, size: 18),
            label: Text(s.t('新增 Hook', 'Add hook')),
            onPressed: () => context.push('/app/${Uri.encodeComponent(pkg)}/hook'),
          ),
          const SizedBox(width: 8),
          OutlinedButton.icon(icon: const Icon(Icons.code, size: 18), label: const Text('导出 JS'), onPressed: _exportJs),
        ]),
      ),
      Expanded(
        child: _hooks.isEmpty
            ? EmptyState(
                icon: Icons.tune,
                title: s.t('暂无 Hook 配置', 'No hooks yet'),
                subtitle: s.t('点击“新增 Hook”手动配置，或从 DEX 浏览器选择方法', 'Add one manually or pick a method in the DEX browser'))
            : ListView.builder(
                padding: const EdgeInsets.only(bottom: 24),
                itemCount: _hooks.length,
                itemBuilder: (ctx, i) {
                  final h = _hooks[i];
                  final mode = h['mode'] is int ? h['mode'] as int : 0;
                  return Card(
                    margin: const EdgeInsets.symmetric(horizontal: 12, vertical: 4),
                    child: ListTile(
                      onTap: () => context.push('/app/${Uri.encodeComponent(pkg)}/hook?id=${h['id']}'),
                      title: Row(children: [
                        Pill(label: HookMode.nameOf(mode), color: scheme.primary),
                        const SizedBox(width: 6),
                        Expanded(
                          child: Text(
                            '${h['className'] ?? ''}#${h['methodName'] ?? h['fieldName'] ?? ''}',
                            overflow: TextOverflow.ellipsis,
                            style: const TextStyle(fontSize: 13, fontWeight: FontWeight.w600),
                          ),
                        ),
                      ]),
                      subtitle: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                        if ('${h['params'] ?? ''}'.isNotEmpty) Text('(${h['params']})', style: const TextStyle(fontSize: 12)),
                        if ('${h['desc'] ?? ''}'.isNotEmpty)
                          Text('${h['desc']}', maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(fontSize: 11, color: scheme.outline)),
                      ]),
                      trailing: Row(mainAxisSize: MainAxisSize.min, children: [
                        Switch(value: h['enable'] == true, onChanged: (v) => _toggleHook(h, v)),
                        PopupMenuButton<String>(
                          onSelected: (v) {
                            if (v == 'edit') context.push('/app/${Uri.encodeComponent(pkg)}/hook?id=${h['id']}');
                            if (v == 'copy') copyToClipboard(context, const JsonEncoder.withIndent('  ').convert(h));
                            if (v == 'delete') _deleteHook(h);
                          },
                          itemBuilder: (c) => [
                            const PopupMenuItem(value: 'edit', child: Text('编辑')),
                            const PopupMenuItem(value: 'copy', child: Text('复制 JSON')),
                            const PopupMenuItem(value: 'delete', child: Text('删除')),
                          ],
                        ),
                      ]),
                    ),
                  );
                },
              ),
      ),
    ]);
  }

  Widget _scriptsTab(BuildContext context, S s) {
    final scheme = Theme.of(context).colorScheme;
    final scripts = List<Script>.of(_scripts);
    return Column(children: [
      Padding(
        padding: const EdgeInsets.fromLTRB(12, 4, 12, 4),
        child: Row(children: [
          Expanded(
            child: Wrap(
              spacing: 8,
              runSpacing: 6,
              crossAxisAlignment: WrapCrossAlignment.center,
              children: [
                FilledButton.icon(
                  icon: const Icon(Icons.add, size: 18),
                  label: Text(s.newScript),
                  onPressed: () => context.push('/app/${Uri.encodeComponent(pkg)}/script'),
                ),
                OutlinedButton.icon(icon: const Icon(Icons.file_upload_outlined, size: 18), label: const Text('导入'), onPressed: _importScript),
                OutlinedButton.icon(icon: const Icon(Icons.auto_fix_high, size: 18), label: Text(s.templates), onPressed: _newScriptFromTemplate),
              ],
            ),
          ),
          IconButton(tooltip: s.refresh, icon: const Icon(Icons.refresh), onPressed: () => _reloadScript()),
        ]),
      ),
      Expanded(
        child: scripts.isEmpty
            ? EmptyState(icon: Icons.code_off, title: s.noScripts, subtitle: s.t('新建、从模板创建，或从文件 / 剪贴板导入脚本', 'Create, use a template, or import from a file / clipboard'))
            : ListView.builder(
                padding: const EdgeInsets.only(bottom: 24),
                itemCount: scripts.length,
                itemBuilder: (ctx, i) {
                  final sc = scripts[i];
                  final hasError = sc.lastError.isNotEmpty;
                  final pids = sc.loadedPids.join(', ');
                  final statusColor = hasError
                      ? Colors.red
                      : sc.loaded
                          ? Colors.green
                          : scheme.outline;
                  final statusLabel = hasError
                      ? '异常'
                      : sc.loaded
                          ? '运行中'
                          : (sc.enabled || sc.generated ? '未加载' : '已停用');
                  return ListTile(
                    isThreeLine: hasError || sc.lastLogMessage.isNotEmpty,
                    onTap: () {
                      if (sc.generated) {
                        _showGenerated();
                      } else {
                        context.push('/app/${Uri.encodeComponent(pkg)}/script?name=${Uri.encodeComponent(sc.name)}');
                      }
                    },
                    leading: Icon(
                      sc.generated ? Icons.auto_awesome : (hasError ? Icons.error_outline : Icons.description_outlined),
                      color: hasError ? scheme.error : (sc.loaded ? Colors.green : (sc.generated ? scheme.primary : null)),
                    ),
                    title: Row(children: [
                      Flexible(child: Text(sc.name, overflow: TextOverflow.ellipsis)),
                      if (sc.generated) Padding(padding: const EdgeInsets.only(left: 6), child: Pill(label: s.t('生成', 'Generated'), color: scheme.primary)),
                      Padding(
                        padding: const EdgeInsets.only(left: 6),
                        child: Pill(
                          label: statusLabel,
                          color: statusColor,
                          icon: hasError ? Icons.error_outline : (sc.loaded ? Icons.check_circle : Icons.circle_outlined),
                        ),
                      ),
                    ]),
                    subtitle: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                      if (hasError)
                        Text(
                          '最近错误：${sc.lastError}',
                          maxLines: 2,
                          overflow: TextOverflow.ellipsis,
                          style: TextStyle(fontSize: 11, color: scheme.error),
                        )
                      else if (sc.lastLogMessage.isNotEmpty)
                        Text(
                          '最近日志：${sc.lastLogMessage}',
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: TextStyle(fontSize: 11, color: scheme.onSurfaceVariant),
                        ),
                      Text(
                        '${sc.loaded && pids.isNotEmpty ? 'PID $pids · ' : ''}日志 ${sc.logCount} · 记录 ${sc.recordCount} · ${formatBytes(sc.size)} · ${formatTime(sc.updatedAt)}',
                        maxLines: 2,
                        overflow: TextOverflow.ellipsis,
                        style: TextStyle(fontSize: 11, color: scheme.outline),
                      ),
                    ]),
                    trailing: Row(mainAxisSize: MainAxisSize.min, children: [
                      Switch(
                        value: sc.generated ? sc.loaded : sc.enabled,
                        onChanged: sc.generated ? null : (v) => _toggleScript(sc, v),
                      ),
                      PopupMenuButton<String>(
                        onSelected: (v) {
                          if (v == 'edit') context.push('/app/${Uri.encodeComponent(pkg)}/script?name=${Uri.encodeComponent(sc.name)}');
                          if (v == 'reload') _reloadScript(sc.name);
                          if (v == 'logs') _openScriptLogs(sc.name);
                          if (v == 'delete') _deleteScript(sc);
                        },
                        itemBuilder: (c) => [
                          if (!sc.generated) const PopupMenuItem(value: 'edit', child: Text('编辑')),
                          const PopupMenuItem(value: 'reload', child: Text('热重载')),
                          const PopupMenuItem(value: 'logs', child: Text('查看日志')),
                          if (!sc.generated) const PopupMenuItem(value: 'delete', child: Text('删除')),
                        ],
                      ),
                    ]),
                  );
                },
              ),
      ),
    ]);
  }

  Widget _extensionsTab(BuildContext context, S s) {
    final scheme = Theme.of(context).colorScheme;
    final groups = asMapList(_extCatalog['groups']);
    final switches = asMapList(_extCatalog['switches']);
    if (switches.isEmpty) {
      return EmptyState(icon: Icons.extension_outlined, title: s.t('无扩展元数据', 'No extension catalog'), subtitle: 'extensionOptions 未返回数据');
    }
    Record? extStatus;
    for (final r in _records) {
      if (r.type == 'EXT_STATUS') {
        extStatus = r;
        break;
      }
    }
    final statusOk = extStatus?.subType == 'success';
    final statusColor = extStatus == null ? scheme.outline : (statusOk ? Colors.green : Colors.red);
    final statusTitle = extStatus == null
        ? s.t('扩展 Hook 状态', 'Extension hook status')
        : (statusOk ? s.t('扩展 Hook 成功', 'Extension hooks installed') : s.t('扩展 Hook 失败', 'Extension hook failed'));
    final statusDetail = extStatus == null
        ? s.t('注入后在这里显示扩展 Hook 安装结果', 'Inject the app to see whether extension hooks installed')
        : (extStatus.result.isNotEmpty ? extStatus.result : (statusOk ? 'OK' : 'failed'));
    return ListView(
      padding: const EdgeInsets.only(bottom: 32),
      children: [
        Padding(
          padding: const EdgeInsets.fromLTRB(12, 8, 12, 0),
          child: SectionCard(
            padding: const EdgeInsets.all(12),
            child: Row(children: [
              Icon(
                extStatus == null ? Icons.info_outline : (statusOk ? Icons.check_circle : Icons.error_outline),
                color: statusColor,
                size: 22,
              ),
              const SizedBox(width: 8),
              Expanded(
                child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                  Text(statusTitle, style: TextStyle(fontWeight: FontWeight.w700, color: statusColor, fontSize: 13)),
                  const SizedBox(height: 2),
                  Text(statusDetail, style: const TextStyle(fontSize: 12)),
                ]),
              ),
            ]),
          ),
        ),
        Padding(
          padding: const EdgeInsets.fromLTRB(12, 4, 12, 0),
          child: Row(children: [
            Expanded(
              child: Text(
                s.t('首期已实现的开关生效，未实现的显示为“后续支持”。', 'First-wave switches are active; others show as planned.'),
                style: TextStyle(fontSize: 11, color: scheme.outline),
              ),
            ),
            TextButton.icon(icon: const Icon(Icons.data_object, size: 18), label: Text('高级 JSON'), onPressed: _editExtensionJson),
          ]),
        ),
        for (final g in groups) ...[
          if (switches.any((sw) => sw['group'] == g['id']))
            Padding(
              padding: const EdgeInsets.fromLTRB(16, 12, 16, 2),
              child: Text('${g['title'] ?? g['id']}', style: TextStyle(fontWeight: FontWeight.w700, color: scheme.primary, fontSize: 13)),
            ),
          ...switches.where((sw) => sw['group'] == g['id']).map((sw) {
            final supported = sw['supported'] == true;
            final enabled = sw['enabled'] == true;
            return SwitchListTile(
              dense: true,
              value: supported ? enabled : false,
              onChanged: supported ? (v) => _toggleExtension(sw, v) : null,
              title: Row(children: [
                Flexible(child: Text('${sw['title'] ?? sw['key']}', style: const TextStyle(fontSize: 14))),
                if (!supported) Padding(padding: const EdgeInsets.only(left: 6), child: Pill(label: s.t('后续支持', 'Planned'), color: scheme.outline)),
              ]),
              subtitle: Text('${sw['description'] ?? ''}', style: const TextStyle(fontSize: 11)),
            );
          }),
        ],
      ],
    );
  }

  Widget _recordsTab(BuildContext context, S s) {
    final scheme = Theme.of(context).colorScheme;
    final scriptNames = <String>{
      for (final r in _records)
        if (r.script.isNotEmpty) r.script,
      if (_recordScriptFilter.isNotEmpty) _recordScriptFilter,
    }.toList()..sort();
    final filtered = _recordScriptFilter.isEmpty
        ? _records
        : _records.where((r) => r.script == _recordScriptFilter).toList();
    return Column(children: [
      if (scriptNames.isNotEmpty)
        SizedBox(
          height: 40,
          child: ListView(
            scrollDirection: Axis.horizontal,
            padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 4),
            children: [
              Padding(
                padding: const EdgeInsets.only(right: 6),
                child: ChoiceChip(
                  label: const Text('全部脚本', style: TextStyle(fontSize: 12)),
                  visualDensity: VisualDensity.compact,
                  selected: _recordScriptFilter.isEmpty,
                  onSelected: (_) => setState(() => _recordScriptFilter = ''),
                ),
              ),
              for (final name in scriptNames)
                Padding(
                  padding: const EdgeInsets.only(right: 6),
                  child: ChoiceChip(
                    label: Text(name, style: const TextStyle(fontSize: 12)),
                    visualDensity: VisualDensity.compact,
                    selected: _recordScriptFilter == name,
                    onSelected: (_) => setState(() => _recordScriptFilter = name),
                  ),
                ),
            ],
          ),
        ),
      Expanded(
        child: filtered.isEmpty
            ? EmptyState(
                icon: Icons.receipt_long,
                title: _recordScriptFilter.isEmpty ? s.noRecords : '该脚本暂无记录',
                subtitle: _recordScriptFilter.isEmpty ? '' : '当前筛选：$_recordScriptFilter',
              )
            : ListView.builder(
                padding: const EdgeInsets.only(bottom: 24),
                itemCount: filtered.length,
                itemBuilder: (ctx, i) {
                  final r = filtered[i];
                  return ListTile(
                    dense: true,
                    leading: Icon(
                      r.read ? Icons.check_circle_outline : Icons.fiber_manual_record,
                      size: 18,
                      color: r.read ? scheme.outline : scheme.primary,
                    ),
                    title: Row(children: [
                      Pill(label: r.type, color: scheme.primary),
                      if (r.subType.isNotEmpty) Padding(padding: const EdgeInsets.only(left: 4), child: Pill(label: r.subType, color: scheme.secondary)),
                      const SizedBox(width: 6),
                      Expanded(child: Text(r.title, overflow: TextOverflow.ellipsis, style: const TextStyle(fontSize: 13))),
                      if (r.marked) Icon(Icons.bookmark, size: 14, color: Colors.orange),
                    ]),
                    subtitle: Text(
                      [if (r.script.isNotEmpty) r.script, if (r.result.isNotEmpty) r.result, if (r.params.isNotEmpty) r.params, formatTime(r.time)].join(' · '),
                      maxLines: 2,
                      overflow: TextOverflow.ellipsis,
                      style: const TextStyle(fontSize: 11),
                    ),
                    onTap: () => showRecordDetail(context, ref, r, onChanged: () => _loadAll(silent: true)),
                  );
                },
              ),
      ),
    ]);
  }

  void _setLogFilter({String? script, String? level}) {
    final nextScript = script ?? _logScriptFilter;
    final nextLevel = level ?? _logLevelFilter;
    if (nextScript == _logScriptFilter && nextLevel == _logLevelFilter) return;
    setState(() {
      _logScriptFilter = nextScript;
      _logLevelFilter = nextLevel;
    });
    _loadAll(silent: true);
  }

  Widget _logsTab(BuildContext context, S s) {
    final scheme = Theme.of(context).colorScheme;
    final logs = List<LogLine>.of(_logs);
    final scriptNames = <String>{
      for (final sc in _scripts) sc.name,
      for (final l in logs)
        if (l.script.isNotEmpty) l.script,
      if (_logScriptFilter.isNotEmpty) _logScriptFilter,
    }.toList()..sort();
    final filterActive = _logScriptFilter.isNotEmpty || _logLevelFilter.isNotEmpty;
    const levels = [('', '全部级别'), ('error', '错误'), ('warn', '警告'), ('info', '信息')];
    return Column(children: [
      Padding(
        padding: const EdgeInsets.fromLTRB(12, 4, 12, 0),
        child: Row(children: [
          Text(
            '${logs.length} 条日志${filterActive ? '（已过滤）' : ''}',
            style: Theme.of(context).textTheme.bodySmall,
          ),
          if (filterActive)
            TextButton(
              onPressed: () => _setLogFilter(script: '', level: ''),
              child: const Text('重置过滤', style: TextStyle(fontSize: 12)),
            ),
          const Spacer(),
          TextButton.icon(
            icon: const Icon(Icons.delete_sweep_outlined, size: 18),
            label: Text(s.t('清空日志', 'Clear logs')),
            onPressed: () async {
              final ok = await confirmDialog(context, '清空全部脚本日志？', destructive: true);
              if (!ok) return;
              await _invoke('clearLogs', {});
              await _loadAll(silent: true);
            },
          ),
        ]),
      ),
      SizedBox(
        height: 38,
        child: ListView(
          scrollDirection: Axis.horizontal,
          padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 3),
          children: [
            Padding(
              padding: const EdgeInsets.only(right: 6),
              child: ChoiceChip(
                label: const Text('全部脚本', style: TextStyle(fontSize: 12)),
                visualDensity: VisualDensity.compact,
                selected: _logScriptFilter.isEmpty,
                onSelected: (_) => _setLogFilter(script: ''),
              ),
            ),
            for (final name in scriptNames)
              Padding(
                padding: const EdgeInsets.only(right: 6),
                child: ChoiceChip(
                  label: Text(name, style: const TextStyle(fontSize: 12)),
                  visualDensity: VisualDensity.compact,
                  selected: _logScriptFilter == name,
                  onSelected: (_) => _setLogFilter(script: name),
                ),
              ),
          ],
        ),
      ),
      SizedBox(
        height: 36,
        child: ListView(
          scrollDirection: Axis.horizontal,
          padding: const EdgeInsets.symmetric(horizontal: 12),
          children: [
            for (final lv in levels)
              Padding(
                padding: const EdgeInsets.only(right: 6),
                child: ChoiceChip(
                  label: Text(lv.$2, style: const TextStyle(fontSize: 12)),
                  visualDensity: VisualDensity.compact,
                  selected: _logLevelFilter == lv.$1,
                  onSelected: (_) => _setLogFilter(level: lv.$1),
                ),
              ),
          ],
        ),
      ),
      Expanded(
        child: logs.isEmpty
            ? EmptyState(
                icon: Icons.article_outlined,
                title: filterActive ? '当前过滤条件下暂无日志' : s.t('暂无日志', 'No logs'),
                subtitle: filterActive
                    ? '脚本：${_logScriptFilter.isEmpty ? '全部' : _logScriptFilter} · 级别：${_logLevelFilter.isEmpty ? '全部' : _logLevelFilter}'
                    : '',
              )
            : ListView.builder(
                padding: const EdgeInsets.only(bottom: 24),
                itemCount: logs.length,
                itemBuilder: (ctx, i) {
                  final l = logs[i];
                  final err = l.level == 'error';
                  return ListTile(
                    dense: true,
                    title: SelectableText(l.message, style: TextStyle(fontFamily: 'monospace', fontSize: 12, color: err ? scheme.error : null)),
                    subtitle: Text('${formatTime(l.ts)} · ${l.script} · ${l.level}', style: const TextStyle(fontSize: 10)),
                  );
                },
              ),
      ),
    ]);
  }
}


class _InjectTimingDialog extends StatefulWidget {
  const _InjectTimingDialog({required this.delaySec, required this.processFilter});
  final int delaySec;
  final String processFilter;

  @override
  State<_InjectTimingDialog> createState() => _InjectTimingDialogState();
}

class _InjectTimingDialogState extends State<_InjectTimingDialog> {
  late final TextEditingController _delayCtrl = TextEditingController(text: '${widget.delaySec}');
  late final TextEditingController _filterCtrl = TextEditingController(text: widget.processFilter);
  String? _error;

  @override
  void dispose() {
    _delayCtrl.dispose();
    _filterCtrl.dispose();
    super.dispose();
  }

  void _submit() {
    final text = _delayCtrl.text.trim();
    final delay = int.tryParse(text.isEmpty ? '0' : text);
    if (delay == null || delay < 0 || delay > 300) {
      setState(() => _error = '延迟秒数需为 0–300 的整数');
      return;
    }
    Navigator.pop(context, (delay: delay, filter: _filterCtrl.text.trim()));
  }

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return AlertDialog(
      title: const Row(children: [
        Icon(Icons.schedule, size: 22),
        SizedBox(width: 8),
        Text('注入时机设置'),
      ]),
      content: SizedBox(
        width: double.maxFinite,
        child: SingleChildScrollView(
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              const Text('自动注入延迟（秒）', style: TextStyle(fontWeight: FontWeight.w600, fontSize: 13)),
              const SizedBox(height: 4),
              TextField(
                controller: _delayCtrl,
                keyboardType: TextInputType.number,
                onChanged: (_) {
                  if (_error != null) setState(() => _error = null);
                },
                decoration: InputDecoration(
                  isDense: true,
                  border: const OutlineInputBorder(),
                  hintText: '0',
                  suffixText: '秒',
                  errorText: _error,
                ),
              ),
              const SizedBox(height: 4),
              Text(
                '检测到新进程后等待指定秒数再自动注入，0 表示立即注入（最大 300 秒）。仅影响自动重挂/启用后的自动注入；“立即注入”和“重启应用”不受延迟影响。',
                style: TextStyle(fontSize: 11, color: scheme.outline),
              ),
              const SizedBox(height: 14),
              const Text('仅注入指定进程名（可选）', style: TextStyle(fontWeight: FontWeight.w600, fontSize: 13)),
              const SizedBox(height: 4),
              TextField(
                controller: _filterCtrl,
                decoration: const InputDecoration(
                  isDense: true,
                  border: OutlineInputBorder(),
                  hintText: '例如 com.foo:push,com.foo:*',
                ),
              ),
              const SizedBox(height: 4),
              Text(
                '多个进程名用英文逗号分隔，支持 * 通配；只有匹配的进程出现时才会注入。留空表示默认按应用包名匹配主进程/子进程。',
                style: TextStyle(fontSize: 11, color: scheme.outline),
              ),
            ],
          ),
        ),
      ),
      actions: [
        TextButton(onPressed: () => Navigator.pop(context), child: const Text('取消')),
        FilledButton(onPressed: _submit, child: const Text('保存')),
      ],
    );
  }
}

class _ScriptNameDialog extends StatefulWidget {
  const _ScriptNameDialog({required this.initial});
  final String initial;

  @override
  State<_ScriptNameDialog> createState() => _ScriptNameDialogState();
}

class _ScriptNameDialogState extends State<_ScriptNameDialog> {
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
        FilledButton(onPressed: _submit, child: const Text('确定')),
      ],
    );
  }
}
