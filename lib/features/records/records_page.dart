import 'dart:async';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:material_ui/material_ui.dart';

import '../../core/bridge/core_bridge.dart';
import '../../core/models/models.dart';
import '../../core/theme.dart';
import '../../core/state/providers.dart';
import '../../core/widgets/common.dart';
import 'record_detail.dart';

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
  String _type = '';
  Timer? _debounce;
  StreamSubscription<Map<String, dynamic>>? _sub;
  bool _fetching = false;
  bool _refetch = false;

  static const _types = ['LOG', 'HOOK', 'EXT_ALGO', 'EXT_CLIP', 'EXT_FILE', 'EXT_EXIT', 'EXT_TOAST', 'EXT_DIALOG', 'NET', 'ERROR', 'CRASH', 'EXIT'];

  @override
  void initState() {
    super.initState();
    _load();
    _scroll.addListener(() {
      if (_scroll.position.pixels > _scroll.position.maxScrollExtent - 240) _loadMore();
    });
    _sub = ref.read(bridgeProvider).events.listen((ev) {
      final t = ev['type'];
      if (t == 'record' || t == 'status' || t == 'detached') {
        _debounce?.cancel();
        _debounce = Timer(const Duration(milliseconds: 700), () {
          if (mounted) _load(silent: true);
        });
      }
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

  Map<String, dynamic> _args({int limit = 50, int? afterId}) => {
        if (_type.isNotEmpty) 'type': _type,
        if (_searchCtrl.text.trim().isNotEmpty) 'keyword': _searchCtrl.text.trim(),
        'limit': limit,
        'afterId': ?afterId,
      };

  Future<void> _load({bool silent = false}) async {
    if (_fetching) {
      _refetch = true;
      return;
    }
    _fetching = true;
    if (!silent && mounted) setState(() => _loading = true);
    try {
      do {
        _refetch = false;
        final r = asMap(await ref.read(bridgeProvider).invoke('recordList', _args()));
        if (!mounted) return;
        setState(() {
          _items = asMapList(r['items']).map(Record.fromJson).toList();
          _total = r['total'] is int ? r['total'] as int : _items.length;
          _hasMore = r['hasMore'] == true;
          _loading = false;
          _error = null;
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
        _hasMore = r['hasMore'] == true;
        _loadingMore = false;
      });
    } catch (_) {
      if (mounted) setState(() => _loadingMore = false);
    }
  }

  Future<void> _export(String format) async {
    try {
      final r = asMap(await ref.read(bridgeProvider).invoke('recordExport', {
        'format': format,
        if (_type.isNotEmpty) 'type': _type,
        if (_searchCtrl.text.trim().isNotEmpty) 'keyword': _searchCtrl.text.trim(),
        'limit': 500,
      }));
      final content = '${r['content'] ?? ''}';
      if (!mounted) return;
      await showDialog<void>(
        context: context,
        builder: (ctx) => AlertDialog(
          title: Text('导出 $format（${content.length} chars）'),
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
      if (mounted) showSnack(context, '$e');
    }
  }

  Future<void> _clear() async {
    final ok = await confirmDialog(context, '清空全部记录？', message: '此操作不可恢复', destructive: true);
    if (!ok) return;
    try {
      await ref.read(bridgeProvider).invoke('recordClear', {});
      await _load();
    } catch (e) {
      if (mounted) showSnack(context, '$e');
    }
  }

  @override
  Widget build(BuildContext context) {
    final s = ref.watch(stringsProvider);
    final scheme = Theme.of(context).colorScheme;
    return Scaffold(
      appBar: AppBar(
        title: Text(s.records),
        actions: [
          PopupMenuButton<String>(
            onSelected: (v) {
              if (v == 'json' || v == 'jsonl') _export(v);
              if (v == 'clear') _clear();
            },
            itemBuilder: (ctx) => [
              PopupMenuItem(value: 'json', child: ListTile(leading: const Icon(Icons.data_object), title: Text(s.exportJson))),
              PopupMenuItem(value: 'jsonl', child: ListTile(leading: const Icon(Icons.format_list_bulleted), title: Text(s.exportJsonl))),
              const PopupMenuDivider(),
              PopupMenuItem(value: 'clear', child: ListTile(leading: Icon(Icons.delete_sweep_outlined, color: scheme.error), title: Text(s.clearRecords))),
            ],
          ),
        ],
      ),
      body: Column(children: [
        Padding(
          padding: const EdgeInsets.fromLTRB(12, 8, 12, 4),
          child: TextField(
            controller: _searchCtrl,
            onChanged: (_) {
              _debounce?.cancel();
              _debounce = Timer(const Duration(milliseconds: 350), () => _load());
            },
            decoration: InputDecoration(
              isDense: true,
              prefixIcon: const Icon(Icons.search),
              hintText: s.keyword,
              border: OutlineInputBorder(borderRadius: BorderRadius.circular(24)),
              suffixIcon: _searchCtrl.text.isEmpty
                  ? null
                  : IconButton(icon: const Icon(Icons.clear), onPressed: () {
                      _searchCtrl.clear();
                      _load();
                    }),
            ),
          ),
        ),
        SizedBox(
          height: 40,
          child: ListView(
            scrollDirection: Axis.horizontal,
            padding: const EdgeInsets.symmetric(horizontal: 12),
            children: [
              Padding(
                padding: const EdgeInsets.only(right: 6),
                child: ChoiceChip(
                  label: Text(s.allTypes),
                  selected: _type.isEmpty,
                  onSelected: (_) {
                    setState(() => _type = '');
                    _load();
                  },
                ),
              ),
              for (final t in _types)
                Padding(
                  padding: const EdgeInsets.only(right: 6),
                  child: ChoiceChip(
                    label: Text(t),
                    selected: _type == t,
                    onSelected: (_) {
                      setState(() => _type = _type == t ? '' : t);
                      _load();
                    },
                  ),
                ),
            ],
          ),
        ),
        Padding(
          padding: const EdgeInsets.fromLTRB(12, 4, 12, 2),
          child: Row(children: [
            Text('$_total 条 · 已加载 ${_items.length}', style: TextStyle(fontSize: 11, color: scheme.outline)),
            const Spacer(),
            TextButton.icon(
              icon: const Icon(Icons.refresh, size: 16),
              label: Text(s.refresh),
              onPressed: () => _load(silent: true),
            ),
          ]),
        ),
        Expanded(
          child: _loading
              ? const Center(child: CircularProgressIndicator())
              : _error != null
                  ? EmptyState(icon: Icons.error_outline, title: s.failed, subtitle: _error!)
                  : _items.isEmpty
                      ? EmptyState(
                          icon: Icons.receipt_long,
                          title: s.noRecords,
                          subtitle: s.t('开启应用总开关并配置 Hook/扩展后，记录会显示在这里', 'Records from hooks/extensions appear here'),
                        )
                      : RefreshIndicator(
                          onRefresh: () => _load(silent: true),
                          child: ListView.builder(
                            controller: _scroll,
                            padding: const EdgeInsets.only(bottom: 32),
                            itemCount: _items.length + (_loadingMore ? 1 : 0),
                            itemBuilder: (ctx, i) {
                              if (i >= _items.length) {
                                return const Padding(padding: EdgeInsets.all(16), child: Center(child: CircularProgressIndicator()));
                              }
                              final r = _items[i];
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
                                  [r.pkg, if (r.result.isNotEmpty) r.result, if (r.params.isNotEmpty) r.params, formatTime(r.time)].join(' · '),
                                  maxLines: 2,
                                  overflow: TextOverflow.ellipsis,
                                  style: const TextStyle(fontSize: 11),
                                ),
                                onTap: () => showRecordDetail(context, ref, r, onChanged: () => _load(silent: true)),
                              );
                            },
                          ),
                        ),
        ),
      ]),
    );
  }
}
