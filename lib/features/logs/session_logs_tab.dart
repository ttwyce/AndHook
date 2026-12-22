import 'dart:async';

import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:material_ui/material_ui.dart';

import '../../core/bridge/core_bridge.dart';
import '../../core/models/models.dart';
import '../../core/state/providers.dart';
import '../../core/theme.dart';
import '../../core/widgets/common.dart';
import 'log_styles.dart';
import 'log_widgets.dart';

/// Session-oriented, leveled log viewer for one app (App detail → Logs tab).
class SessionLogsTab extends ConsumerStatefulWidget {
  const SessionLogsTab({
    super.key,
    required this.pkg,
    required this.active,
    this.initialScriptFilter = '',
    this.initialCrashRecordId = 0,
    this.scriptNames = const [],
  });

  final String pkg;
  final bool active;
  final String initialScriptFilter;
  final int initialCrashRecordId;
  final List<String> scriptNames;

  @override
  ConsumerState<SessionLogsTab> createState() => SessionLogsTabState();
}

class _SessionAction {
  const _SessionAction.select(this.sessionId) : export = null, delete = null;
  const _SessionAction.export(this.export) : sessionId = -1, delete = null;
  const _SessionAction.remove(this.delete) : sessionId = -1, export = null;
  final int sessionId;
  final LogSession? export;
  final LogSession? delete;
}

class SessionLogsTabState extends ConsumerState<SessionLogsTab> {
  static const _pageSize = 200;

  final _scroll = ScrollController();
  final _searchCtrl = TextEditingController();
  final _searchFocus = FocusNode();
  final List<LogSession> _sessions = [];
  List<LogLine> _logs = [];
  int? _sessionFilter;
  String _scriptFilter = '';
  String _sourceFilter = '';
  String _levelFilter = '';
  String _keyword = '';
  bool _follow = true;
  bool _loading = false;
  bool _loadingMore = false;
  bool _hasMore = false;
  int _total = 0;
  int _unseen = 0;
  int _generation = 0;
  bool _selectionInitialized = false;
  bool _toolbarCollapsed = false;
  String? _error;
  Timer? _debounce;
  StreamSubscription<Map<String, dynamic>>? _sub;

  bool get _filterActive =>
      _scriptFilter.isNotEmpty ||
      _sourceFilter.isNotEmpty ||
      _levelFilter.isNotEmpty ||
      _keyword.trim().isNotEmpty;

