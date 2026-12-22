import 'dart:async';

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:material_ui/material_ui.dart';

import '../../core/bridge/core_bridge.dart';
import '../../core/models/models.dart';
import '../../core/state/providers.dart';
import '../../core/script_import.dart';
import '../../core/theme.dart';
import '../../core/widgets/common.dart';

class _WorkApp {
  const _WorkApp({
    required this.pkg,
    required this.label,
    required this.enabled,
    required this.injected,
    required this.pid,
    required this.updatedAt,
    required this.scripts,
  });

  final String pkg;
  final String label;
  final bool enabled;
  final bool injected;
  final int pid;
  final int updatedAt;
  final List<Script> scripts;

  String get displayName => label.trim().isNotEmpty ? label.trim() : pkg;

  int get latestActivity {
    var t = updatedAt;
    for (final s in scripts) {
      if (s.updatedAt > t) t = s.updatedAt;
      if (s.lastLoadedAt > t) t = s.lastLoadedAt;
      if (s.lastLogAt > t) t = s.lastLogAt;
    }
    return t;
  }

  _WorkApp copyWith({List<Script>? scripts}) => _WorkApp(
        pkg: pkg,
        label: label,
        enabled: enabled,
        injected: injected,
        pid: pid,
        updatedAt: updatedAt,
        scripts: scripts ?? this.scripts,
      );

  factory _WorkApp.fromJson(Map<String, dynamic> j) => _WorkApp(
        pkg: '${j['pkg'] ?? ''}',
        label: '${j['label'] ?? j['pkg'] ?? ''}',
        enabled: j['enabled'] == true,
        injected: j['injected'] == true,
        pid: j['pid'] is num ? (j['pid'] as num).toInt() : 0,
        updatedAt: j['updatedAt'] is num ? (j['updatedAt'] as num).toInt() : 0,
        scripts: asMapList(j['scripts']).map(Script.fromJson).toList(),
      );
}

class _ScriptRow {
  const _ScriptRow(this.app, this.script);
  final _WorkApp app;
  final Script script;
}

/// Script workbench: one flat, cross-app view of every user script with live
/// status, issue-first ordering, inline enable, quick actions and one-request
/// overview loading (`scriptOverview` instead of N×`listScripts`).
class ScriptsPage extends ConsumerStatefulWidget {
  const ScriptsPage({super.key});

  @override
  ConsumerState<ScriptsPage> createState() => _ScriptsPageState();
}

class _ScriptsPageState extends ConsumerState<ScriptsPage> {
  final _searchCtrl = TextEditingController();
  bool _loading = true;
  String? _error;
  List<_WorkApp> _apps = const [];
  String _scriptFilter = 'all';
  String _appFilter = '';
  String? _lastUsedPkg;
  bool _generatedExpanded = false;
  final Set<String> _busy = {};
  Timer? _debounce;
  StreamSubscription<Map<String, dynamic>>? _sub;
  bool _fetching = false;
  bool _refetch = false;

  @override
  void initState() {
    super.initState();
    _load();
    _sub = ref.read(bridgeProvider).events.listen((ev) {
      final t = ev['type'];
      // Ignore high-frequency LOG/record traffic; only errors and lifecycle
      // changes can alter a script's status.

      if (t != 'status' && t != 'app_changed' && t != 'scripts_changed' && t != 'injectSuccess' && t != 'detached' && t != 'record') return;
      if (t == 'record') {
        final data = ev['data'];
        final rt = data is Map ? '${data['type'] ?? ''}' : '';
        if (rt != 'ERROR' && rt != 'CRASH' && rt != 'EXIT') return;
      }
      _debounce?.cancel();
      _debounce = Timer(const Duration(milliseconds: 900), () {
        if (mounted) _load(silent: true);
      });
    });
  }

  @override
  void dispose() {
    _debounce?.cancel();
    _sub?.cancel();
    _searchCtrl.dispose();
    super.dispose();
  }

