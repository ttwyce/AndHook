import 'dart:async';
import 'dart:convert';

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:material_ui/material_ui.dart';

import '../../core/bridge/core_bridge.dart';
import '../../core/models/models.dart';
import '../../core/state/providers.dart';
import '../../core/theme.dart';
import '../../core/widgets/common.dart';
import 'record_detail.dart';

class _AuditFilters {
  const _AuditFilters({required this.pkg, required this.script, required this.range, required this.state});
  final String pkg;
  final String script;
  final int range;
  final String state;
}

class _AuditRow {
  const _AuditRow.header(this.label) : record = null;
  const _AuditRow.item(this.record) : label = null;
  final String? label;
  final Record? record;
}

class _AppOption {
  const _AppOption(this.pkg, this.label);
  final String pkg;
  final String label;
}

/// Cross-app audit center: high-signal CRASH/EXIT/ERROR by default, rich filters,
/// date-grouped cards, batch actions, filtered export/share and session-log deep links.
class RecordsPage extends ConsumerStatefulWidget {
  const RecordsPage({super.key});

  @override
  ConsumerState<RecordsPage> createState() => _RecordsPageState();
}

class _RecordsPageState extends ConsumerState<RecordsPage> {
  final _searchCtrl = TextEditingController();
  final _scroll = ScrollController();
  List<Record> _items = [];
  int _total = 0;
  bool _loading = true;
  bool _loadingMore = false;
  bool _hasMore = false;
  String? _error;
  String _group = 'audit';
  String _pkg = '';
  String _script = '';
  int _range = 0;
  String _stateFilter = 'all';
  int _unread = 0;
  int _unreadAudit = 0;
  Map<String, int> _byType = const {};
  final Set<int> _selected = {};
  Map<String, String> _labels = {};
  List<_AppOption> _appOptions = const [];
  List<String> _scriptOptions = const [];
  bool _appsLoaded = false;
  Timer? _debounce;
  StreamSubscription<Map<String, dynamic>>? _sub;
  bool _fetching = false;
  bool _refetch = false;

  static const _groups = [
    {'id': 'audit', 'label': '审计', 'type': 'CRASH,EXIT,ERROR'},
    {'id': 'all', 'label': '全部', 'type': ''},
    {'id': 'hook', 'label': 'Hook', 'type': 'HOOK'},
    {'id': 'ext', 'label': '扩展', 'type': 'EXT,EXT_ALGO,EXT_CLIP,EXT_FILE,EXT_EXIT,EXT_TOAST,EXT_DIALOG'},
    {'id': 'net', 'label': '网络', 'type': 'NET'},
    {'id': 'log', 'label': 'LOG', 'type': 'LOG'},
  ];

  static const _ranges = [
    (label: '全部时间', ms: 0),
    (label: '最近 1 小时', ms: 3600000),
    (label: '最近 24 小时', ms: 86400000),
    (label: '最近 7 天', ms: 604800000),
  ];

  @override
  void initState() {
    super.initState();
    _load();
    _loadStats();
    _loadApps();
    _scroll.addListener(() {
      if (_scroll.position.pixels > _scroll.position.maxScrollExtent - 260) _loadMore();
    });
    _sub = ref.read(bridgeProvider).events.listen((ev) {
      final t = ev['type'];
      if (t != 'record' && t != 'net' && t != 'status' && t != 'detached') return;
      _debounce?.cancel();
      _debounce = Timer(const Duration(milliseconds: 700), () {
        if (!mounted) return;
        if (_selected.isEmpty) _load(silent: true);
        _loadStats();
      });
    });
  }

  @override
  void dispose() {
    _debounce?.cancel();
    _sub?.cancel();
    _scroll.dispose();
    _searchCtrl.dispose();
    super.dispose();
  }

  String get _currentType => (_groups.firstWhere((g) => g['id'] == _group)['type'] ?? '').toString();

  int? get _since {
    final ms = _ranges[_range].ms;
    if (ms <= 0) return null;
    return DateTime.now().millisecondsSinceEpoch - ms;
  }

  Map<String, dynamic> _filterArgs() => {
        if (_pkg.isNotEmpty) 'pkg': _pkg,
        if (_currentType.isNotEmpty) 'type': _currentType,
        if (_script.isNotEmpty) 'script': _script,
        'keyword': ?(_searchCtrl.text.trim().isEmpty ? null : _searchCtrl.text.trim()),
        'since': ?_since,
        if (_stateFilter == 'unread') 'read': false,
        if (_stateFilter == 'marked') 'marked': true,
      };