  @override
  void initState() {
    super.initState();
    _scriptFilter = widget.initialScriptFilter;
    _scroll.addListener(_onScroll);
    _sub = ref.read(bridgeProvider).events.listen(_onEvent);
    if (widget.active) {
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted) _refresh();
      });
    }
  }

  @override
  void didUpdateWidget(covariant SessionLogsTab oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.initialScriptFilter != oldWidget.initialScriptFilter &&
        widget.initialScriptFilter != _scriptFilter) {
      _scriptFilter = widget.initialScriptFilter;
      _levelFilter = '';
      if (widget.active) _refresh();
    }
    if (!oldWidget.active && widget.active) {
      _toolbarCollapsed = false;
      _refresh(showLoading: !_loading && _sessions.isEmpty && _logs.isEmpty);
    }
  }

  @override
  void dispose() {
    _debounce?.cancel();
    _sub?.cancel();
    _scroll.dispose();
    _searchCtrl.dispose();
    _searchFocus.dispose();
    super.dispose();
  }

  void _onScroll() {
    if (!_scroll.hasClients) return;
    if (_scroll.position.pixels >= _scroll.position.maxScrollExtent - 280) {
      _loadMore();
    }
  }

  void _onEvent(Map<String, dynamic> ev) {
    if (!widget.active || ev['type'] != 'log') return;
    final data = ev['data'];
    if (data is! Map) return;
    if ('${data['pkg'] ?? ''}' != widget.pkg) return;
    if (_follow) {
      _debounce?.cancel();
      _debounce = Timer(const Duration(milliseconds: 250), () {
        if (mounted && widget.active) _refresh(showLoading: false);
      });
    } else if (mounted) {
      setState(() => _unseen += 1);
    }
  }

  void applyScriptFilter(String name) {
    setState(() {
      _scriptFilter = name;
      _levelFilter = '';
    });
    if (widget.active) _refresh();
  }

  Future<void> refresh() => _refresh(showLoading: false);

  Map<String, dynamic> _filterArgs({int limit = _pageSize, int? beforeId}) => {
        'pkg': widget.pkg,
        'limit': limit,
        if (_sessionFilter != null) 'sessionId': _sessionFilter,
        if (_scriptFilter.isNotEmpty) 'script': _scriptFilter,
        if (_sourceFilter.isNotEmpty) 'source': _sourceFilter,
        if (_levelFilter.isNotEmpty) 'level': _levelFilter,
        'keyword': ?(_keyword.trim().isEmpty ? null : _keyword.trim()),
        'beforeId': ?beforeId,
      };

  Map<String, dynamic> _filterArgsNoPaging() => {
        'pkg': widget.pkg,
        if (_sessionFilter != null) 'sessionId': _sessionFilter,
        if (_scriptFilter.isNotEmpty) 'script': _scriptFilter,
        if (_sourceFilter.isNotEmpty) 'source': _sourceFilter,
        if (_levelFilter.isNotEmpty) 'level': _levelFilter,
        'keyword': ?(_keyword.trim().isEmpty ? null : _keyword.trim()),
      };

  Future<void> _refresh({bool showLoading = true}) async {
    final gen = ++_generation;
    if (showLoading && mounted) {
      setState(() {
        _loading = true;
        _error = null;
      });
    }
    try {
      final bridge = ref.read(bridgeProvider);
      final sr = asMap(await bridge.invoke('logSessions', {'pkg': widget.pkg, 'limit': 100}));
      if (!mounted || gen != _generation) return;
      final sessions = asMapList(sr['sessions']).map(LogSession.fromJson).toList();
      _sessions
        ..clear()
        ..addAll(sessions);
      if (!_selectionInitialized) {
        _selectionInitialized = true;
        final crashMatch = widget.initialCrashRecordId > 0
            ? sessions.where((s) => s.crashRecordId == widget.initialCrashRecordId).firstOrNull
            : null;
        final active = sessions.where((s) => s.active).firstOrNull;
        _sessionFilter = crashMatch?.id ?? active?.id;
      } else if (_sessionFilter != null && !sessions.any((s) => s.id == _sessionFilter)) {
        _sessionFilter = null;
      }
      final lr = asMap(await bridge.invoke('logList', _filterArgs()));
      if (!mounted || gen != _generation) return;
      final items = asMapList(lr['items']).map(LogLine.fromJson).toList();
      setState(() {
        _logs = items;
        _total = lr['total'] is num ? (lr['total'] as num).toInt() : items.length;
        _hasMore = lr['hasMore'] == true;
        _loading = false;
        _error = null;
        _unseen = 0;
      });
    } catch (e) {
      if (!mounted || gen != _generation) return;
      setState(() {
        _loading = false;
        _error = '$e';
      });
    }
  }

  Future<void> _loadMore() async {
    if (_loading || _loadingMore || !_hasMore || _logs.isEmpty) return;
    _loadingMore = true;
    final gen = _generation;
    final beforeId = _logs.last.id;
    try {
      final r = asMap(await ref.read(bridgeProvider).invoke(
            'logList',
            _filterArgs(beforeId: beforeId),
          ));
      if (!mounted || gen != _generation) return;
      final existing = _logs.map((e) => e.id).toSet();
      final more = asMapList(r['items'])
          .map(LogLine.fromJson)
          .where((e) => !existing.contains(e.id))
          .toList();
      setState(() {
        _logs = [..._logs, ...more];
        _total = r['total'] is num ? (r['total'] as num).toInt() : _total;
        _hasMore = r['hasMore'] == true && more.isNotEmpty;
      });
    } catch (_) {
      // Keep the loaded page; the user can pull to refresh.
    } finally {
      _loadingMore = false;
    }
  }

  Future<void> _selectSession(int? id) async {
    setState(() {
      _sessionFilter = id;
      _unseen = 0;
    });
    await _refresh();
  }

  // ---- filters --------------------------------------------------------------

  void _setLevel(String level) {
    setState(() => _levelFilter = _levelFilter == level ? '' : level);
    _refresh(showLoading: false);
  }

  void _submitKeyword(String value) {
    setState(() => _keyword = value.trim());
    _refresh(showLoading: false);
  }

  void _resetFilters() {
    setState(() {
      _scriptFilter = '';
      _sourceFilter = '';
      _levelFilter = '';
      _keyword = '';
      _searchCtrl.clear();
    });
    _refresh(showLoading: false);
  }

  Future<void> _showFilterSheet() async {
    var script = _scriptFilter;
    var source = _sourceFilter;
    final kwCtrl = TextEditingController(text: _keyword);
    final scripts = <String>{
      ...widget.scriptNames,
      ..._sessions.expand((s) => s.scripts),
      ..._logs.map((e) => e.script).where((e) => e.isNotEmpty),
      if (_scriptFilter.isNotEmpty) _scriptFilter,
    }.toList()
      ..sort();
    final applied = await showModalBottomSheet<bool>(
      context: context,
      isScrollControlled: true,
      builder: (sheetCtx) => Padding(
        padding: EdgeInsets.only(bottom: MediaQuery.of(sheetCtx).viewInsets.bottom),
        child: StatefulBuilder(
          builder: (ctx, setSheet) => SafeArea(
            child: SingleChildScrollView(
              padding: const EdgeInsets.fromLTRB(16, 12, 16, 16),
              child: Column(
                mainAxisSize: MainAxisSize.min,
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Row(children: [
                    Text('筛选日志', style: Theme.of(ctx).textTheme.titleMedium),
                    const Spacer(),
                    TextButton(
                      onPressed: () => setSheet(() {
                        script = '';
                        source = '';
                        kwCtrl.clear();
                      }),
                      child: const Text('重置'),
                    ),
                  ]),
                  const SizedBox(height: 6),
                  Text('脚本', style: Theme.of(ctx).textTheme.labelMedium),
                  const SizedBox(height: 4),
                  Wrap(spacing: 6, runSpacing: 4, children: [
                    ChoiceChip(
                      label: const Text('全部脚本', style: TextStyle(fontSize: 12)),
                      visualDensity: VisualDensity.compact,
                      selected: script.isEmpty,
                      onSelected: (_) => setSheet(() => script = ''),
                    ),
                    for (final name in scripts)
                      ChoiceChip(
                        label: Text(name, style: const TextStyle(fontSize: 12)),
                        visualDensity: VisualDensity.compact,
                        selected: script == name,
                        onSelected: (_) => setSheet(() => script = name),
                      ),
                  ]),
                  const SizedBox(height: 12),
                  Text('来源', style: Theme.of(ctx).textTheme.labelMedium),
                  const SizedBox(height: 4),
                  Wrap(spacing: 6, children: [
                    for (final entry in const [('', '全部来源'), ('session', '会话'), ('script', '脚本'), ('engine', '引擎')])
                      ChoiceChip(
                        label: Text(entry.$2, style: const TextStyle(fontSize: 12)),
                        visualDensity: VisualDensity.compact,
                        selected: source == entry.$1,
                        onSelected: (_) => setSheet(() => source = entry.$1),
                      ),
                  ]),
                  const SizedBox(height: 12),
                  TextField(
                    controller: kwCtrl,
                    decoration: const InputDecoration(
                      labelText: '关键字',
                      hintText: '匹配日志消息、脚本名或 extra',
                      prefixIcon: Icon(Icons.search, size: 18),
                    ),
                  ),
                  const SizedBox(height: 14),
                  Row(children: [
                    Expanded(child: OutlinedButton(onPressed: () => Navigator.pop(sheetCtx), child: const Text('取消'))),
                    const SizedBox(width: 10),
                    Expanded(
                      child: FilledButton(
                        onPressed: () {
                          setState(() {
                            _scriptFilter = script;
                            _sourceFilter = source;
                            _keyword = kwCtrl.text.trim();
                            _searchCtrl.text = _keyword;
                          });
                          Navigator.pop(sheetCtx, true);
                        },
                        child: const Text('应用'),
                      ),
                    ),
                  ]),
                ],
              ),
            ),
          ),
        ),
      ),
    );
    kwCtrl.dispose();
    if (applied == true && mounted) await _refresh(showLoading: false);
  }

  // ---- session sheet & actions ---------------------------------------------

  Future<void> _showSessionSheet() async {
    final action = await showModalBottomSheet<_SessionAction>(
      context: context,
      isScrollControlled: true,
      builder: (sheetCtx) => SafeArea(
        child: SizedBox(
          height: MediaQuery.of(sheetCtx).size.height * 0.72,
          child: Column(
            children: [
              Padding(
                padding: const EdgeInsets.fromLTRB(16, 12, 8, 4),
                child: Row(children: [
                  Text('选择会话日志', style: Theme.of(sheetCtx).textTheme.titleMedium),
                  const Spacer(),
                  IconButton(icon: const Icon(Icons.close), onPressed: () => Navigator.pop(sheetCtx)),
                ]),
              ),
              const Divider(height: 1),
              Expanded(
                child: ListView(
                  children: [
                    ListTile(
                      dense: true,
                      leading: Icon(
                        _sessionFilter == null ? Icons.radio_button_checked : Icons.radio_button_off,
                        size: 20,
                      ),
                      title: const Text('全部会话'),
                      subtitle: Text('${_sessions.length} 个会话 · 按时间显示所有日志'),
                      onTap: () => Navigator.pop(sheetCtx, const _SessionAction.select(-1)),
                    ),
                    const Divider(height: 1),
                    if (_sessions.isEmpty)
                      const Padding(
                        padding: EdgeInsets.all(24),
                        child: Center(child: Text('暂无会话记录')),
                      ),
                    for (final session in _sessions)
                      ListTile(
                        dense: true,
                        leading: Icon(
                          session.active ? Icons.radio_button_checked : Icons.radio_button_off,
                          size: 20,
                          color: session.active ? Colors.green : null,
                        ),
                        title: Row(children: [
                          Flexible(child: Text(_sessionTitle(session), overflow: TextOverflow.ellipsis)),
                          if (session.active)
                            const Padding(
                              padding: EdgeInsets.only(left: 6),
                              child: Pill(label: '运行中', color: Colors.green),
                            ),
                        ]),
                        subtitle: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            const SizedBox(height: 2),
                            Text(_sessionMeta(session), style: const TextStyle(fontSize: 11)),
                            const SizedBox(height: 3),
                            _SessionCounts(session: session),
                          ],
                        ),
                        trailing: PopupMenuButton<String>(
                          tooltip: '会话操作',
                          onSelected: (v) {
                            if (v == 'export') {
                              Navigator.pop(sheetCtx, _SessionAction.export(session));
                            } else if (v == 'delete') {
                              Navigator.pop(sheetCtx, _SessionAction.remove(session));
                            }
                          },
                          itemBuilder: (_) => [
                            const PopupMenuItem(value: 'export', child: Text('导出会话日志…')),
                            PopupMenuItem(
                              value: 'delete',
                              enabled: !session.active,
                              child: Text(session.active ? '当前会话运行中，不能删除会话' : '删除会话日志…'),
                            ),
                          ],
                        ),
                        onTap: () => Navigator.pop(sheetCtx, _SessionAction.select(session.id)),
                      ),
                  ],
                ),
              ),
            ],
          ),
        ),
      ),
    );
    if (action == null || !mounted) return;
    if (action.export != null) {
      await _chooseAndExport(sessionId: action.export!.id, label: _sessionTitle(action.export!));
    } else if (action.delete != null) {
      await _deleteSession(action.delete!);
    } else {
      await _selectSession(action.sessionId < 0 ? null : action.sessionId);
    }
  }

  String _sessionTitle(LogSession s) => s.legacy ? '历史日志（未关联会话）' : '会话 #${s.id}';

  String _sessionMeta(LogSession s) {
    final parts = <String>[];
    if (s.pid > 0) parts.add('PID ${s.pid}');
    if (s.processName.isNotEmpty) parts.add(s.processName);
    if (s.startedAt > 0) parts.add(formatTime(s.startedAt));
    if (s.durationMs != null) parts.add('时长 ${formatDuration(s.durationMs)}');
    if (s.active) {
      parts.add('运行中');
    } else if (s.endType.isNotEmpty) {
      parts.add(s.endType + (s.endReason.isNotEmpty ? ' · ${s.endReason}' : ''));
    }
    parts.add('${s.total} 条');
    return parts.join(' · ');
  }

  Future<void> _deleteSession(LogSession s) async {
    if (s.active) {
      if (mounted) showSnack(context, '当前会话仍在运行，请使用“清空当前会话日志”');
      return;
    }
    if (s.legacy) {
      final ok = await confirmDialog(
        context,
        '删除历史日志（未关联会话）的 ${s.total} 条日志？\n不会删除记录中心的 CRASH/EXIT 审计记录。',
        destructive: true,
      );
      if (!ok) return;
      await _invokeDelete({'pkg': widget.pkg, 'sessionId': 0});
      return;
    }
    final ok = await confirmDialog(
      context,
      '删除会话 #${s.id} 及其 ${s.total} 条日志？\n不会删除记录中心的 CRASH/EXIT 审计记录。',
      destructive: true,
    );
    if (!ok) return;
    try {
      if (s.legacy) {
        await ref.read(bridgeProvider).invoke('logDelete', {'pkg': widget.pkg, 'sessionId': 0});
      } else {
        await ref.read(bridgeProvider).invoke('logSessionDelete', {'pkg': widget.pkg, 'sessionId': s.id});
      }
      if (!mounted) return;
      showSnack(context, s.legacy ? '已删除历史日志' : '已删除会话 #${s.id}');
      if (_sessionFilter == s.id) _sessionFilter = null;
      await _refresh(showLoading: false);
    } catch (e) {
      if (mounted) showSnack(context, '删除失败：$e');
    }
  }

  Future<void> _confirmClearSession() async {
    final sid = _sessionFilter;
    if (sid == null) return;
    final label = sid == 0 ? '历史日志（未关联会话）' : '会话 #$sid';
    final ok = await confirmDialog(
      context,
      '清空$label 的 $_total 条日志？\n不会删除记录中心的 CRASH/EXIT 审计记录。',
      destructive: true,
    );
    if (!ok) return;
    await _invokeDelete({'pkg': widget.pkg, 'sessionId': sid});
  }

  Future<void> _confirmDeleteFiltered() async {
    if (!_filterActive) return;
    final ok = await confirmDialog(
      context,
      '删除当前筛选条件下的 $_total 条日志？\n只删除当前筛选命中的日志，不影响 CRASH/EXIT 审计记录。',
      destructive: true,
    );
    if (!ok) return;
    await _invokeDelete(_filterArgsNoPaging());
  }

  Future<void> _confirmClearApp() async {
    final ok = await confirmDialog(
      context,
      '清空本应用的全部日志和已结束会话？\n当前正在运行的会话会保留，不影响其他应用，也不会删除记录中心的 CRASH/EXIT 审计记录。',
      destructive: true,
    );
    if (!ok) return;
    try {
      await ref.read(bridgeProvider).invoke('clearLogs', {'pkg': widget.pkg});
      if (!mounted) return;
      showSnack(context, '已清空本应用日志和已结束会话');
      setState(() {
        _sessionFilter = null;
        _selectionInitialized = true;
      });
      await _refresh(showLoading: false);
    } catch (e) {
      if (mounted) showSnack(context, '清空失败：$e');
    }
  }

  Future<void> _invokeDelete(Map<String, dynamic> args) async {
    try {
      final r = asMap(await ref.read(bridgeProvider).invoke('logDelete', args));
      if (!mounted) return;
      showSnack(context, '已删除 ${r['deleted'] ?? 0} 条日志');
      await _refresh(showLoading: false);
    } catch (e) {
      if (mounted) showSnack(context, '删除失败：$e');
    }
  }

  // ---- export ---------------------------------------------------------------

  Future<void> _chooseAndExport({int? sessionId, bool filtered = false, required String label}) async {
    final format = await showDialog<String>(
      context: context,
      builder: (ctx) => SimpleDialog(
        title: Text('导出：$label'),
        children: [
          SimpleDialogOption(
            onPressed: () => Navigator.pop(ctx, 'txt'),
            child: const ListTile(
              dense: true,
              leading: Icon(Icons.description_outlined),
              title: Text('TXT 文本日志'),
              subtitle: Text('按时间顺序，便于阅读和粘贴'),
            ),
          ),
          SimpleDialogOption(
            onPressed: () => Navigator.pop(ctx, 'jsonl'),
            child: const ListTile(
              dense: true,
              leading: Icon(Icons.data_object),
              title: Text('JSONL 结构化日志'),
              subtitle: Text('每行一条 JSON，便于脚本处理'),
            ),
          ),
        ],
      ),
    );
    if (format == null || !mounted) return;
    final args = <String, dynamic>{
      'pkg': widget.pkg,
      'format': format,
      'share': true,
      'sessionId': ?sessionId,
    };
    if (filtered) {
      final filters = _filterArgsNoPaging()..remove('pkg');
      args.addAll(filters);
    }
    try {
      final r = asMap(await ref.read(bridgeProvider).invoke('logExport', args));
      if (!mounted) return;
      final shared = r['shared'] == true;
      final name = '${r['name'] ?? 'andhook-logs.$format'}';
      final content = '${r['content'] ?? ''}';
      if (shared) {
        showSnack(context, '已打开分享面板：$name');
      } else {
        await showDialog<void>(
          context: context,
          builder: (ctx) => AlertDialog(
            title: Text('日志已导出：$name'),
            content: SizedBox(width: double.maxFinite, child: MonoBlock(content, maxHeight: 380)),
            actions: [
              TextButton(onPressed: () => Navigator.pop(ctx), child: const Text('关闭')),
              FilledButton.icon(
                icon: const Icon(Icons.copy, size: 18),
                label: const Text('复制全部'),
                onPressed: () async {
                  await Clipboard.setData(ClipboardData(text: content));
                  if (ctx.mounted) showSnack(ctx, '已复制');
                },
              ),
            ],
          ),
        );
      }
    } catch (e) {
      if (mounted) showSnack(context, '导出失败：$e');
    }
  }

  // ---- log detail -----------------------------------------------------------

  Future<void> _showLogDetail(LogLine log) async {
    final scheme = Theme.of(context).colorScheme;
    await showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      builder: (ctx) {
        final source = log.source == 'script' && log.script.isNotEmpty
            ? '脚本 · ${log.script}'
            : logSourceLabel(log.source);
        final full = log.extra.isEmpty ? log.message : '${log.message}\n\n--- extra ---\n${log.extra}';
        return SafeArea(
          child: ConstrainedBox(
            constraints: BoxConstraints(maxHeight: MediaQuery.of(ctx).size.height * 0.78),
            child: SingleChildScrollView(
              padding: const EdgeInsets.fromLTRB(16, 12, 16, 16),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                mainAxisSize: MainAxisSize.min,
                children: [
                  Row(children: [
                    LogLevelBadge(level: log.level),
                    const SizedBox(width: 8),
                    Text(source, style: TextStyle(color: scheme.onSurfaceVariant, fontSize: 12)),
                    const Spacer(),
                    IconButton(icon: const Icon(Icons.close), onPressed: () => Navigator.pop(ctx)),
                  ]),
                  Wrap(spacing: 10, runSpacing: 4, children: [
                    Text(formatTimeMs(log.ts), style: TextStyle(fontSize: 11, color: scheme.outline, fontFamily: 'monospace')),
                    if (log.sessionId > 0) Text('会话 #${log.sessionId}', style: const TextStyle(fontSize: 11)),
                    if (log.pid > 0) Text('PID ${log.pid}', style: const TextStyle(fontSize: 11)),
                  ]),
                  const SizedBox(height: 10),
                  MonoBlock(full, maxHeight: 360),
                  const SizedBox(height: 12),
                  SizedBox(
                    width: double.infinity,
                    child: FilledButton.icon(
                      icon: const Icon(Icons.copy, size: 18),
                      label: const Text('复制日志'),
                      onPressed: () async {
                        await Clipboard.setData(ClipboardData(text: full));
                        if (ctx.mounted) showSnack(ctx, '已复制');
                      },
                    ),
                  ),
                ],
              ),
            ),
          ),
        );
      },
    );
  }

  // ---- build ----------------------------------------------------------------

  LogSession? get _activeSession =>
      _sessions.where((s) => s.active).firstOrNull;

  LogSession? get _selectedSession {
    if (_sessionFilter == null) return null;
    return _sessions.where((s) => s.id == _sessionFilter).firstOrNull;
  }

  Map<String, int> _sumCounts() {
    final sum = <String, int>{};
    for (final lv in logLevelOrder) {
      sum[lv] = 0;
    }
    for (final s in _sessions) {
      for (final lv in logLevelOrder) {
        sum[lv] = (sum[lv] ?? 0) + s.countOf(lv);
      }
    }
    return sum;
  }

  bool _handleLogScrollNotification(ScrollNotification n) {
    if (!widget.active || n.metrics.axis != Axis.vertical) return false;
    if (n is ScrollUpdateNotification) {
      final delta = n.scrollDelta ?? 0;
      if (delta > 0 && n.metrics.pixels > 56) {
        if (!_toolbarCollapsed) setState(() => _toolbarCollapsed = true);
      } else if (delta < 0 && n.metrics.pixels <= 0 && n.dragDetails != null) {
        if (_toolbarCollapsed) setState(() => _toolbarCollapsed = false);
      }
    } else if (n is OverscrollNotification && n.overscroll < 0 && n.metrics.pixels <= 0) {
      if (_toolbarCollapsed) setState(() => _toolbarCollapsed = false);
    }
    return false;
  }

  void _expandToolbar({bool focusSearch = false}) {
    setState(() => _toolbarCollapsed = false);
    if (focusSearch) {
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted) _searchFocus.requestFocus();
      });
    }
  }

  List<PopupMenuEntry<String>> _moreMenuItems() {
    return [
      if ((_selectedSession ?? _activeSession) != null)
        PopupMenuItem(
          value: 'export_session',
          child: Text('导出${_sessionFilter != null ? '当前会话' : '活动会话'}日志…'),
        ),
      const PopupMenuItem(value: 'export_filtered', child: Text('导出当前筛选结果…')),
      const PopupMenuItem(value: 'export_all', child: Text('导出本应用全部日志…')),
      const PopupMenuDivider(),
      if (_sessionFilter != null)
        const PopupMenuItem(value: 'clear_session', child: Text('清空当前会话日志…')),
      if (_filterActive) const PopupMenuItem(value: 'delete_filtered', child: Text('删除筛选结果…')),
      const PopupMenuItem(value: 'clear_app', child: Text('清空本应用日志…')),
    ];
  }

  Future<void> _handleMoreAction(String v) async {
    switch (v) {
      case 'export_session':
        final s = _selectedSession ?? _activeSession;
        if (s != null) {
          await _chooseAndExport(sessionId: s.id, label: _sessionTitle(s));
        }
        break;
      case 'export_filtered':
        await _chooseAndExport(filtered: true, label: '当前筛选结果');
        break;
      case 'export_all':
        await _chooseAndExport(label: '本应用全部日志');
        break;
      case 'clear_session':
        await _confirmClearSession();
        break;
      case 'delete_filtered':
        await _confirmDeleteFiltered();
        break;
      case 'clear_app':
        await _confirmClearApp();
        break;
    }
  }

  Widget _fullLogsToolbar(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        Padding(
          padding: const EdgeInsets.fromLTRB(12, 8, 12, 4),
          child: _sessionCard(context),
        ),
        SizedBox(
          height: 38,
          child: ListView(
            scrollDirection: Axis.horizontal,
            padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 2),
            children: [
              _levelChip(context, '', '全部'),
              for (final lv in logLevelOrder) _levelChip(context, lv, logLevelLabel(lv)),
            ],
          ),
        ),
        Padding(
          padding: const EdgeInsets.fromLTRB(12, 2, 6, 2),
          child: Row(children: [
            Expanded(
              child: TextField(
                controller: _searchCtrl,
                focusNode: _searchFocus,
                textInputAction: TextInputAction.search,
                decoration: InputDecoration(
                  hintText: '搜索日志关键字',
                  prefixIcon: const Icon(Icons.search, size: 18),
                  suffixIcon: _searchCtrl.text.isNotEmpty
                      ? IconButton(
                          icon: const Icon(Icons.clear, size: 16),
                          onPressed: () {
                            _searchCtrl.clear();
                            _submitKeyword('');
                          },
                        )
                      : null,
                  contentPadding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
                  isDense: true,
                ),
                onChanged: (_) => setState(() {}),
                onSubmitted: _submitKeyword,
              ),
            ),
            IconButton(
              tooltip: '筛选脚本 / 来源',
              icon: Badge(
                isLabelVisible: _scriptFilter.isNotEmpty || _sourceFilter.isNotEmpty,
                smallSize: 7,
                child: const Icon(Icons.filter_list),
              ),
              onPressed: _showFilterSheet,
            ),
            PopupMenuButton<String>(
              tooltip: '导出与清理',
              icon: const Icon(Icons.more_vert),
              onSelected: _handleMoreAction,
              itemBuilder: (_) => _moreMenuItems(),
            ),
          ]),
        ),
        Padding(
          padding: const EdgeInsets.fromLTRB(12, 0, 12, 2),
          child: Row(children: [
            Text(
              '$_total 条日志${_filterActive ? '（已过滤）' : ''}',
              style: Theme.of(context).textTheme.bodySmall,
            ),
            if (_filterActive)
              TextButton(
                style: TextButton.styleFrom(
                  visualDensity: VisualDensity.compact,
                  padding: const EdgeInsets.symmetric(horizontal: 6),
                  minimumSize: const Size(0, 24),
                ),
                onPressed: _resetFilters,
                child: const Text('重置过滤', style: TextStyle(fontSize: 12)),
              ),
            const Spacer(),
            if (_filterActive && (_scriptFilter.isNotEmpty || _sourceFilter.isNotEmpty || _keyword.isNotEmpty))
              Flexible(
                child: Text(
                  [
                    if (_scriptFilter.isNotEmpty) '脚本：$_scriptFilter',
                    if (_sourceFilter.isNotEmpty) '来源：${logSourceLabel(_sourceFilter)}',
                    ?(_keyword.isNotEmpty ? '关键字：$_keyword' : null),
                  ].join(' · '),
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(fontSize: 10, color: scheme.primary),
                ),
              ),
            const SizedBox(width: 6),
            InkWell(
              borderRadius: BorderRadius.circular(6),
              onTap: () => setState(() {
                _follow = !_follow;
                _unseen = 0;
                if (_follow) _refresh(showLoading: false);
              }),
              child: Padding(
                padding: const EdgeInsets.symmetric(horizontal: 4, vertical: 2),
                child: Row(children: [
                  Icon(_follow ? Icons.vertical_align_bottom : Icons.pause, size: 13, color: scheme.outline),
                  const SizedBox(width: 2),
                  Text(_follow ? '跟随最新' : '已暂停', style: TextStyle(fontSize: 10, color: scheme.outline)),
                ]),
              ),
            ),
          ]),
        ),
      ],
    );
  }

  String _compactSessionTitle() {
    if (_sessionFilter == null) return '全部会话';
    final selected = _selectedSession;
    if (selected != null) return _sessionTitle(selected);
    return _sessionFilter == 0 ? '历史日志' : '会话 #$_sessionFilter';
  }

  Widget _compactLogsBar(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final levelColor = _levelFilter.isEmpty ? scheme.onSurfaceVariant : logLevelColor(context, _levelFilter);
    return Padding(
      padding: const EdgeInsets.fromLTRB(6, 4, 2, 4),
      child: Row(
        children: [
          IconButton(
            tooltip: '展开日志工具条',
            visualDensity: VisualDensity.compact,
            constraints: const BoxConstraints(minWidth: 32, minHeight: 32),
            padding: EdgeInsets.zero,
            icon: const Icon(Icons.expand_more, size: 20),
            onPressed: _expandToolbar,
          ),
          Expanded(
            child: InkWell(
              borderRadius: BorderRadius.circular(6),
              onTap: _showSessionSheet,
              child: Padding(
                padding: const EdgeInsets.symmetric(horizontal: 4, vertical: 6),
                child: Row(children: [
                  Flexible(
                    child: Text(
                      _compactSessionTitle(),
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: const TextStyle(fontSize: 12, fontWeight: FontWeight.w600),
                    ),
                  ),
                  const Icon(Icons.arrow_drop_down, size: 18),
                ]),
              ),
            ),
          ),
          PopupMenuButton<String>(
            tooltip: '日志级别',
            initialValue: _levelFilter,
            onSelected: _setLevel,
            itemBuilder: (_) => [
              const PopupMenuItem(value: '', child: Text('全部级别')),
              for (final lv in logLevelOrder)
                PopupMenuItem(
                  value: lv,
                  child: Row(children: [
                    Container(
                      width: 8,
                      height: 8,
                      decoration: BoxDecoration(color: logLevelColor(context, lv), shape: BoxShape.circle),
                    ),
                    const SizedBox(width: 6),
                    Text(logLevelLabel(lv)),
                  ]),
                ),
            ],
            child: Padding(
              padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 6),
              child: Row(mainAxisSize: MainAxisSize.min, children: [
                Text(
                  _levelFilter.isEmpty ? '全部' : logLevelLabel(_levelFilter),
                  style: TextStyle(fontSize: 11, fontWeight: FontWeight.w600, color: levelColor),
                ),
                Icon(Icons.arrow_drop_down, size: 16, color: levelColor),
              ]),
            ),
          ),
          IconButton(
            tooltip: '搜索日志',
            visualDensity: VisualDensity.compact,
            constraints: const BoxConstraints(minWidth: 34, minHeight: 34),
            padding: EdgeInsets.zero,
            icon: Icon(Icons.search, size: 20, color: _keyword.trim().isNotEmpty ? scheme.primary : null),
            onPressed: () => _expandToolbar(focusSearch: true),
          ),
          IconButton(
            tooltip: '筛选脚本 / 来源',
            visualDensity: VisualDensity.compact,
            constraints: const BoxConstraints(minWidth: 34, minHeight: 34),
            padding: EdgeInsets.zero,
            icon: Badge(
              isLabelVisible: _scriptFilter.isNotEmpty || _sourceFilter.isNotEmpty,
              smallSize: 7,
              child: const Icon(Icons.filter_list, size: 20),
            ),
            onPressed: _showFilterSheet,
          ),
          IconButton(
            tooltip: _follow ? '跟随最新' : '已暂停，点击跟随',
            visualDensity: VisualDensity.compact,
            constraints: const BoxConstraints(minWidth: 34, minHeight: 34),
            padding: EdgeInsets.zero,
            icon: Icon(_follow ? Icons.vertical_align_bottom : Icons.pause, size: 20),
            onPressed: () => setState(() {
              _follow = !_follow;
              _unseen = 0;
              if (_follow) _refresh(showLoading: false);
            }),
          ),
          PopupMenuButton<String>(
            tooltip: '导出与清理',
            icon: const Icon(Icons.more_vert, size: 20),
            padding: EdgeInsets.zero,
            onSelected: _handleMoreAction,
            itemBuilder: (_) => _moreMenuItems(),
          ),
        ],
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Column(
      children: [
        AnimatedSize(
          duration: const Duration(milliseconds: 180),
          curve: Curves.easeOutCubic,
          alignment: Alignment.topCenter,
          child: _toolbarCollapsed ? _compactLogsBar(context) : _fullLogsToolbar(context),
        ),
        if (_unseen > 0)
          Material(
            color: scheme.primaryContainer,
            child: InkWell(
              onTap: () {
                setState(() {
                  _unseen = 0;
                  _follow = true;
                });
                _refresh(showLoading: false);
              },
              child: Padding(
                padding: const EdgeInsets.symmetric(vertical: 5, horizontal: 12),
                child: Row(
                  mainAxisAlignment: MainAxisAlignment.center,
                  children: [
                    Icon(Icons.arrow_downward, size: 14, color: scheme.onPrimaryContainer),
                    const SizedBox(width: 4),
                    Text('有 $_unseen 条新日志，点击查看', style: TextStyle(fontSize: 11, color: scheme.onPrimaryContainer)),
                  ],
                ),
              ),
            ),
          ),
        Expanded(
          child: NotificationListener<ScrollNotification>(
            onNotification: _handleLogScrollNotification,
            child: _logBody(context),
          ),
        ),
      ],
    );
  }

  Widget _levelChip(BuildContext context, String level, String label) {
    final selected = _levelFilter == level;
    final color = level.isEmpty ? Theme.of(context).colorScheme.primary : logLevelColor(context, level);
    return Padding(
      padding: const EdgeInsets.only(right: 6),
      child: ChoiceChip(
        label: Row(mainAxisSize: MainAxisSize.min, children: [
          if (level.isNotEmpty) ...[
            Container(width: 7, height: 7, decoration: BoxDecoration(color: color, shape: BoxShape.circle)),
            const SizedBox(width: 4),
          ],
          Text(label, style: TextStyle(fontSize: 11, color: selected ? null : color.withValues(alpha: 0.95))),
        ]),
        visualDensity: VisualDensity.compact,
        materialTapTargetSize: MaterialTapTargetSize.shrinkWrap,
        selected: selected,
        onSelected: (_) => _setLevel(level),
      ),
    );
  }

  Widget _sessionCard(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final selected = _selectedSession;
    final active = _activeSession;
    final summary = selected ?? active;
    final title = _sessionFilter == null
        ? '全部会话'
        : (selected != null ? _sessionTitle(selected) : '会话 #$_sessionFilter');
    final subtitle = _sessionFilter == null
        ? [
            if (_sessions.isNotEmpty) '${_sessions.length} 个会话',
            if (active != null) '当前会话 #${active.id} · PID ${active.pid} · 运行中',
          ].where((e) => e.isNotEmpty).join(' · ')
        : (summary != null ? _sessionMeta(summary) : '');
    final counts = _sessionFilter == null ? _sumCounts() : (summary?.counts ?? const <String, int>{});
    return SectionCard(
      padding: const EdgeInsets.fromLTRB(10, 8, 6, 8),
      child: InkWell(
        borderRadius: BorderRadius.circular(8),
        onTap: _showSessionSheet,
        child: Padding(
          padding: const EdgeInsets.symmetric(horizontal: 2, vertical: 2),
          child: Row(children: [
            Container(
              width: 9,
              height: 9,
              decoration: BoxDecoration(
                color: (selected?.active ?? active != null) ? Colors.green : scheme.outline,
                shape: BoxShape.circle,
              ),
            ),
            const SizedBox(width: 8),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Row(children: [
                    Flexible(child: Text(title, overflow: TextOverflow.ellipsis, style: const TextStyle(fontWeight: FontWeight.w600, fontSize: 13))),
                    if (selected?.active ?? (active != null && _sessionFilter == null))
                      const Padding(padding: EdgeInsets.only(left: 6), child: Pill(label: '运行中', color: Colors.green)),
                    if (_sessionFilter == null && active == null && _sessions.isNotEmpty)
                      const Padding(padding: EdgeInsets.only(left: 6), child: Pill(label: '最近', color: Colors.blueGrey)),
                  ]),
                  if (subtitle.isNotEmpty)
                    Padding(
                      padding: const EdgeInsets.only(top: 2),
                      child: Text(subtitle, maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(fontSize: 11, color: scheme.outline)),
                    ),
                  if (counts.isNotEmpty)
                    Padding(
                      padding: const EdgeInsets.only(top: 4),
                      child: Wrap(spacing: 4, runSpacing: 3, children: [
                        for (final lv in logLevelOrder)
                          _miniCount(context, lv, counts[lv] ?? 0),
                      ]),
                    ),
                ],
              ),
            ),
            const SizedBox(width: 4),
            Column(children: [
              const Icon(Icons.swap_horiz, size: 18),
              Text('切换', style: TextStyle(fontSize: 9, color: scheme.outline)),
            ]),
          ]),
        ),
      ),
    );
  }

  Widget _miniCount(BuildContext context, String level, int count) {
    final color = logLevelColor(context, level);
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 4, vertical: 1),
      decoration: BoxDecoration(
        color: color.withValues(alpha: 0.10),
        borderRadius: BorderRadius.circular(4),
      ),
      child: Text(
        '${logLevelLabel(level)} $count',
        style: TextStyle(fontSize: 9, fontWeight: FontWeight.w600, color: color),
      ),
    );
  }

  Widget _logBody(BuildContext context) {
    if (_loading && _logs.isEmpty) return const Center(child: CircularProgressIndicator());
    if (_error != null && _logs.isEmpty) {
      return EmptyState(icon: Icons.error_outline, title: '加载日志失败', subtitle: _error!);
    }
    if (_logs.isEmpty) {
      return EmptyState(
        icon: Icons.article_outlined,
        title: _filterActive ? '当前过滤条件下暂无日志' : '暂无日志',
        subtitle: _filterActive
            ? [
                if (_scriptFilter.isNotEmpty) '脚本：$_scriptFilter',
                if (_sourceFilter.isNotEmpty) '来源：${logSourceLabel(_sourceFilter)}',
                if (_levelFilter.isNotEmpty) '级别：${logLevelLabel(_levelFilter)}',
                ?(_keyword.isNotEmpty ? '关键字：$_keyword' : null),
              ].join(' · ')
            : '启动引擎或执行一次注入后这里会出现会话日志',
      );
    }
    final rows = <Widget>[];
    int? lastSession;
    for (final l in _logs) {
      if (_sessionFilter == null && l.sessionId != lastSession) {
        lastSession = l.sessionId;
        rows.add(_groupHeader(context, l.sessionId));
      }
      rows.add(LogTile(
        log: l,
        showSession: _sessionFilter == null,
        onTap: () => _showLogDetail(l),
      ));
    }
    if (_loadingMore) {
      rows.add(const Padding(padding: EdgeInsets.all(14), child: Center(child: CircularProgressIndicator(strokeWidth: 2))));
    } else if (!_hasMore) {
      rows.add(Padding(
        padding: const EdgeInsets.all(12),
        child: Center(
          child: Text('已加载全部日志', style: TextStyle(fontSize: 10, color: Theme.of(context).colorScheme.outline)),
        ),
      ));
    }
    return RefreshIndicator(
      onRefresh: () => _refresh(showLoading: false),
      child: ListView(
        controller: _scroll,
        padding: const EdgeInsets.only(bottom: 16),
        children: rows,
      ),
    );
  }

  Widget _groupHeader(BuildContext context, int sessionId) {
    final scheme = Theme.of(context).colorScheme;
    final session = _sessions.where((s) => s.id == sessionId).firstOrNull;
    final title = session != null ? _sessionTitle(session) : (sessionId > 0 ? '会话 #$sessionId' : '历史日志（未关联会话）');
    final meta = session != null ? _sessionMeta(session) : '';
    return Container(
      width: double.infinity,
      color: scheme.surfaceContainerHighest.withValues(alpha: 0.55),
      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 5),
      child: Row(children: [
        Icon(Icons.layers_outlined, size: 13, color: scheme.primary),
        const SizedBox(width: 5),
        Text(title, style: TextStyle(fontSize: 11, fontWeight: FontWeight.w600, color: scheme.primary)),
        if (meta.isNotEmpty) ...[
          const SizedBox(width: 6),
          Expanded(child: Text(meta, maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(fontSize: 10, color: scheme.outline))),
        ],
        if (session?.active == true) const Pill(label: '运行中', color: Colors.green),
      ]),
    );
  }
}

class _SessionCounts extends StatelessWidget {
  const _SessionCounts({required this.session});
  final LogSession session;

  @override
  Widget build(BuildContext context) {
    return Wrap(spacing: 4, runSpacing: 3, children: [
      for (final lv in logLevelOrder)
        Container(
          padding: const EdgeInsets.symmetric(horizontal: 4, vertical: 1),
          decoration: BoxDecoration(
            color: logLevelColor(context, lv).withValues(alpha: 0.10),
            borderRadius: BorderRadius.circular(4),
          ),
          child: Text(
            '${logLevelLabel(lv)} ${session.countOf(lv)}',
            style: TextStyle(fontSize: 9, fontWeight: FontWeight.w600, color: logLevelColor(context, lv)),
          ),
        ),
    ]);
  }
}