  Future<void> _load({bool silent = false}) async {
    if (_fetching) {
      _refetch = true;
      return;
    }
    _fetching = true;
    if (!silent && mounted) {
      setState(() {
        _loading = true;
        _error = null;
      });
    }
    try {
      do {
        _refetch = false;
        final r = asMap(await ref.read(bridgeProvider).invoke('scriptOverview', {}));
        if (!mounted) return;
        setState(() {
          _apps = asMapList(r['apps']).map(_WorkApp.fromJson).where((a) => a.pkg.isNotEmpty).toList();
          _loading = false;
          _error = null;
        });
        if (_appFilter.isNotEmpty && !_apps.any((a) => a.pkg == _appFilter)) {
          _appFilter = '';
        }
      } while (_refetch && mounted);
    } catch (e) {
      if (!mounted) return;
      if (silent) return;
      setState(() {
        _loading = false;
        _error = '$e';
      });
    } finally {
      _fetching = false;
    }
  }

  void _replaceScript(String pkg, Script updated) {
    _apps = [
      for (final a in _apps)
        if (a.pkg == pkg)
          a.copyWith(scripts: [for (final s in a.scripts) if (s.name == updated.name) updated else s])
        else
          a,
    ];
  }

  _WorkApp? _defaultApp() {
    if (_apps.isEmpty) return null;
    if (_appFilter.isNotEmpty) {
      for (final a in _apps) {
        if (a.pkg == _appFilter) return a;
      }
    }
    if (_lastUsedPkg != null) {
      for (final a in _apps) {
        if (a.pkg == _lastUsedPkg) return a;
      }
    }
    final running = _apps.where((a) => a.injected && a.pid > 0).toList();
    if (running.isNotEmpty) {
      running.sort((a, b) => b.latestActivity.compareTo(a.latestActivity));
      return running.first;
    }
    final sorted = [..._apps]..sort((a, b) {
        final d = b.latestActivity.compareTo(a.latestActivity);
        if (d != 0) return d;
        return a.displayName.toLowerCase().compareTo(b.displayName.toLowerCase());
      });
    return sorted.first;
  }

  Future<void> _newScript() async {
    if (_loading) {
      showSnack(context, '正在加载应用列表，请稍候');
      return;
    }
    final app = _defaultApp();
    if (app == null) {
      showSnack(context, '请先在首页开启某个应用的开关');
      return;
    }
    _lastUsedPkg = app.pkg;
    context.push('/app/${Uri.encodeComponent(app.pkg)}/script');
  }

  Future<void> _importScript() async {
    if (_loading) {
      showSnack(context, '正在加载应用列表，请稍候');
      return;
    }
    final app = _defaultApp();
    if (app != null) {
      _lastUsedPkg = app.pkg;
      final existing = app.scripts.where((e) => !e.generated).map((e) => e.name).toList();
      final count = await showImportScriptSheet(
        context: context,
        bridge: ref.read(bridgeProvider),
        pkg: app.pkg,
        existingNames: existing,
        onImported: () async {},
      );
      if (count > 0 && mounted) await _load(silent: true);
      return;
    }
    showSnack(context, '请先在首页开启某个应用的开关');
  }

  Future<void> _showTemplates() async {
    try {
      final r = await ref.read(bridgeProvider).invoke('scriptTemplates', {});
      final templates = asMapList(asMap(r)['templates']);
      if (!mounted) return;
      await showModalBottomSheet<void>(
        context: context,
        showDragHandle: true,
        isScrollControlled: true,
        builder: (ctx) => DraggableScrollableSheet(
          expand: false,
          initialChildSize: 0.7,
          builder: (context2, controller) => ListView(
            controller: controller,
            children: [
              const ListTile(title: Text('内置脚本模板', style: TextStyle(fontWeight: FontWeight.w600))),
              ...templates.map((t) => ExpansionTile(
                    leading: const Icon(Icons.description_outlined),
                    title: Text('${t['title'] ?? t['id']}'),
                    subtitle: Text('${t['description'] ?? ''}'),
                    childrenPadding: const EdgeInsets.fromLTRB(12, 0, 12, 12),
                    children: [
                      MonoBlock('${t['code'] ?? ''}', maxHeight: 260),
                      const SizedBox(height: 8),
                      Row(children: [
                        OutlinedButton.icon(
                          icon: const Icon(Icons.copy, size: 18),
                          label: const Text('复制代码'),
                          onPressed: () => copyToClipboard(context2, '${t['code'] ?? ''}'),
                        ),
                        const SizedBox(width: 8),
                        FilledButton.icon(
                          icon: const Icon(Icons.add, size: 18),
                          label: const Text('用此模板新建'),
                          onPressed: () {
                            Navigator.pop(ctx);
                            _newScript();
                          },
                        ),
                      ]),
                    ],
                  )),
            ],
          ),
        ),
      );
    } catch (e) {
      if (mounted) showSnack(context, '$e');
    }
  }