  bool get _filterActive =>
      _pkg.isNotEmpty ||
      _script.isNotEmpty ||
      _range != 0 ||
      _stateFilter != 'all' ||
      _searchCtrl.text.trim().isNotEmpty;

  int get _advancedFilterCount =>
      (_pkg.isNotEmpty ? 1 : 0) + (_script.isNotEmpty ? 1 : 0) + (_range != 0 ? 1 : 0) + (_stateFilter != 'all' ? 1 : 0);

  Map<String, dynamic> _args({int limit = 50, int? afterId}) => {
        ..._filterArgs(),
        'limit': limit,
        'afterId': ?afterId,
      };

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
        final r = asMap(await ref.read(bridgeProvider).invoke('recordList', _args()));
        if (!mounted) return;
        setState(() {
          _items = asMapList(r['items']).map(Record.fromJson).toList();
          _total = r['total'] is num ? (r['total'] as num).toInt() : _items.length;
          _hasMore = r['hasMore'] == true;
          _loading = false;
          _error = null;
          _selected.clear();
        });
      } while (_refetch && mounted);
    } catch (e) {
      if (!mounted) return;
      setState(() {
        _loading = false;
        _error = '$e';
      });
    } finally {
      _fetching = false;
    }
  }

  Future<void> _loadMore() async {
    if (_loadingMore || !_hasMore || _items.isEmpty) return;
    setState(() => _loadingMore = true);
    try {
      final r = asMap(await ref.read(bridgeProvider).invoke('recordList', _args(afterId: _items.last.id)));
      if (!mounted) return;
      final more = asMapList(r['items']).map(Record.fromJson).toList();
      setState(() {
        final seen = _items.map((e) => e.id).toSet();
        _items.addAll(more.where((e) => !seen.contains(e.id)));
        _hasMore = r['hasMore'] == true && more.isNotEmpty;
        _loadingMore = false;
        if (r['total'] is num) _total = (r['total'] as num).toInt();
      });
    } catch (_) {
      if (mounted) setState(() => _loadingMore = false);
    }
  }

  Future<void> _loadStats() async {
    try {
      final r = asMap(await ref.read(bridgeProvider).invoke('recordStats', {}));
      if (!mounted) return;
      final types = <String, int>{};
      asMap(r['byType']).forEach((k, v) => types[k] = v is num ? v.toInt() : 0);
      setState(() {
        _unread = r['unread'] is num ? (r['unread'] as num).toInt() : 0;
        _unreadAudit = r['unreadAudit'] is num ? (r['unreadAudit'] as num).toInt() : _unread;
        _byType = types;
      });
    } catch (_) {
      // Summary strip is best-effort; the list still works.
    }
  }

  Future<void> _loadApps() async {
    if (_appsLoaded) return;
    try {
      final r = asMap(await ref.read(bridgeProvider).invoke('scriptOverview', {}));
      final apps = asMapList(r['apps']);
      final options = <_AppOption>[];
      final labels = <String, String>{};
      final scripts = <String>{};
      for (final a in apps) {
        final pkg = '${a['pkg'] ?? ''}';
        if (pkg.isEmpty) continue;
        final label = '${a['label'] ?? pkg}'.trim().isEmpty ? pkg : '${a['label']}'.trim();
        options.add(_AppOption(pkg, label));
        labels[pkg] = label;
        for (final sc in asMapList(a['scripts'])) {
          final name = '${sc['name'] ?? ''}'.trim();
          if (name.isNotEmpty && sc['generated'] != true) scripts.add(name);
        }
      }
      if (!mounted) return;
      setState(() {
        _appsLoaded = true;
        _appOptions = options;
        _labels = labels;
        _scriptOptions = scripts.toList()..sort();
      });
    } catch (_) {
      if (mounted) setState(() => _appsLoaded = true);
    }
  }

  String _appLabel(String pkg) => _labels[pkg]?.isNotEmpty == true ? _labels[pkg]! : pkg;

  Future<void> _openRecord(Record rec) async {
    if (_selected.isNotEmpty) {
      _toggleSelect(rec);
      return;
    }
    final bridge = ref.read(bridgeProvider);
    var shown = rec;
    if (!rec.read) {
      shown = rec.copyWith(read: true);
      try {
        await bridge.invoke('recordSetState', {'id': rec.id, 'read': true});
      } catch (_) {
        // Opening detail still works even if marking read fails.
      }
    }
    if (!mounted) return;
    await showRecordDetail(context, ref, shown, onChanged: () {
      _load(silent: true);
      _loadStats();
    });
    if (!mounted) return;
    await _load(silent: true);
    await _loadStats();
  }

  void _toggleSelect(Record rec) {
    setState(() {
      if (!_selected.add(rec.id)) _selected.remove(rec.id);
    });
  }

  Future<void> _batchState({bool? read, bool? marked}) async {
    if (_selected.isEmpty) return;
    try {
      await ref.read(bridgeProvider).invoke('recordSetState', {
        'ids': _selected.toList(),
        'read': ?read,
        'marked': ?marked,
      });
      if (!mounted) return;
      showSnack(context, '已更新 ${_selected.length} 条记录');
      setState(() => _selected.clear());
      await _load(silent: true);
      await _loadStats();
    } catch (e) {
      if (mounted) showSnack(context, '操作失败：$e');
    }
  }

  Future<void> _batchDelete() async {
    if (_selected.isEmpty) return;
    final ok = await confirmDialog(context, '删除选中的 ${_selected.length} 条记录？', message: '此操作不可恢复', destructive: true);
    if (!ok) return;
    try {
      await ref.read(bridgeProvider).invoke('recordDelete', {'ids': _selected.toList()});
      if (!mounted) return;
      showSnack(context, '已删除 ${_selected.length} 条记录');
      setState(() => _selected.clear());
      await _load(silent: true);
      await _loadStats();
    } catch (e) {
      if (mounted) showSnack(context, '删除失败：$e');
    }
  }

  Future<void> _clearFiltered() async {
    final ok = await confirmDialog(
      context,
      _filterActive ? '清空当前筛选命中的 $_total 条记录？' : '清空全部 $_total 条记录？',
      message: '只删除当前筛选命中的记录，操作不可恢复；不会影响会话日志。',
      destructive: true,
    );
    if (!ok) return;
    try {
      final r = asMap(await ref.read(bridgeProvider).invoke('recordDelete', _filterArgs()));
      if (!mounted) return;
      showSnack(context, '已清空 ${r['deleted'] ?? 0} 条记录');
      if (_group == 'audit' || _group == 'all') {
        // Keep current group, just reload the filtered scope.
      }
      await _load(silent: true);
      await _loadStats();
    } catch (e) {
      if (mounted) showSnack(context, '清空失败：$e');
    }
  }

  Future<void> _export(String format) async {
    try {
      final r = asMap(await ref.read(bridgeProvider).invoke('recordExport', {
        ..._filterArgs(),
        'format': format,
        'limit': 5000,
        'share': true,
      }));
      if (!mounted) return;
      if (r['shared'] == true) {
        showSnack(context, '已打开分享面板 · ${r['count'] ?? _total} 条 ${format.toUpperCase()}');
        return;
      }
      final content = '${r['content'] ?? ''}';
      if (content.isEmpty) {
        showSnack(context, '当前筛选没有可导出的记录');
        return;
      }
      final err = '${r['shareError'] ?? ''}';
      if (err.isNotEmpty) showSnack(context, '分享失败，已保留文本供复制：$err');
      await showDialog<void>(
        context: context,
        builder: (ctx) => AlertDialog(
          title: Text('导出 $format（${r['count'] ?? 0} 条）'),
          content: SizedBox(width: double.maxFinite, child: MonoBlock(content, maxHeight: 360)),
          actions: [
            TextButton(onPressed: () => Navigator.pop(ctx), child: const Text('关闭')),
            FilledButton.icon(
              icon: const Icon(Icons.copy),
              label: const Text('复制'),
              onPressed: () => copyToClipboard(ctx, content),
            ),
          ],
        ),
      );
    } catch (e) {
      if (mounted) showSnack(context, '导出失败：$e');
    }
  }

  Future<void> _showFilterSheet() async {
    if (!_appsLoaded) await _loadApps();
    if (!mounted) return;
    var pkg = _pkg;
    var script = _script;
    var range = _range;
    var state = _stateFilter;
    final result = await showModalBottomSheet<_AuditFilters>(
      context: context,
      isScrollControlled: true,
      showDragHandle: true,
      builder: (ctx) => StatefulBuilder(
        builder: (ctx, setSheetState) {
          final scheme = Theme.of(ctx).colorScheme;
          final options = [..._appOptions];
          final scripts = [..._scriptOptions];
          for (final p in _items.map((e) => e.pkg).toSet()) {
            if (p.isNotEmpty && !options.any((e) => e.pkg == p)) options.add(_AppOption(p, _appLabel(p)));
          }
          for (final n in _items.map((e) => e.script).toSet()) {
            if (n.isNotEmpty && !scripts.contains(n)) scripts.add(n);
          }
          if (pkg.isNotEmpty && !options.any((e) => e.pkg == pkg)) {
            options.add(_AppOption(pkg, _appLabel(pkg)));
          }
          if (script.isNotEmpty && !scripts.contains(script)) scripts.add(script);
          Widget filterDropdown({
            required IconData icon,
            required String value,
            required List<DropdownMenuItem<String>> items,
            required ValueChanged<String> onChanged,
          }) {
            return Container(
              padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 1),
              decoration: BoxDecoration(
                border: Border.all(color: scheme.outlineVariant),
                borderRadius: BorderRadius.circular(8),
              ),
              child: Row(children: [
                Icon(icon, size: 16, color: scheme.outline),
                const SizedBox(width: 8),
                Expanded(
                  child: DropdownButtonHideUnderline(
                    child: DropdownButton<String>(
                      value: value,
                      isExpanded: true,
                      isDense: true,
                      items: items,
                      onChanged: (v) => onChanged(v ?? ''),
                    ),
                  ),
                ),
              ]),
            );
          }
          return SafeArea(
            child: SingleChildScrollView(
              padding: const EdgeInsets.fromLTRB(16, 0, 16, 16),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  const Text('筛选记录', style: TextStyle(fontSize: 17, fontWeight: FontWeight.w600)),
                  const SizedBox(height: 12),
                  filterDropdown(
                    icon: Icons.apps,
                    value: pkg,
                    items: [
                      const DropdownMenuItem(value: '', child: Text('全部应用')),
                      for (final opt in options)
                        DropdownMenuItem(
                          value: opt.pkg,
                          child: Text('${opt.label} · ${opt.pkg}', overflow: TextOverflow.ellipsis),
                        ),
                    ],
                    onChanged: (v) => setSheetState(() => pkg = v),
                  ),
                  const SizedBox(height: 8),
                  filterDropdown(
                    icon: Icons.code,
                    value: script,
                    items: [
                      const DropdownMenuItem(value: '', child: Text('全部脚本')),
                      for (final name in scripts) DropdownMenuItem(value: name, child: Text(name, overflow: TextOverflow.ellipsis)),
                    ],
                    onChanged: (v) => setSheetState(() => script = v),
                  ),
                  const SizedBox(height: 12),
                  const Text('时间范围', style: TextStyle(fontSize: 12, fontWeight: FontWeight.w600)),
                  const SizedBox(height: 4),
                  Wrap(spacing: 6, runSpacing: 4, children: [
                    for (var i = 0; i < _ranges.length; i++)
                      ChoiceChip(
                        label: Text(_ranges[i].label, style: const TextStyle(fontSize: 12)),
                        selected: range == i,
                        onSelected: (_) => setSheetState(() => range = i),
                      ),
                  ]),
                  const SizedBox(height: 10),
                  const Text('记录状态', style: TextStyle(fontSize: 12, fontWeight: FontWeight.w600)),
                  const SizedBox(height: 4),
                  Wrap(spacing: 6, runSpacing: 4, children: [
                    for (final e in const [('all', '全部'), ('unread', '未读'), ('marked', '已标记')])
                      ChoiceChip(
                        label: Text(e.$2, style: const TextStyle(fontSize: 12)),
                        selected: state == e.$1,
                        onSelected: (_) => setSheetState(() => state = e.$1),
                      ),
                  ]),
                  const SizedBox(height: 16),
                  Row(children: [
                    OutlinedButton(
                      onPressed: () => setSheetState(() {
                        pkg = '';
                        script = '';
                        range = 0;
                        state = 'all';
                      }),
                      child: const Text('重置'),
                    ),
                    const Spacer(),
                    FilledButton(
                      onPressed: () => Navigator.pop(ctx, _AuditFilters(pkg: pkg, script: script, range: range, state: state)),
                      child: const Text('应用筛选'),
                    ),
                  ]),
                ],
              ),
            ),
          );
        },
      ),
    );
    if (result == null || !mounted) return;
    setState(() {
      _pkg = result.pkg;
      _script = result.script;
      _range = result.range;
      _stateFilter = result.state;
    });
    await _load();
  }

  void _resetAllFilters() {
    setState(() {
      _group = 'audit';
      _pkg = '';
      _script = '';
      _range = 0;
      _stateFilter = 'all';
      _searchCtrl.clear();
    });
    _load();
  }

  String _dayKey(int ms) {
    final d = DateTime.fromMillisecondsSinceEpoch(ms);
    return '${d.year}-${d.month.toString().padLeft(2, '0')}-${d.day.toString().padLeft(2, '0')}';
  }

  String _dayLabel(int ms) {
    final d = DateTime.fromMillisecondsSinceEpoch(ms);
    final now = DateTime.now();
    final today = DateTime(now.year, now.month, now.day);
    final day = DateTime(d.year, d.month, d.day);
    final diff = today.difference(day).inDays;
    if (diff == 0) return '今天';
    if (diff == 1) return '昨天';
    return '${d.year}-${d.month.toString().padLeft(2, '0')}-${d.day.toString().padLeft(2, '0')}';
  }

  Map<String, dynamic> _extraOf(Record r) {
    if (r.extra.isEmpty) return const {};
    try {
      final v = jsonDecode(r.extra);
      return v is Map ? Map<String, dynamic>.from(v) : const {};
    } catch (_) {
      return const {};
    }
  }

  Color _typeColor(BuildContext context, String type) {
    final scheme = Theme.of(context).colorScheme;
    switch (type) {
      case 'CRASH':
      case 'ERROR':
        return scheme.error;
      case 'EXIT':
        return Colors.deepOrange;
      case 'HOOK':
        return scheme.primary;
      case 'NET':
        return Colors.teal;
      default:
        if (type.startsWith('EXT_')) return Colors.deepPurple;
        return scheme.outline;
    }
  }

  bool _isAuditType(Record r) => r.type == 'CRASH' || r.type == 'EXIT';

  Widget _summaryCard(BuildContext context, String label, int value, Color color) {
    final scheme = Theme.of(context).colorScheme;
    return Expanded(
      child: Container(
        margin: const EdgeInsets.symmetric(horizontal: 3),
        padding: const EdgeInsets.symmetric(vertical: 6, horizontal: 4),
        decoration: BoxDecoration(
          color: color.withValues(alpha: 0.08),
          borderRadius: BorderRadius.circular(10),
          border: Border.all(color: color.withValues(alpha: 0.14), width: 0.6),
        ),
        child: Column(
          children: [
            Text('$value', style: TextStyle(fontSize: 16, fontWeight: FontWeight.w700, color: color)),
            const SizedBox(height: 1),
            Text(label, style: TextStyle(fontSize: 10, color: scheme.onSurfaceVariant), overflow: TextOverflow.ellipsis),
          ],
        ),
      ),
    );
  }

  Widget _recordCard(BuildContext context, Record r) {
    final scheme = Theme.of(context).colorScheme;
    final selected = _selected.contains(r.id);
    final label = _appLabel(r.pkg);
    final color = _typeColor(context, r.type);
    final extra = _extraOf(r);
    final crashSummary = '${extra['crashSummary'] ?? ''}';
    final reasonName = '${extra['reasonName'] ?? ''}';
    final summary = r.result.isNotEmpty
        ? r.result
        : (crashSummary.isNotEmpty ? crashSummary : (r.params.isNotEmpty ? r.params : r.stack.split('\n').firstWhere((e) => e.trim().isNotEmpty, orElse: () => '')));
    final audit = _isAuditType(r);
    return Card(
      margin: const EdgeInsets.symmetric(horizontal: 12, vertical: 4),
      color: selected ? scheme.primaryContainer.withValues(alpha: 0.28) : null,
      child: InkWell(
        borderRadius: BorderRadius.circular(12),
        onTap: () => _openRecord(r),
        onLongPress: () => _toggleSelect(r),
        child: Padding(
          padding: const EdgeInsets.fromLTRB(8, 8, 10, 8),
          child: Row(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              if (_selected.isNotEmpty)
                Checkbox(
                  value: selected,
                  onChanged: (_) => _toggleSelect(r),
                  visualDensity: VisualDensity.compact,
                )
              else
                Padding(
                  padding: const EdgeInsets.only(right: 4, top: 2),
                  child: AppIcon(icon: '', label: label, size: 34, cacheKey: r.pkg),
                ),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Row(children: [
                      Pill(label: r.type, color: color),
                      if (r.subType.isNotEmpty)
                        Padding(
                          padding: const EdgeInsets.only(left: 4),
                          child: ConstrainedBox(
                            constraints: const BoxConstraints(maxWidth: 130),
                            child: Pill(label: r.subType, color: scheme.secondary),
                          ),
                        ),
                      const Spacer(),
                      if (r.marked) Icon(Icons.bookmark, size: 14, color: Colors.orange.shade700),
                      if (!r.read)
                        Padding(
                          padding: const EdgeInsets.only(left: 5),
                          child: Container(width: 7, height: 7, decoration: BoxDecoration(color: color, shape: BoxShape.circle)),
                        ),
                      const SizedBox(width: 5),
                      Text(formatTime(r.time), style: TextStyle(fontSize: 10, color: scheme.outline)),
                    ]),
                    const SizedBox(height: 4),
                    Text(label, maxLines: 1, overflow: TextOverflow.ellipsis, style: const TextStyle(fontSize: 13, fontWeight: FontWeight.w600)),
                    Text(r.pkg, maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(fontSize: 10, color: scheme.outline)),
                    if (r.title != r.type) ...[
                      const SizedBox(height: 3),
                      Text(r.title, maxLines: 1, overflow: TextOverflow.ellipsis, style: const TextStyle(fontFamily: 'monospace', fontSize: 11.5)),
                    ],
                    if (summary.isNotEmpty) ...[
                      const SizedBox(height: 3),
                      Text(
                        summary,
                        maxLines: audit ? 3 : 2,
                        overflow: TextOverflow.ellipsis,
                        style: TextStyle(fontSize: 11.5, color: audit ? color : scheme.onSurfaceVariant, height: 1.25),
                      ),
                    ],
                    if (audit) ...[
                      const SizedBox(height: 6),
                      Row(children: [
                        if (reasonName.isNotEmpty)
                          Expanded(child: Text(reasonName, maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(fontSize: 10, color: scheme.outline))),
                        if (reasonName.isEmpty) const Spacer(),
                        TextButton.icon(
                          style: TextButton.styleFrom(
                            visualDensity: VisualDensity.compact,
                            padding: const EdgeInsets.symmetric(horizontal: 6),
                            minimumSize: const Size(0, 28),
                          ),
                          icon: const Icon(Icons.article_outlined, size: 15),
                          label: const Text('查看会话日志', style: TextStyle(fontSize: 11)),
                          onPressed: () => context.push(
                            '/app/${Uri.encodeComponent(r.pkg)}?tab=logs&crashRecordId=${r.id}',
                          ),
                        ),
                      ]),
                    ] else if (r.script.isNotEmpty || r.pid > 0) ...[
                      const SizedBox(height: 4),
                      Text(
                        [if (r.script.isNotEmpty) '脚本 ${r.script}', if (r.pid > 0) 'PID ${r.pid}'].join(' · '),
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: TextStyle(fontSize: 10, color: scheme.outline),
                      ),
                    ],
                  ],
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _body(BuildContext context) {
    final s = ref.watch(stringsProvider);
    final scheme = Theme.of(context).colorScheme;
    if (_loading) return const Center(child: CircularProgressIndicator());
    if (_error != null) {
      return EmptyState(
        icon: Icons.error_outline,
        title: s.failed,
        subtitle: _error!,
        actionLabel: '重试',
        onAction: _load,
      );
    }
    if (_items.isEmpty) {
      return EmptyState(
        icon: Icons.fact_check_outlined,
        title: _filterActive || _group != 'audit' ? '当前筛选条件下暂无记录' : '暂无需要关注的异常记录',
        subtitle: _filterActive || _group != 'audit'
            ? '可以重置筛选或切换到“全部”查看所有记录'
            : '开启应用并运行 Hook/脚本后，CRASH、EXIT、ERROR 会汇总到这里；点击“全部”可查看普通记录',
        actionLabel: (_filterActive || _group != 'audit') ? '重置筛选' : null,
        onAction: (_filterActive || _group != 'audit') ? _resetAllFilters : null,
      );
    }
    final rows = <_AuditRow>[];
    String? lastKey;
    for (final r in _items) {
      final key = _dayKey(r.time);
      if (key != lastKey) {
        lastKey = key;
        rows.add(_AuditRow.header(_dayLabel(r.time)));
      }
      rows.add(_AuditRow.item(r));
    }
    return RefreshIndicator(
      onRefresh: () async {
        await _load(silent: true);
        await _loadStats();
      },
      child: ListView.builder(
        controller: _scroll,
        padding: const EdgeInsets.only(bottom: 32),
        itemCount: rows.length + (_loadingMore ? 1 : 0),
        itemBuilder: (ctx, i) {
          if (i >= rows.length) {
            return const Padding(padding: EdgeInsets.all(16), child: Center(child: CircularProgressIndicator()));
          }
          final row = rows[i];
          if (row.record == null) {
            return Padding(
              padding: const EdgeInsets.fromLTRB(14, 10, 14, 4),
              child: Row(children: [
                Icon(Icons.calendar_today_outlined, size: 13, color: scheme.outline),
                const SizedBox(width: 5),
                Text(row.label ?? '', style: TextStyle(fontSize: 11, fontWeight: FontWeight.w600, color: scheme.outline)),
                const SizedBox(width: 8),
                Expanded(child: Divider(color: scheme.outlineVariant.withValues(alpha: 0.6))),
              ]),
            );
          }
          return _recordCard(context, row.record!);
        },
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Scaffold(
      appBar: AppBar(
        title: const Text('全局审计'),
        actions: [
          IconButton(icon: const Icon(Icons.refresh), tooltip: '刷新', onPressed: () {
            _load(silent: true);
            _loadStats();
          }),
          PopupMenuButton<String>(
            tooltip: '导出与清理',
            icon: const Icon(Icons.more_vert),
            onSelected: (v) {
              if (v == 'json' || v == 'jsonl') _export(v);
              if (v == 'clear') _clearFiltered();
            },
            itemBuilder: (ctx) => [
              const PopupMenuItem(
                value: 'json',
                child: ListTile(leading: Icon(Icons.data_object), title: Text('导出 JSON（当前筛选）…')),
              ),
              const PopupMenuItem(
                value: 'jsonl',
                child: ListTile(leading: Icon(Icons.format_list_bulleted), title: Text('导出 JSONL（当前筛选）…')),
              ),
              const PopupMenuDivider(),
              PopupMenuItem(
                value: 'clear',
                child: ListTile(
                  leading: Icon(Icons.delete_sweep_outlined, color: scheme.error),
                  title: Text(_filterActive ? '清空当前筛选记录…' : '清空全部记录…'),
                ),
              ),
            ],
          ),
        ],
      ),
      body: Column(
        children: [
          Padding(
            padding: const EdgeInsets.fromLTRB(12, 8, 12, 4),
            child: Row(children: [
              _summaryCard(context, '未读', _unreadAudit, scheme.error),
              _summaryCard(context, 'CRASH', _byType['CRASH'] ?? 0, scheme.error),
              _summaryCard(context, 'EXIT', _byType['EXIT'] ?? 0, Colors.deepOrange),
              _summaryCard(context, 'ERROR', _byType['ERROR'] ?? 0, Colors.amber.shade800),
            ]),
          ),
          SizedBox(
            height: 38,
            child: ListView(
              scrollDirection: Axis.horizontal,
              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 2),
              children: [
                for (final g in _groups)
                  Padding(
                    padding: const EdgeInsets.only(right: 6),
                    child: ChoiceChip(
                      label: Text('${g['label']}', style: const TextStyle(fontSize: 11)),
                      visualDensity: VisualDensity.compact,
                      materialTapTargetSize: MaterialTapTargetSize.shrinkWrap,
                      selected: _group == g['id'],
                      onSelected: (_) {
                        if (_group == g['id']) return;
                        setState(() {
                          _group = '${g['id']}';
                          _selected.clear();
                        });
                        _load();
                      },
                    ),
                  ),
              ],
            ),
          ),
          Padding(
            padding: const EdgeInsets.fromLTRB(12, 2, 6, 2),
            child: Row(children: [
              Expanded(
                child: TextField(
                  controller: _searchCtrl,
                  textInputAction: TextInputAction.search,
                  decoration: InputDecoration(
                    hintText: '搜索类名 / 方法 / 结果 / 错误信息',
                    prefixIcon: const Icon(Icons.search, size: 18),
                    suffixIcon: _searchCtrl.text.isEmpty
                        ? null
                        : IconButton(
                            icon: const Icon(Icons.clear, size: 16),
                            onPressed: () {
                              _searchCtrl.clear();
                              _load();
                            },
                          ),
                    contentPadding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
                    isDense: true,
                  ),
                  onChanged: (_) {
                    setState(() {});
                    _debounce?.cancel();
                    _debounce = Timer(const Duration(milliseconds: 350), () {
                      if (mounted) _load();
                    });
                  },
                  onSubmitted: (_) => _load(),
                ),
              ),
              IconButton(
                tooltip: '高级筛选',
                icon: Badge(
                  isLabelVisible: _advancedFilterCount > 0,
                  label: Text('$_advancedFilterCount'),
                  child: const Icon(Icons.tune),
                ),
                onPressed: _showFilterSheet,
              ),
            ]),
          ),
          Padding(
            padding: const EdgeInsets.fromLTRB(12, 0, 12, 2),
            child: Row(children: [
              Text(
                '$_total 条记录 · 已加载 ${_items.length}${_filterActive || _group != 'all' ? ' · 已筛选' : ''}',
                style: TextStyle(fontSize: 11, color: scheme.outline),
              ),
              if (_filterActive || _group != 'audit')
                TextButton(
                  style: TextButton.styleFrom(
                    visualDensity: VisualDensity.compact,
                    padding: const EdgeInsets.symmetric(horizontal: 6),
                    minimumSize: const Size(0, 24),
                  ),
                  onPressed: _resetAllFilters,
                  child: const Text('重置', style: TextStyle(fontSize: 11)),
                ),
              const Spacer(),
              if (_pkg.isNotEmpty)
                Flexible(
                  child: Text(
                    [
                      _appLabel(_pkg),
                      if (_script.isNotEmpty) _script,
                      if (_range != 0) _ranges[_range].label,
                      if (_stateFilter == 'unread') '未读',
                      if (_stateFilter == 'marked') '已标记',
                    ].join(' · '),
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(fontSize: 10, color: scheme.primary),
                  ),
                ),
            ]),
          ),
          if (_selected.isNotEmpty)
            Material(
              color: scheme.primaryContainer,
              child: Padding(
                padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 2),
                child: Row(children: [
                  Text('已选 ${_selected.length} 条', style: TextStyle(fontSize: 12, fontWeight: FontWeight.w600, color: scheme.onPrimaryContainer)),
                  const Spacer(),
                  IconButton(
                    tooltip: '标为已读',
                    visualDensity: VisualDensity.compact,
                    icon: Icon(Icons.done_all, size: 19, color: scheme.onPrimaryContainer),
                    onPressed: () => _batchState(read: true),
                  ),
                  IconButton(
                    tooltip: '添加标记',
                    visualDensity: VisualDensity.compact,
                    icon: Icon(Icons.bookmark_add_outlined, size: 19, color: scheme.onPrimaryContainer),
                    onPressed: () => _batchState(marked: true),
                  ),
                  IconButton(
                    tooltip: '删除所选',
                    visualDensity: VisualDensity.compact,
                    icon: Icon(Icons.delete_outline, size: 19, color: scheme.error),
                    onPressed: _batchDelete,
                  ),
                  IconButton(
                    tooltip: '取消选择',
                    visualDensity: VisualDensity.compact,
                    icon: Icon(Icons.close, size: 19, color: scheme.onPrimaryContainer),
                    onPressed: () => setState(() => _selected.clear()),
                  ),
                ]),
              ),
            ),
          Expanded(child: _body(context)),
        ],
      ),
    );
  }
}
