import 'dart:async';

import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:material_ui/material_ui.dart';

import '../../core/bridge/core_bridge.dart';
import '../../core/state/providers.dart';
import '../../core/theme.dart';
import '../../core/widgets/common.dart';

/// Memory DEX dump ("脱壳") for a running, injected target app.
class DexDumpPage extends ConsumerStatefulWidget {
  const DexDumpPage({super.key, required this.pkg});
  final String pkg;

  @override
  ConsumerState<DexDumpPage> createState() => _DexDumpPageState();
}

class _DexDumpPageState extends ConsumerState<DexDumpPage> {
  static const _fallbackProfiles = <Map<String, dynamic>>[
    {'id': 'auto', 'label': '自动识别', 'description': '根据 APK 内的壳库 / Manifest 特征自动选择脱壳策略；未识别时按自研/通用模式扫描。', 'tip': ''},
    {'id': 'bangcle', 'label': '梆梆', 'description': '梆梆专版（含企业版 libDexHelper）：优先匿名、memfd、dex 缓存与数据目录内存；支持被抹掉魔数/版本号的 DEX 头修复、疑似壳 DEX 标记和方法抽取检测。', 'tip': '梆梆企业版业务 DEX 多为懒加载：先把目标应用各页面点一遍再脱壳。'},
    {'id': '360', 'label': '360加固', 'description': '360 加固基础策略：通用内存扫描 + 深度头修复。', 'tip': ''},
    {'id': 'tencent', 'label': '腾讯乐固', 'description': '腾讯乐固基础策略：通用内存扫描 + 深度头修复。', 'tip': ''},
    {'id': 'ijiami', 'label': '爱加密', 'description': '爱加密基础策略：通用内存扫描 + 深度头修复。', 'tip': ''},
    {'id': 'naga', 'label': '娜迦', 'description': '娜迦基础策略：通用内存扫描 + 深度头修复。', 'tip': ''},
    {'id': 'self', 'label': '自研/其他', 'description': '未识别或自研壳通用策略：全内存标准扫描 + 深度头修复。', 'tip': ''},
  ];
  List<Map<String, dynamic>> _batches = [];
  List<Map<String, dynamic>> _profiles = List<Map<String, dynamic>>.of(_fallbackProfiles);
  Map<String, dynamic>? _detected;
  bool _profilesLoaded = false;
  String _packer = 'auto';
  bool _loading = true;
  bool _running = false;
  bool _autoDexDump = false;
  String? _error;
  Map<String, dynamic>? _lastSummary;
  StreamSubscription<Map<String, dynamic>>? _sub;

  @override
  void initState() {
    super.initState();
    _load();
    _loadProfiles();
    _loadAutoDexDump();
    _sub = ref.read(bridgeProvider).events.listen((ev) {
      if (ev['type'] != 'dexDump' || !mounted) return;
      final data = asMap(ev['data']);
      if ('${data['pkg'] ?? ''}' != widget.pkg) return;
      _load(silent: true);
      if (data['source'] == 'auto') {
        final ok = data['ok'] == true;
        final saved = (data['saved'] as num?)?.toInt() ?? 0;
        showSnack(context, ok ? '自动脱壳完成，已保存 $saved 个 DEX' : '自动脱壳失败：${data['error'] ?? '未提取到 DEX，请看日志'}');
      }
    });
  }

  @override
  void dispose() {
    _sub?.cancel();
    super.dispose();
  }

  Future<void> _loadAutoDexDump() async {
    try {
      final r = asMap(await ref.read(bridgeProvider).invoke('appGet', {'pkg': widget.pkg}));
      if (!mounted) return;
      final cfg = asMap(r['config']);
      setState(() => _autoDexDump = cfg['autoDexDump'] == true);
    } catch (_) {}
  }