  bool _isIssue(Script sc) => sc.hasError || sc.status == 'error' || sc.status == 'failed';
  bool _isRunning(Script sc) => sc.generated ? sc.loaded : (sc.enabled && (sc.loaded || sc.status == 'loaded' || sc.status == 'running'));
  bool _isDisabled(Script sc) => !sc.generated && !sc.enabled;

  bool _matchesSearch(_WorkApp app, Script sc) {
    final q = _searchCtrl.text.trim().toLowerCase();
    if (q.isEmpty) return true;
    return sc.name.toLowerCase().contains(q) ||
        app.displayName.toLowerCase().contains(q) ||
        app.pkg.toLowerCase().contains(q);
  }

  List<_ScriptRow> _userRows({bool applySearch = true}) {
    final rows = <_ScriptRow>[];
    for (final app in _apps) {
      if (_appFilter.isNotEmpty && app.pkg != _appFilter) continue;
      for (final sc in app.scripts) {
        if (sc.generated) continue;
        if (applySearch && !_matchesSearch(app, sc)) continue;
        rows.add(_ScriptRow(app, sc));
      }
    }
    return rows;
  }

  List<_ScriptRow> _visibleUserRows() {
    final rows = _userRows()
        .where((r) => switch (_scriptFilter) {
          'issues' => _isIssue(r.script),
          'running' => _isRunning(r.script),
          'disabled' => _isDisabled(r.script),
          _ => true,
        })
        .toList();
    int rank(Script s) => _isIssue(s) ? 0 : (_isRunning(s) ? 1 : 2);
    rows.sort((a, b) {
      final r = rank(a.script).compareTo(rank(b.script));
      if (r != 0) return r;
      final app = a.app.displayName.toLowerCase().compareTo(b.app.displayName.toLowerCase());
      if (app != 0) return app;
      return a.script.name.toLowerCase().compareTo(b.script.name.toLowerCase());
    });
    return rows;
  }

  List<_ScriptRow> _visibleGeneratedRows() {
    if (_scriptFilter == 'disabled') return const [];
    final rows = <_ScriptRow>[];
    for (final app in _apps) {
      if (_appFilter.isNotEmpty && app.pkg != _appFilter) continue;
      for (final sc in app.scripts) {
        if (!sc.generated) continue;
        if (!_matchesSearch(app, sc)) continue;
        if (_scriptFilter == 'issues' && !_isIssue(sc)) continue;
        if (_scriptFilter == 'running' && !_isRunning(sc)) continue;
        rows.add(_ScriptRow(app, sc));
      }
    }
    rows.sort((a, b) => a.app.displayName.toLowerCase().compareTo(b.app.displayName.toLowerCase()));
    return rows;
  }

  void _clearFilters() {
    setState(() {
      _scriptFilter = 'all';
      _appFilter = '';
      _searchCtrl.clear();
      _generatedExpanded = false;
    });
  }

  Future<void> _toggleScript(_WorkApp app, Script sc, bool value) async {
    final key = '${app.pkg}/${sc.name}';
    if (sc.generated || _busy.contains(key)) return;
    final original = sc;
    setState(() {
      _busy.add(key);
      _replaceScript(app.pkg, sc.copyWith(enabled: value, loaded: value ? sc.loaded : false));
    });
    try {
      await ref.read(bridgeProvider).invoke('scriptEnable', {'pkg': app.pkg, 'name': sc.name, 'enabled': value});
      if (!mounted) return;
      _lastUsedPkg = app.pkg;
      showSnack(context, value ? '已启用 ${sc.name}' : '已停用 ${sc.name}');
      unawaited(_load(silent: true));
    } catch (e) {
      if (!mounted) return;
      setState(() => _replaceScript(app.pkg, original));
      showSnack(context, '切换失败：$e');
    } finally {
      if (mounted) setState(() => _busy.remove(key));
    }
  }

