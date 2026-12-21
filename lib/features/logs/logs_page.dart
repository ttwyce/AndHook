import 'dart:async';

import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:material_ui/material_ui.dart';

import '../../core/bridge/core_bridge.dart';
import '../../core/i18n.dart';
import '../../core/models/models.dart';
import '../../core/state/providers.dart';
import '../../core/theme.dart';
import '../../core/widgets/common.dart';

/// In-app engine log viewer + one-tap diagnostics export/share.
class LogsPage extends ConsumerStatefulWidget {
  const LogsPage({super.key});

  @override
  ConsumerState<LogsPage> createState() => _LogsPageState();
}

class _LogsPageState extends ConsumerState<LogsPage> {
  List<LogLine> _logs = const [];
  bool _loading = true;
  bool _exporting = false;
  String? _error;
  Timer? _debounce;
  StreamSubscription<Map<String, dynamic>>? _sub;

  @override
  void initState() {
    super.initState();
    _load();
    _sub = ref.read(bridgeProvider).events.listen((ev) {
      if (ev['type'] == 'status') {
        _debounce?.cancel();
        _debounce = Timer(const Duration(milliseconds: 600), () {
          if (mounted) _load(silent: true);
        });
      }
    });
  }

  @override
  void dispose() {
    _debounce?.cancel();
    _sub?.cancel();
    super.dispose();
  }

  Future<void> _load({bool silent = false}) async {
    if (!silent && mounted) setState(() => _loading = true);
    try {
      final r = asMap(
        await ref.read(bridgeProvider).invoke('getEngineLogs', {'limit': 1000}),
      );
      final items = asMapList(r['items']).map(LogLine.fromJson).toList();
      if (!mounted) return;
      setState(() {
        // getEngineLogs returns oldest first; show newest at the top.
        _logs = items.reversed.toList();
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

  Future<void> _export() async {
    if (_exporting) return;
    setState(() => _exporting = true);
    try {
      final r = asMap(
        await ref.read(bridgeProvider).invoke('diagnosticsExport', {}),
      );
      if (!mounted) return;
      final shared = r['shared'] == true;
      final name = '${r['name'] ?? 'andhook-diagnostics.txt'}';
      final content = '${r['content'] ?? ''}';
      if (shared) {
        showSnack(context, '已打开分享面板：$name');
      } else {
        await showDialog<void>(
          context: context,
          builder: (ctx) => AlertDialog(
            title: Text('诊断日志已生成：$name'),
            content: SizedBox(
              width: double.maxFinite,
              child: MonoBlock(content, maxHeight: 380),
            ),
            actions: [
              TextButton(
                onPressed: () => Navigator.pop(ctx),
                child: const Text('关闭'),
              ),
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
    } finally {
      if (mounted) setState(() => _exporting = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final s = ref.watch(stringsProvider);
    final scheme = Theme.of(context).colorScheme;
    return Scaffold(
      appBar: AppBar(
        title: Text(s.t('软件内日志', 'App logs')),
        actions: [
          IconButton(
            icon: const Icon(Icons.refresh),
            tooltip: s.refresh,
            onPressed: () => _load(),
          ),
        ],
      ),
      body: Column(
        children: [
          Padding(
            padding: const EdgeInsets.fromLTRB(12, 8, 12, 4),
            child: SectionCard(
              child: Row(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Icon(Icons.info_outline, size: 18, color: scheme.primary),
                  const SizedBox(width: 8),
                  Expanded(
                    child: Text(
                      s.t(
                        '导出诊断包含：设备与应用版本、Root/注入源状态、运行诊断、应用与进程匹配、最近进程列表、引擎日志、脚本日志和错误记录（不包含 MCP Token）。',
                        'The diagnostics bundle includes device/app version, root/injection status, diagnostics, app/process matching, recent processes, engine logs, script logs and errors (no MCP token).',
                      ),
                      style: Theme.of(context).textTheme.bodySmall,
                    ),
                  ),
                ],
              ),
            ),
          ),
          if (_exporting) const LinearProgressIndicator(),
          Expanded(child: _body(context, s, scheme)),
          SafeArea(
            top: false,
            child: Padding(
              padding: const EdgeInsets.fromLTRB(12, 6, 12, 10),
              child: SizedBox(
                width: double.infinity,
                child: FilledButton.icon(
                  onPressed: _exporting ? null : _export,
                  icon: _exporting
                      ? const SizedBox(
                          width: 18,
                          height: 18,
                          child: CircularProgressIndicator(strokeWidth: 2),
                        )
                      : const Icon(Icons.ios_share),
                  label: Text(s.t('一键导出并分享', 'Export & share')),
                ),
              ),
            ),
          ),
        ],
      ),
    );
  }

  Widget _body(BuildContext context, S s, ColorScheme scheme) {
    if (_loading) return Center(child: Text(s.loading));
    if (_error != null) {
      return EmptyState(
        icon: Icons.error_outline,
        title: s.failed,
        subtitle: _error!,
      );
    }
    if (_logs.isEmpty) {
      return EmptyState(
        icon: Icons.article_outlined,
        title: s.t('暂无日志', 'No logs'),
        subtitle: s.t(
          '启动引擎或执行一次注入后这里会出现日志',
          'Logs appear after the engine starts or attaches',
        ),
      );
    }
    return RefreshIndicator(
      onRefresh: _load,
      child: ListView.builder(
        padding: const EdgeInsets.only(bottom: 12),
        itemCount: _logs.length,
        itemBuilder: (ctx, i) {
          final l = _logs[i];
          final lvl = l.level.toLowerCase();
          final color = lvl == 'error'
              ? scheme.error
              : lvl == 'warn' || lvl == 'warning'
              ? Colors.orange
              : null;
          return ListTile(
            dense: true,
            leading: Icon(
              lvl == 'error'
                  ? Icons.error_outline
                  : lvl == 'warn' || lvl == 'warning'
                  ? Icons.warning_amber
                  : Icons.article_outlined,
              size: 18,
              color: color ?? scheme.outline,
            ),
            title: Text(
              l.message,
              style: TextStyle(
                fontFamily: 'monospace',
                fontSize: 12,
                color: color,
              ),
            ),
            subtitle: Text(
              '${formatTime(l.ts)}'
              '${l.pkg.isNotEmpty ? ' · ${l.pkg}' : ''}'
              '${l.script.isNotEmpty ? ' · ${l.script}' : ''}'
              ' · ${l.level}',
              style: const TextStyle(fontSize: 10),
            ),
          );
        },
      ),
    );
  }
}