  Future<void> _setAutoDexDump(bool v) async {
    setState(() => _autoDexDump = v);
    try {
      final r = await ref.read(bridgeProvider).invoke('appSetAutoDexDump', {
        'pkg': widget.pkg,
        'autoDexDump': v,
      });
      if (r == null) throw '设置失败';
      if (mounted) {
        showSnack(context, v ? '已开启自动脱壳：注入成功后自动脱壳一次' : '已关闭自动脱壳');
        _loadAutoDexDump();
      }
    } catch (e) {
      if (!mounted) return;
      setState(() => _autoDexDump = !v);
      showSnack(context, '设置自动脱壳失败：${_errText(e)}');
    }
  }

  Future<void> _loadProfiles() async {
    try {
      final r = asMap(await ref.read(bridgeProvider).invoke('dexDumpProfiles', {'pkg': widget.pkg}));
      if (!mounted) return;
      final list = asMapList(r['profiles']);
      final det = r['detected'];
      setState(() {
        if (list.isNotEmpty) _profiles = list;
        _detected = det is Map ? asMap(det) : null;
        _profilesLoaded = true;
      });
    } catch (_) {
      if (mounted) setState(() => _profilesLoaded = true);
    }
  }

  Map<String, dynamic> get _currentProfile {
    for (final p in _profiles) {
      if ('${p['id']}' == _packer) return p;
    }
    return _fallbackProfiles.first;
  }

  String get _currentLabel {
    if (_packer == 'auto') {
      final d = _detected;
      if (d != null && '${d['label'] ?? ''}'.isNotEmpty) return '自动 → ${d['label']}';
      return '自动（通用）';
    }
    return '${_currentProfile['label'] ?? _packer}';
  }

  String _errText(Object e) {
    if (e is PlatformException) {
      final msg = e.message?.trim() ?? '';
      final detail = e.details?.toString().trim() ?? '';
      if (msg.isNotEmpty) return detail.isNotEmpty ? '$msg（$detail）' : msg;
      return e.code;
    }
    return '$e';
  }

  Future<void> _load({bool silent = false}) async {
    if (!silent && mounted) setState(() => _loading = true);
    try {
      final r = asMap(await ref.read(bridgeProvider).invoke('dexDumpList', {'pkg': widget.pkg}));
      if (!mounted) return;
      setState(() {
        _batches = asMapList(r['batches']);
        _loading = false;
        _error = null;
      });
    } catch (e) {
      if (!mounted) return;
      setState(() {
        _loading = false;
        _error = _errText(e);
      });
    }
  }

  Future<void> _runDump() async {
    if (_running) return;
    setState(() {
      _running = true;
      _lastSummary = null;
    });
    try {
      final r = asMap(await ref.read(bridgeProvider).invoke('dexDumpRun', {
        'pkg': widget.pkg,
        'packer': _packer,
      }));
      if (!mounted) return;
      setState(() {
        _running = false;
        _lastSummary = r;
      });
      await _load(silent: true);
      if (!mounted) return;
      final saved = r['saved'] is num ? (r['saved'] as num).toInt() : 0;
      if (saved > 0) {
        showSnack(context, '脱壳完成，已保存 $saved 个 DEX');
      } else {
        showSnack(context, '${r['message'] ?? '扫描完成，但未找到可导出的 DEX'}');
      }
    } catch (e) {
      if (!mounted) return;
      setState(() => _running = false);
      showSnack(context, '脱壳失败：${_errText(e)}');
    }
  }

  Future<void> _exportBatch(Map<String, dynamic> batch) async {
    try {
      final r = asMap(await ref.read(bridgeProvider).invoke('dexDumpExport', {
        'pkg': widget.pkg,
        'batch': '${batch['id']}',
      }));
      if (!mounted) return;
      if (r['shared'] == true) {
        showSnack(context, '已打开导出面板（ZIP）');
      } else {
        showSnack(context, '已生成 ZIP：${r['name'] ?? '脱壳结果'}，但未能打开分享面板');
      }
    } catch (e) {
      if (mounted) showSnack(context, '导出失败：${_errText(e)}');
    }
  }