  Future<void> _reloadScript(_WorkApp app, Script sc) async {
    try {
      await ref.read(bridgeProvider).invoke('scriptReload', {'pkg': app.pkg, 'name': sc.name});
      if (!mounted) return;
      _lastUsedPkg = app.pkg;
      showSnack(context, '已重载 ${sc.name}');
      await _load(silent: true);
    } catch (e) {
      if (mounted) showSnack(context, '重载失败：$e');
    }
  }

  Future<void> _deleteScript(_WorkApp app, Script sc) async {
    final ok = await confirmDialog(
      context,
      '删除脚本 ${sc.name}？',
      message: '删除后不可恢复；目标已注入时会触发热重载。',
      destructive: true,
    );
    if (!ok) return;
    try {
      await ref.read(bridgeProvider).invoke('scriptDelete', {'pkg': app.pkg, 'name': sc.name});
      if (!mounted) return;
      showSnack(context, '已删除 ${sc.name}');
      await _load(silent: true);
    } catch (e) {
      if (mounted) showSnack(context, '删除失败：$e');
    }
  }

  Future<void> _copyScript(_WorkApp app, Script sc) async {
    try {
      final r = asMap(await ref.read(bridgeProvider).invoke('scriptGet', {'pkg': app.pkg, 'name': sc.name}));
      final code = '${r['code'] ?? ''}';
      if (!mounted) return;
      if (code.isEmpty) {
        showSnack(context, '脚本内容为空');
        return;
      }
      await copyToClipboard(context, code);
    } catch (e) {
      if (mounted) showSnack(context, '复制失败：$e');
    }
  }

  void _openLogs(_WorkApp app, Script sc) {
    _lastUsedPkg = app.pkg;
    context.push('/app/${Uri.encodeComponent(app.pkg)}?tab=logs&script=${Uri.encodeComponent(sc.name)}');
  }

  Future<void> _openEdit(_WorkApp app, Script sc) async {
    _lastUsedPkg = app.pkg;
    if (sc.generated) {
      try {
        final r = asMap(await ref.read(bridgeProvider).invoke('scriptGet', {'pkg': app.pkg, 'name': sc.name}));
        final code = '${r['code'] ?? ''}';
        if (!mounted) return;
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
      } catch (e) {
        if (mounted) showSnack(context, '读取失败：$e');
      }
      return;
    }
    context.push('/app/${Uri.encodeComponent(app.pkg)}/script?name=${Uri.encodeComponent(sc.name)}');
  }

  void _onMenu(_WorkApp app, Script sc, String action) {
    switch (action) {
      case 'edit':
        _openEdit(app, sc);
      case 'reload':
        _reloadScript(app, sc);
      case 'logs':
        _openLogs(app, sc);
      case 'copy':
        _copyScript(app, sc);
      case 'delete':
        _deleteScript(app, sc);
    }
  }

  ({String label, Color color, IconData icon}) _statusOf(Script sc, ColorScheme scheme) {
    if (_isIssue(sc)) return (label: '失败', color: scheme.error, icon: Icons.error_outline);
    if (!sc.generated && !sc.enabled) return (label: '已停用', color: scheme.outline, icon: Icons.pause_circle_outline);
    if (sc.loaded || sc.status == 'loaded' || sc.status == 'running') {
      return (label: sc.generated ? '已加载' : '运行中', color: Colors.green.shade700, icon: Icons.bolt);
    }
    return (label: sc.generated ? '未加载' : '空闲', color: scheme.primary, icon: Icons.radio_button_unchecked);
  }

  Widget _chip(String value, String label, BuildContext context) {
    return Padding(
      padding: const EdgeInsets.only(right: 6),
      child: ChoiceChip(
        label: Text(label, style: const TextStyle(fontSize: 11)),
        visualDensity: VisualDensity.compact,
        materialTapTargetSize: MaterialTapTargetSize.shrinkWrap,
        selected: _scriptFilter == value,
        onSelected: (_) => setState(() => _scriptFilter = value),
      ),
    );
  }

  Widget _scriptCard(BuildContext context, _ScriptRow row) {
    final scheme = Theme.of(context).colorScheme;
    final app = row.app;
    final sc = row.script;
    final key = '${app.pkg}/${sc.name}';
    final busy = _busy.contains(key);
    final status = _statusOf(sc, scheme);
    final pids = sc.loadedPids.isNotEmpty
        ? sc.loadedPids.join(', ')
        : ((sc.loaded || sc.status == 'loaded') && app.pid > 0 ? '${app.pid}' : '');
    final hasLog = sc.lastLogMessage.trim().isNotEmpty;
    return Card(
      margin: const EdgeInsets.symmetric(horizontal: 12, vertical: 4),
      child: InkWell(
        borderRadius: BorderRadius.circular(12),
        onTap: () => _openEdit(app, sc),
        child: Padding(
          padding: const EdgeInsets.fromLTRB(10, 8, 4, 10),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                crossAxisAlignment: CrossAxisAlignment.center,
                children: [
                  AppIcon(icon: '', label: app.displayName, size: 36, cacheKey: app.pkg),
                  const SizedBox(width: 8),
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Row(children: [
                          Flexible(
                            child: Text(
                              sc.name,
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                              style: const TextStyle(fontFamily: 'monospace', fontSize: 13, fontWeight: FontWeight.w600),
                            ),
                          ),
                          const SizedBox(width: 5),
                          Pill(label: status.label, color: status.color, icon: status.icon),
                        ]),
                        const SizedBox(height: 2),
                        Text(
                          '${app.displayName} · ${app.pkg}',
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: TextStyle(fontSize: 11, color: scheme.outline),
                        ),
                      ],
                    ),
                  ),
                  Switch(
                    value: sc.generated ? sc.loaded : sc.enabled,
                    onChanged: sc.generated || busy ? null : (v) => _toggleScript(app, sc, v),
                    materialTapTargetSize: MaterialTapTargetSize.shrinkWrap,
                  ),
                  PopupMenuButton<String>(
                    tooltip: '脚本操作',
                    padding: EdgeInsets.zero,
                    iconSize: 20,
                    onSelected: (v) => _onMenu(app, sc, v),
                    itemBuilder: (ctx) => [
                      PopupMenuItem(
                        value: 'edit',
                        child: _menuRow(Icons.edit_outlined, sc.generated ? '查看代码' : '编辑'),
                      ),
                      if (!sc.generated)
                        PopupMenuItem(value: 'reload', child: _menuRow(Icons.refresh, '热重载')),
                      PopupMenuItem(value: 'logs', child: _menuRow(Icons.article_outlined, '查看日志')),
                      PopupMenuItem(value: 'copy', child: _menuRow(Icons.copy, '复制代码')),
                      if (!sc.generated)
                        PopupMenuItem(
                          value: 'delete',
                          child: _menuRow(Icons.delete_outline, '删除', color: scheme.error),
                        ),
                    ],
                  ),
                ],
              ),
              Padding(
                padding: const EdgeInsets.only(left: 44, right: 8, top: 4),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    if (sc.hasError)
                      Container(
                        width: double.infinity,
                        padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 5),
                        decoration: BoxDecoration(
                          color: scheme.errorContainer.withValues(alpha: 0.45),
                          borderRadius: BorderRadius.circular(7),
                        ),
                        child: Text(
                          '最近错误：${sc.lastError}',
                          maxLines: 3,
                          overflow: TextOverflow.ellipsis,
                          style: TextStyle(fontSize: 11, color: scheme.error, height: 1.25),
                        ),
                      )
                    else if (hasLog)
                      Text(
                        '最近日志${sc.lastLogLevel.isEmpty ? '' : ' [${sc.lastLogLevel}]'}：${sc.lastLogMessage}',
                        maxLines: 2,
                        overflow: TextOverflow.ellipsis,
                        style: TextStyle(fontSize: 11, color: scheme.onSurfaceVariant, height: 1.25),
                      )
                    else
                      Text(
                        sc.enabled ? '暂无运行日志' : '脚本已停用',
                        style: TextStyle(fontSize: 11, color: scheme.outline),
                      ),
                    const SizedBox(height: 5),
                    Wrap(
                      spacing: 8,
                      runSpacing: 2,
                      crossAxisAlignment: WrapCrossAlignment.center,
                      children: [
                        if (pids.isNotEmpty)
                          Text('PID $pids', style: TextStyle(fontSize: 11, color: Colors.green.shade700, fontWeight: FontWeight.w600)),
                        if (pids.isEmpty && app.injected && app.pid > 0)
                          Text('应用已注入 · PID ${app.pid}', style: TextStyle(fontSize: 11, color: scheme.primary)),
                        Text('日志 ${sc.logCount} · 记录 ${sc.recordCount}', style: TextStyle(fontSize: 10.5, color: scheme.outline)),
                        if (sc.lastLoadedAt > 0) Text('加载 ${formatTime(sc.lastLoadedAt)}', style: TextStyle(fontSize: 10.5, color: scheme.outline)),
                        if (sc.updatedAt > 0) Text('更新 ${formatTime(sc.updatedAt)}', style: TextStyle(fontSize: 10.5, color: scheme.outline)),
                      ],
                    ),
                  ],
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _menuRow(IconData icon, String label, {Color? color}) {
    return Row(mainAxisSize: MainAxisSize.min, children: [
      Icon(icon, size: 16, color: color),
      const SizedBox(width: 8),
      Text(label, style: color == null ? null : TextStyle(color: color)),
    ]);
  }

  Widget _buildList(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final allUser = _userRows(applySearch: false);
    final rows = _visibleUserRows();
    final generated = _visibleGeneratedRows();
    final allCount = allUser.length;
    final issueCount = allUser.where((r) => _isIssue(r.script)).length;
    final runningCount = allUser.where((r) => _isRunning(r.script)).length;
    final disabledCount = allUser.where((r) => _isDisabled(r.script)).length;
    final appsWithScripts = <_WorkApp>[];
    for (final a in _apps) {
      if (a.scripts.isNotEmpty) appsWithScripts.add(a);
    }
    if (_appFilter.isNotEmpty && !appsWithScripts.any((a) => a.pkg == _appFilter)) {
      final selected = _apps.where((a) => a.pkg == _appFilter).toList();
      appsWithScripts.addAll(selected);
    }
    final hasAnyScript = _apps.any((a) => a.scripts.isNotEmpty);
    final visibleCount = rows.length + generated.length;
    final filterActive = _scriptFilter != 'all' || _appFilter.isNotEmpty || _searchCtrl.text.trim().isNotEmpty;

    return RefreshIndicator(
      onRefresh: () => _load(silent: true),
      child: ListView(
        physics: const AlwaysScrollableScrollPhysics(),
        padding: const EdgeInsets.only(bottom: 96),
        children: [
          SizedBox(
            height: 38,
            child: ListView(
              scrollDirection: Axis.horizontal,
              padding: const EdgeInsets.fromLTRB(12, 4, 6, 2),
              children: [
                _chip('all', '全部 $allCount', context),
                _chip('issues', '有问题 $issueCount', context),
                _chip('running', '运行中 $runningCount', context),
                _chip('disabled', '已停用 $disabledCount', context),
              ],
            ),
          ),
          Padding(
            padding: const EdgeInsets.fromLTRB(12, 4, 12, 4),
            child: TextField(
              controller: _searchCtrl,
              textInputAction: TextInputAction.search,
              decoration: InputDecoration(
                hintText: '搜索脚本名 / 应用名 / 包名',
                prefixIcon: const Icon(Icons.search, size: 18),
                suffixIcon: _searchCtrl.text.isEmpty
                    ? null
                    : IconButton(
                        tooltip: '清除搜索',
                        icon: const Icon(Icons.clear, size: 16),
                        onPressed: () => setState(_searchCtrl.clear),
                      ),
                isDense: true,
                contentPadding: const EdgeInsets.symmetric(horizontal: 10, vertical: 9),
              ),
              onChanged: (_) => setState(() {}),
            ),
          ),
          if (appsWithScripts.isNotEmpty)
            SizedBox(
              height: 34,
              child: ListView(
                scrollDirection: Axis.horizontal,
                padding: const EdgeInsets.fromLTRB(12, 2, 6, 2),
                children: [
                  Padding(
                    padding: const EdgeInsets.only(right: 6),
                    child: ChoiceChip(
                      label: const Text('全部应用', style: TextStyle(fontSize: 11)),
                      visualDensity: VisualDensity.compact,
                      materialTapTargetSize: MaterialTapTargetSize.shrinkWrap,
                      selected: _appFilter.isEmpty,
                      onSelected: (_) => setState(() => _appFilter = ''),
                    ),
                  ),
                  for (final app in appsWithScripts)
                    Padding(
                      padding: const EdgeInsets.only(right: 6),
                      child: ChoiceChip(
                        label: Text(app.displayName, style: const TextStyle(fontSize: 11)),
                        visualDensity: VisualDensity.compact,
                        materialTapTargetSize: MaterialTapTargetSize.shrinkWrap,
                        selected: _appFilter == app.pkg,
                        onSelected: (_) => setState(() => _appFilter = _appFilter == app.pkg ? '' : app.pkg),
                      ),
                    ),
                ],
              ),
            ),
          Padding(
            padding: const EdgeInsets.fromLTRB(14, 6, 12, 4),
            child: Row(children: [
              Expanded(
                child: Text(
                  hasAnyScript
                      ? '${appsWithScripts.length} 个应用 · $allCount 个脚本${issueCount > 0 ? ' · $issueCount 个有问题' : ''}${filterActive ? ' · 显示 $visibleCount 个' : ''}'
                      : '还没有脚本',
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(fontSize: 11, color: scheme.outline),
                ),
              ),
              if (filterActive)
                TextButton(
                  style: TextButton.styleFrom(
                    visualDensity: VisualDensity.compact,
                    padding: const EdgeInsets.symmetric(horizontal: 6),
                    minimumSize: const Size(0, 26),
                  ),
                  onPressed: _clearFilters,
                  child: const Text('清除筛选', style: TextStyle(fontSize: 11)),
                ),
            ]),
          ),
          if (_apps.isEmpty)
            EmptyState(
              icon: Icons.code_off,
              title: '还没有配置脚本的应用',
              subtitle: '先在首页开启应用，再新建或导入 Frida 脚本',
              actionLabel: '刷新',
              onAction: _load,
            )
          else if (!hasAnyScript)
            EmptyState(
              icon: Icons.note_add_outlined,
              title: '还没有脚本',
              subtitle: '新建 Frida 脚本，或点右上角从文件 / 剪贴板导入已有脚本',
              actionLabel: '新建脚本',
              onAction: _newScript,
            )
          else if (visibleCount == 0)
            EmptyState(
              icon: Icons.search_off,
              title: '没有匹配的脚本',
              subtitle: '尝试清除搜索或切换筛选条件',
              actionLabel: '清除筛选',
              onAction: _clearFilters,
            )
          else ...[
            for (final row in rows) _scriptCard(context, row),
            if (generated.isNotEmpty)
              Card(
                margin: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
                child: Theme(
                  data: Theme.of(context).copyWith(dividerColor: Colors.transparent),
                  child: ExpansionTile(
                    key: const PageStorageKey('scripts-generated-section'),
                    initiallyExpanded: _generatedExpanded,
                    onExpansionChanged: (v) => _generatedExpanded = v,
                    leading: Icon(Icons.auto_awesome, size: 20, color: scheme.primary),
                    title: Text('自动生成的脚本（${generated.length}）', style: const TextStyle(fontSize: 13, fontWeight: FontWeight.w600)),
                    subtitle: Text('由 Hook 配置生成 · 默认折叠', style: TextStyle(fontSize: 11, color: scheme.outline)),
                    childrenPadding: const EdgeInsets.only(bottom: 6),
                    children: [for (final row in generated) _scriptCard(context, row)],
                  ),
                ),
              ),
          ],
        ],
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Scaffold(
      appBar: AppBar(
        title: const Text('脚本工作台'),
        actions: [
          IconButton(icon: const Icon(Icons.file_upload_outlined), tooltip: '导入 Frida 脚本', onPressed: _importScript),
          IconButton(icon: const Icon(Icons.auto_awesome), tooltip: '脚本模板', onPressed: _showTemplates),
          IconButton(icon: const Icon(Icons.refresh), tooltip: '刷新', onPressed: _load),
        ],
      ),
      floatingActionButton: FloatingActionButton.extended(
        heroTag: 'scripts-new-script',
        onPressed: _newScript,
        icon: const Icon(Icons.add),
        label: const Text('新建脚本'),
      ),
      body: _loading
          ? const Center(child: CircularProgressIndicator())
          : _error != null
              ? EmptyState(
                  icon: Icons.error_outline,
                  title: '加载失败',
                  subtitle: _error!,
                  actionLabel: '重试',
                  onAction: _load,
                )
              : _buildList(context),
      backgroundColor: scheme.surface,
    );
  }
}