  Future<void> _deleteBatch(Map<String, dynamic> batch) async {
    final ok = await confirmDialog(context, '删除批次 ${batch['id']} 的脱壳结果？');
    if (!ok || !mounted) return;
    try {
      await ref.read(bridgeProvider).invoke('dexDumpDelete', {
        'pkg': widget.pkg,
        'batch': '${batch['id']}',
      });
      await _load(silent: true);
    } catch (e) {
      if (mounted) showSnack(context, '删除失败：${_errText(e)}');
    }
  }

  void _openDex(Map<String, dynamic> batch, Map<String, dynamic> dex) {
    context.push('/dex?pkg=${Uri.encodeComponent(widget.pkg)}'
        '&batch=${Uri.encodeComponent('${batch['id']}')}'
        '&file=${Uri.encodeComponent('${dex['file']}')}');
  }

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Scaffold(
      appBar: AppBar(
        title: Text('内存脱壳 · ${widget.pkg}', overflow: TextOverflow.ellipsis),
        actions: [
          IconButton(
            icon: const Icon(Icons.refresh),
            tooltip: '刷新',
            onPressed: _running ? null : () => _load(silent: true),
          ),
        ],
      ),
      body: RefreshIndicator(
        onRefresh: () => _load(silent: true),
        child: ListView(
          padding: const EdgeInsets.only(bottom: 32),
          children: [
            SectionCard(
              padding: const EdgeInsets.fromLTRB(12, 6, 8, 6),
              child: Row(children: [
                Icon(Icons.auto_fix_high, size: 20, color: scheme.primary),
                const SizedBox(width: 8),
                const Expanded(
                  child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                    Text('自动脱壳', style: TextStyle(fontSize: 13, fontWeight: FontWeight.w600)),
                    Text('注入成功后自动在目标进程内完成脱壳（推荐加固应用开启）；默认关闭', style: TextStyle(fontSize: 11)),
                  ]),
                ),
                Switch(
                  value: _autoDexDump,
                  onChanged: _running ? null : _setAutoDexDump,
                ),
              ]),
            ),
            SectionCard(
              title: '内存脱壳',
              trailing: Icon(Icons.inventory_2_outlined, color: scheme.primary, size: 20),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  Text(
                    '加壳应用的真正代码会在运行时解密到内存。开始后会先确保目标已注入（未注入时自动注入）：先收集 ClassLoader 中仍存在的 DEX 文件，再扫描可读内存中的 DEX（035–041）；被壳抹掉或改坏文件头时会自动尝试修复（深度搜索）。目标需处于运行状态。',
                    style: TextStyle(fontSize: 12, color: scheme.onSurfaceVariant, height: 1.5),
                  ),
                  const SizedBox(height: 10),
                  Text('脱壳分类', style: TextStyle(fontSize: 12, fontWeight: FontWeight.w700, color: scheme.onSurface)),
                  const SizedBox(height: 4),
                  Wrap(
                    spacing: 6,
                    runSpacing: 4,
                    children: [
                      for (final p in _profiles)
                        ChoiceChip(
                          label: Text('${p['label'] ?? p['id']}', style: const TextStyle(fontSize: 12)),
                          selected: _packer == '${p['id']}',
                          visualDensity: VisualDensity.compact,
                          materialTapTargetSize: MaterialTapTargetSize.shrinkWrap,
                          onSelected: _running ? null : (v) {
                            if (v) setState(() => _packer = '${p['id']}');
                          },
                        ),
                    ],
                  ),
                  const SizedBox(height: 6),
                  Row(children: [
                    Icon(
                      _detected != null ? Icons.verified_outlined : Icons.search_off_outlined,
                      size: 15,
                      color: _detected != null ? Colors.green : scheme.outline,
                    ),
                    const SizedBox(width: 4),
                    Expanded(
                      child: Text(
                        _detected != null
                            ? '已识别：${_detected!['label']}（${asStringList(_detected!['evidence']).join('、')}）'
                            : (_profilesLoaded ? '未识别到常见加固特征；自动模式将按自研/通用策略扫描' : '正在识别加固类型…'),
                        style: TextStyle(fontSize: 11, color: _detected != null ? Colors.green.shade700 : scheme.outline, height: 1.35),
                      ),
                    ),
                  ]),
                  const SizedBox(height: 6),
                  Container(
                    padding: const EdgeInsets.all(8),
                    decoration: BoxDecoration(
                      color: scheme.surfaceContainerHighest.withValues(alpha: 0.5),
                      borderRadius: BorderRadius.circular(8),
                    ),
                    child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                      Text(
                        '当前策略：$_currentLabel${_packer == 'bangcle' ? ' · 增强' : ''}',
                        style: TextStyle(fontSize: 11, fontWeight: FontWeight.w600, color: scheme.onSurface),
                      ),
                      const SizedBox(height: 2),
                      Text('${_currentProfile['description'] ?? ''}', style: TextStyle(fontSize: 11, color: scheme.onSurfaceVariant, height: 1.4)),
                      if ('${_currentProfile['tip'] ?? ''}'.isNotEmpty) ...[
                        const SizedBox(height: 2),
                        Text('提示：${_currentProfile['tip']}', style: TextStyle(fontSize: 11, color: scheme.outline, height: 1.4)),
                      ],
                    ]),
                  ),
                  const SizedBox(height: 6),
                  Text(
                    '· 单次最多 50 个 DEX / 128 MB，单个最大 64 MB；通用约 40 秒、梆梆专版约 48 秒，超时会返回已找到的部分结果\n'
                    '· 仅用于自己拥有或已获授权的应用；仍失败可查看软件内日志了解详细统计',
                    style: TextStyle(fontSize: 11, color: scheme.outline, height: 1.5),
                  ),
                  const SizedBox(height: 10),
                  FilledButton.icon(
                    onPressed: _running ? null : _runDump,
                    icon: _running
                        ? const SizedBox(width: 16, height: 16, child: CircularProgressIndicator(strokeWidth: 2))
                        : const Icon(Icons.inventory_2_outlined, size: 18),
                    label: Text(_running ? '正在扫描内存，请稍候…' : '开始脱壳'),
                  ),
                ],
              ),
            ),
            if (_lastSummary != null) _summaryCard(context, _lastSummary!),
            Padding(
              padding: const EdgeInsets.fromLTRB(14, 8, 14, 4),
              child: Text('脱壳结果（保留最近 8 次）', style: TextStyle(fontSize: 12, color: scheme.outline, fontWeight: FontWeight.w600)),
            ),
            if (_loading && _batches.isEmpty)
              const Padding(padding: EdgeInsets.all(24), child: Center(child: CircularProgressIndicator()))
            else if (_error != null && _batches.isEmpty)
              EmptyState(icon: Icons.error_outline, title: '无法读取脱壳结果', subtitle: _error!)
            else if (_batches.isEmpty)
              const EmptyState(
                icon: Icons.inventory_2_outlined,
                title: '还没有脱壳结果',
                subtitle: '让目标应用保持运行，再点击“开始脱壳”；提取出的 DEX 可浏览类并一键生成 Hook',
              )
            else
              for (final batch in _batches) _batchCard(context, batch),
          ],
        ),
      ),
    );
  }

  Widget _summaryCard(BuildContext context, Map<String, dynamic> r) {
    final scheme = Theme.of(context).colorScheme;
    final stats = asMap(r['stats']);
    final saved = (r['saved'] as num?)?.toInt() ?? 0;
    final duplicates = (stats['duplicates'] as num?)?.toInt() ?? 0;
    final invalid = (stats['invalidDex'] as num?)?.toInt() ?? 0;
    final headerInvalid = (stats['invalid'] as num?)?.toInt() ?? 0;
    final truncated = (stats['truncated'] as num?)?.toInt() ?? 0;
    final errors = (stats['errors'] as num?)?.toInt() ?? 0;
    final scanned = (stats['scannedBytes'] as num?)?.toInt() ?? 0;
    final ranges = (stats['ranges'] as num?)?.toInt() ?? 0;
    final found = (stats['found'] as num?)?.toInt() ?? 0;
    final deepCandidates = (stats['deepCandidates'] as num?)?.toInt() ?? 0;
    final repaired = (stats['repaired'] as num?)?.toInt() ?? 0;
    final pathSent = (stats['pathSent'] as num?)?.toInt() ?? 0;
    final corruptMagic = (stats['corruptMagicHits'] as num?)?.toInt() ?? 0;
    final shellDexes = (stats['shellDexes'] as num?)?.toInt() ?? 0;
    final stubMethods = (stats['stubMethods'] as num?)?.toInt() ?? 0;
    final timedOut = stats['timedOut'] == true;
    final durationMs = (r['durationMs'] as num?)?.toInt() ?? 0;
    final packerLabel = '${r['packerLabel'] ?? ''}';
    return SectionCard(
      title: '本次结果',
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Wrap(spacing: 6, runSpacing: 6, children: [
          Pill(label: '保存 $saved', color: saved > 0 ? Colors.green : Colors.orange, icon: saved > 0 ? Icons.check_circle_outline : Icons.info_outline),
          if (packerLabel.isNotEmpty) Pill(label: '策略 $packerLabel', color: scheme.secondary, icon: Icons.category_outlined),
          Pill(label: '扫描 ${formatBytes(scanned)}', color: scheme.primary, icon: Icons.memory),
          if (ranges > 0) Pill(label: '内存区间 $ranges', color: scheme.outline),
          Pill(label: '耗时 ${(durationMs / 1000).toStringAsFixed(1)}s', color: scheme.tertiary, icon: Icons.timer_outlined),
          if (found > 0) Pill(label: 'DEX 头命中 $found', color: scheme.primary),
          if (deepCandidates > 0) Pill(label: '深度候选 $deepCandidates', color: scheme.primary),
          if (corruptMagic > 0) Pill(label: '损坏魔数命中 $corruptMagic', color: scheme.primary),
          if (repaired > 0) Pill(label: '修复文件头 $repaired', color: Colors.green),
          if (shellDexes > 0) Pill(label: '疑似壳 DEX $shellDexes', color: Colors.orange),
          if (stubMethods > 0) Pill(label: '方法未还原 $stubMethods', color: Colors.orange, icon: Icons.warning_amber),
          if (pathSent > 0) Pill(label: '类加载器文件 $pathSent', color: Colors.green),
          if (timedOut) Pill(label: '扫描超时（部分内存）', color: Colors.orange, icon: Icons.warning_amber),
          if (duplicates > 0) Pill(label: '重复跳过 $duplicates', color: scheme.outline),
          if (headerInvalid > 0) Pill(label: '头部无效 $headerInvalid', color: scheme.outline),
          if (invalid > 0) Pill(label: 'DEX 无效 $invalid', color: Colors.orange),
          if (truncated > 0) Pill(label: '超限跳过 $truncated', color: Colors.orange, icon: Icons.warning_amber),
          if (errors > 0) Pill(label: '读取错误 $errors', color: Colors.orange),
        ]),
        if (stubMethods > 0) ...[
          const SizedBox(height: 8),
          Text(
            '检测到 $stubMethods 个方法代码未还原（抽取/NOP）：这部分方法体不在内存 DEX 中，仅靠内存 dump 无法还原，需要方法级回填。',
            style: TextStyle(fontSize: 11, color: Colors.orange.shade800, height: 1.5),
          ),
        ],
        if (saved == 0) ...[
          const SizedBox(height: 8),
          Text(
            timedOut
                ? '扫描超时，只覆盖了部分内存。建议先把目标应用各页面点一遍后重试，或直接查看软件内日志里的详细统计。'
                : '没有提取到 DEX。加固应用（如梆梆企业版）请先把目标应用各页面点一遍让业务类加载，再返回重试；仍失败可查看软件内日志。',
            style: TextStyle(fontSize: 11, color: scheme.onSurfaceVariant, height: 1.5),
          ),
        ],
      ]),
    );
  }

  Widget _batchCard(BuildContext context, Map<String, dynamic> batch) {
    final scheme = Theme.of(context).colorScheme;
    final dexes = asMapList(batch['dexes']);
    final stats = asMap(batch['stats']);
    final createdAt = (batch['createdAt'] as num?)?.toInt() ?? 0;
    final pid = (batch['pid'] as num?)?.toInt() ?? 0;
    final totalBytes = (batch['totalBytes'] as num?)?.toInt() ??
        dexes.fold<int>(0, (a, d) => a + ((d['size'] as num?)?.toInt() ?? 0));
    final truncated = (stats['truncated'] as num?)?.toInt() ?? 0;
    final packerLabel = '${batch['packerLabel'] ?? ''}';
    final autoSource = '${batch['source'] ?? 'manual'}' == 'auto';
    return Card(
      margin: const EdgeInsets.fromLTRB(12, 4, 12, 8),
      child: Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
        Padding(
          padding: const EdgeInsets.fromLTRB(12, 10, 4, 2),
          child: Row(children: [
            Expanded(
              child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                Row(children: [
                  Flexible(child: Text('批次 ${batch['id']}', style: const TextStyle(fontSize: 13, fontWeight: FontWeight.w600), overflow: TextOverflow.ellipsis)),
                  const SizedBox(width: 6),
                  Pill(label: autoSource ? '自动脱壳' : '手动脱壳', color: autoSource ? Colors.blue : scheme.outline),
                ]),
                const SizedBox(height: 2),
                Text(
                  '${dexes.length} 个 DEX · ${formatBytes(totalBytes)} · ${formatTime(createdAt)}${pid > 0 ? ' · PID $pid' : ''}${packerLabel.isNotEmpty ? ' · $packerLabel' : ''}',
                  style: TextStyle(fontSize: 11, color: scheme.outline),
                ),
              ]),
            ),
            TextButton.icon(
              onPressed: () => _exportBatch(batch),
              icon: const Icon(Icons.archive_outlined, size: 17),
              label: const Text('导出 ZIP'),
            ),
            IconButton(
              icon: const Icon(Icons.delete_outline, size: 20),
              tooltip: '删除',
              onPressed: () => _deleteBatch(batch),
            ),
          ]),
        ),
        if (truncated > 0)
          Padding(
            padding: const EdgeInsets.fromLTRB(12, 0, 12, 4),
            child: Text('有 $truncated 个 DEX 因大小或数量上限未导出', style: TextStyle(fontSize: 11, color: Colors.orange.shade800)),
          ),
        for (final dex in dexes)
          ListTile(
            dense: true,
            leading: const Icon(Icons.description_outlined, size: 20),
            title: Text('${dex['file']}', style: const TextStyle(fontSize: 13, fontFamily: 'monospace', fontWeight: FontWeight.w600)),
            subtitle: Text(
              '${formatBytes((dex['size'] as num?)?.toInt() ?? 0)} · ${dex['classes'] ?? 0} 类 · ${dex['methods'] ?? 0} 方法'
              ' · md5 ${'${dex['md5'] ?? ''}'.padRight(8).substring(0, 8)}'
              '${dex['shell'] == true ? ' · 疑似壳 DEX' : ''}'
              '${((dex['stubMethods'] as num?)?.toInt() ?? 0) > 0 ? ' · 方法未还原 ${(dex['stubMethods'] as num).toInt()}' : ''}',
              style: const TextStyle(fontSize: 11),
              overflow: TextOverflow.ellipsis,
            ),
            trailing: const Icon(Icons.chevron_right, size: 20),
            onTap: () => _openDex(batch, dex),
          ),
        const SizedBox(height: 4),
      ]),
    );
  }
}
