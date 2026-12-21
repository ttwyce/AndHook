import 'dart:async';
import 'dart:math' as math;

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:material_ui/material_ui.dart';

import '../../core/bridge/core_bridge.dart';
import '../../core/i18n.dart';
import '../../core/models/models.dart';
import '../../core/state/providers.dart';
import '../../core/widgets/common.dart';

class HomePage extends ConsumerStatefulWidget {
  const HomePage({super.key});

  @override
  ConsumerState<HomePage> createState() => _HomePageState();
}

class _HomePageState extends ConsumerState<HomePage> {
  final _searchCtrl = TextEditingController();
  List<InstalledApp> _apps = const [];
  bool _loading = true;
  String? _error;
  bool _onlyConfigured = false;
  bool _showSystem = false;
  Timer? _debounce;
  StreamSubscription<Map<String, dynamic>>? _sub;
  final Map<String, bool> _pendingToggles = {};
  final Map<String, String> _icons = {};
  bool _fetching = false;
  bool _refetch = false;
  bool _iconsLoading = false;
  bool _iconFetchQueued = false;

  @override
  void initState() {
    super.initState();
    _load();
    _sub = ref.read(bridgeProvider).events.listen((ev) {
      final t = ev['type'];
      if (t == 'status' || t == 'app_changed' || t == 'detached' || t == 'fuse') {
        _debounce?.cancel();
        _debounce = Timer(const Duration(milliseconds: 500), () {
          if (!mounted) return;
          // Don't refresh the home list while a pushed detail page is on top.
          if (ModalRoute.of(context)?.isCurrent == false) return;
          _load();
        });
      }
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
    try {
      do {
        _refetch = false;
        try {
          final raw = await ref.read(bridgeProvider).invoke(
            'appList',
            {'includeSystem': _showSystem, 'limit': 500, 'includeIcons': false},
          );
          final list = asMapList(asMap(raw)['apps']).map(InstalledApp.fromJson).toList();
          if (!mounted) return;
          setState(() {
            _apps = list;
            _loading = false;
            _error = null;
          });
          unawaited(_ensureIcons());
        } catch (e) {
          if (!mounted) return;
          if (_apps.isEmpty) {
            setState(() {
              _loading = false;
              _error = '$e';
            });
          } else if (!silent) {
            showSnack(context, '$e');
          }
          return;
        }
      } while (_refetch && mounted);
    } finally {
      _fetching = false;
    }
  }

  /// Loads icons after the app list is already visible, in small batches on the
  /// dedicated backend icon lane. Failures keep the letter fallback.
  Future<void> _ensureIcons() async {
    if (_iconsLoading) {
      _iconFetchQueued = true;
      return;
    }
    _iconsLoading = true;
    try {
      do {
        _iconFetchQueued = false;
        final ordered = [
          ..._apps.where((a) => a.enabled),
          ..._apps.where((a) => !a.enabled),
        ];
        final missing = ordered
            .where((a) => a.icon.isEmpty && !_icons.containsKey(a.pkg))
            .map((a) => a.pkg)
            .toSet()
            .toList();
        for (var i = 0; i < missing.length; i += 24) {
          if (!mounted) return;
          final chunk = missing.sublist(i, math.min(i + 24, missing.length));
          try {
            final res = asMap(await ref.read(bridgeProvider).invoke('appIcons', {'pkgs': chunk}));
            final icons = asMap(res['icons']);
            if (!mounted) return;
            setState(() {
              for (final entry in icons.entries) {
                final value = entry.value;
                _icons[entry.key] = value is String ? value : '';
              }
            });
          } catch (_) {
            return;
          }
        }
      } while (_iconFetchQueued && mounted);
    } finally {
      _iconsLoading = false;
    }
  }

  Future<void> _toggle(InstalledApp app, bool value) async {
    if (_pendingToggles.containsKey(app.pkg)) return;
    setState(() => _pendingToggles[app.pkg] = value);
    try {
      await ref.read(bridgeProvider).invoke('appSetEnabled', {'pkg': app.pkg, 'enabled': value});
      if (!mounted) return;
      // The backend emits a status event after saving; keep the switch immediate
      // and let that single event reconcile pid/injected state.
      setState(() {
        _apps = _apps.map((a) => a.pkg == app.pkg ? a.copyWith(enabled: value) : a).toList();
        _pendingToggles.remove(app.pkg);
      });
    } catch (e) {
      if (!mounted) return;
      setState(() => _pendingToggles.remove(app.pkg));
      showSnack(context, '$e');
    }
  }

  Future<void> _recheckRoot() async {
    final s = ref.read(stringsProvider);
    try {
      final r = asMap(await ref.read(bridgeProvider).invoke('refreshRoot'));
      await ref.read(statusProvider.notifier).refresh();
      if (!mounted) return;
      final root = asMap(r['root']);
      final active = root['active'] == true;
      final manager = '${root['manager'] ?? ''}';
      final reason = '${root['reason'] ?? ''}';
      showSnack(
          context,
          active
              ? '${s.rootActive}${manager.isNotEmpty ? ' · $manager' : ''}'
              : '${s.rootInactive}${reason.isNotEmpty ? ' · $reason' : ''}');
    } catch (e) {
      if (mounted) showSnack(context, '$e');
    }
  }

  Future<void> _addByPackage() async {
    final ctrl = TextEditingController();
    final ok = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('按包名添加'),
        content: TextField(
          controller: ctrl,
          autofocus: true,
          decoration: const InputDecoration(hintText: 'com.example.app'),
        ),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx, false), child: const Text('取消')),
          FilledButton(onPressed: () => Navigator.pop(ctx, true), child: const Text('打开')),
        ],
      ),
    );
    final pkg = ctrl.text.trim();
    if (ok == true && pkg.contains('.') && mounted) {
      context.push('/app/${Uri.encodeComponent(pkg)}');
    }
  }

  List<InstalledApp> get _filtered {
    final q = _searchCtrl.text.trim().toLowerCase();
    final matches = _apps.where((a) {
      if (_onlyConfigured && !a.configured && !a.enabled) return false;
      if (!_showSystem && a.system && !a.configured && !a.enabled) return false;
      if (q.isEmpty) return true;
      return a.label.toLowerCase().contains(q) || a.pkg.toLowerCase().contains(q);
    }).toList();
    // Enabled apps stay on top; keep the backend order within each group.
    return [
      ...matches.where((a) => a.enabled),
      ...matches.where((a) => !a.enabled),
    ];
  }

  @override
  Widget build(BuildContext context) {
    final s = ref.watch(stringsProvider);
    final status = ref.watch(statusProvider).value;
    final settings = ref.watch(settingsProvider).value;
    final filtered = _filtered;
    final scheme = Theme.of(context).colorScheme;
    return Scaffold(
      appBar: AppBar(
        title: const Text('AndHook'),
        actions: [
          IconButton(
              icon: const Icon(Icons.bug_report_outlined),
              tooltip: s.t('软件内日志', 'App logs'),
              onPressed: () => context.push('/logs')),
          IconButton(icon: const Icon(Icons.refresh), tooltip: s.refresh, onPressed: _load),
          PopupMenuButton<String>(
            onSelected: (v) {
              if (v == 'dex') context.push('/dex');
              if (v == 'smali') context.push('/smali');
              if (v == 'settings') context.go('/settings');
            },
            itemBuilder: (ctx) => [
              PopupMenuItem(value: 'dex', child: ListTile(leading: const Icon(Icons.manage_search), title: Text(s.dexBrowser))),
              PopupMenuItem(value: 'smali', child: ListTile(leading: const Icon(Icons.code), title: Text(s.smaliToConfig))),
              PopupMenuItem(value: 'settings', child: ListTile(leading: const Icon(Icons.settings), title: Text(s.settings))),
            ],
          ),
        ],
      ),
      floatingActionButton: FloatingActionButton.small(
        heroTag: 'home-add-app',
        tooltip: s.addApp,
        onPressed: _addByPackage,
        child: const Icon(Icons.add),
      ),
      body: Column(
        children: [
          _statusCard(context, s, status, scheme),
          Padding(
            padding: const EdgeInsets.fromLTRB(12, 8, 12, 4),
            child: TextField(
              controller: _searchCtrl,
              onChanged: (_) => setState(() {}),
              decoration: InputDecoration(
                isDense: true,
                prefixIcon: const Icon(Icons.search),
                hintText: s.searchApps,
                border: OutlineInputBorder(borderRadius: BorderRadius.circular(24)),
                suffixIcon: _searchCtrl.text.isEmpty
                    ? null
                    : IconButton(icon: const Icon(Icons.clear), onPressed: () => setState(_searchCtrl.clear)),
              ),
            ),
          ),
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 12),
            child: Row(
              children: [
                FilterChip(
                  label: Text(s.onlyConfigured),
                  selected: _onlyConfigured,
                  onSelected: (v) => setState(() => _onlyConfigured = v),
                ),
                const SizedBox(width: 8),
                FilterChip(
                  label: Text(s.showSystem),
                  selected: _showSystem,
                  onSelected: (v) {
                    setState(() => _showSystem = v);
                    _load();
                  },
                ),
                const Spacer(),
                Text('${filtered.length}/${_apps.length}', style: Theme.of(context).textTheme.bodySmall),
              ],
            ),
          ),
          Expanded(child: _body(context, s, filtered, status, settings)),
        ],
      ),
    );
  }

  Widget _statusCard(BuildContext context, S s, EngineStatus? status, ColorScheme scheme) {
    final connected = status?.server.connected == true;
    final embedded = status?.embedded.running == true;
    final mode = status?.injectMode ?? 'external';
    final mcpRunning = status?.mcp.running == true;
    final root = status?.root;
    final rootActive = root?.active == true;
    final manager = root?.manager ?? '';
    final reason = root?.reason ?? '';
    final rootLabel = root == null
        ? s.rootChecking
        : rootActive
            ? '${s.rootActive}${manager.isNotEmpty ? ' · $manager' : ''}'
            : '${s.rootInactive}${reason.isNotEmpty ? ' · $reason' : ''}';
    return SectionCard(
      child: Row(
        children: [
          Icon(connected ? Icons.link : Icons.link_off, color: connected ? Colors.green : scheme.outline),
          const SizedBox(width: 10),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  '${mode == 'embedded' ? s.embedded : s.external} · ${connected ? s.connected : s.disconnected}',
                  style: Theme.of(context).textTheme.bodyMedium?.copyWith(fontWeight: FontWeight.w600),
                ),
                const SizedBox(height: 2),
                Text(
                  [
                    if ((status?.fridaVersion ?? '').isNotEmpty) 'frida ${status!.fridaVersion}',
                    if (embedded) 'embedded pid ${status?.embedded.pid}',
                    'MCP ${mcpRunning ? s.mcpRunning : s.mcpStopped}',
                    if (status?.server.error.isNotEmpty == true) status!.server.error,
                  ].join(' · '),
                  maxLines: 2,
                  overflow: TextOverflow.ellipsis,
                  style: Theme.of(context).textTheme.bodySmall?.copyWith(color: scheme.outline),
                ),
                const SizedBox(height: 3),
                Row(
                  children: [
                    Icon(rootActive ? Icons.verified_user : Icons.gpp_maybe_outlined,
                        size: 14, color: rootActive ? Colors.green : Colors.orange),
                    const SizedBox(width: 4),
                    Expanded(
                      child: Text(
                        rootLabel,
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: Theme.of(context).textTheme.bodySmall?.copyWith(
                            color: rootActive ? Colors.green : Colors.orange,
                            fontWeight: FontWeight.w600),
                      ),
                    ),
                  ],
                ),
              ],
            ),
          ),
          IconButton(
            tooltip: s.rootRecheck,
            visualDensity: VisualDensity.compact,
            icon: const Icon(Icons.shield_outlined, size: 20),
            onPressed: _recheckRoot,
          ),
          TextButton(onPressed: () => context.go('/settings'), child: Text(s.settings)),
        ],
      ),
    );
  }

  String _waitingLabel(S s, InstalledApp a, EngineStatus? status, Settings? settings) {
    if (status != null && status.injectMode == 'embedded' && !status.root.active) {
      return s.t('Root 未激活', 'Root inactive');
    }
    if (status != null && !status.server.connected) {
      return s.t('注入源未连接', 'Source offline');
    }
    if (settings != null && !settings.autoAttach) {
      return s.t('自动重挂已关闭', 'Auto-attach off');
    }
    if (!a.autoAttach) {
      return s.t('应用自动重挂已关闭', 'App auto-attach off');
    }
    if (a.lastError.isNotEmpty) {
      return s.t('注入失败', 'Attach failed');
    }
    return s.t('等待进程', 'Waiting');
  }

  Widget _body(BuildContext context, S s, List<InstalledApp> filtered, EngineStatus? status, Settings? settings) {
    if (_loading) return Center(child: Text(s.loading));
    if (_error != null) {
      return EmptyState(icon: Icons.error_outline, title: s.failed, subtitle: _error!);
    }
    if (filtered.isEmpty) {
      return RefreshIndicator(
        onRefresh: _load,
        child: ListView(children: [
          const SizedBox(height: 120),
          EmptyState(icon: Icons.apps, title: s.noApps, subtitle: s.t('试试关闭筛选或搜索其它关键字', 'Try clearing filters')),
        ]),
      );
    }
    final scheme = Theme.of(context).colorScheme;
    return RefreshIndicator(
      onRefresh: _load,
      child: ListView.builder(
        padding: const EdgeInsets.only(bottom: 88),
        itemCount: filtered.length,
        itemBuilder: (ctx, i) {
          final a = filtered[i];
          final pending = _pendingToggles[a.pkg];
          final effectiveEnabled = pending ?? a.enabled;
          final icon = _icons[a.pkg] ?? a.icon;
          return ListTile(
            onTap: () => context.push('/app/${Uri.encodeComponent(a.pkg)}'),
            leading: AppIcon(
              icon: icon,
              label: a.label.isNotEmpty ? a.label : a.pkg,
              size: 42,
              cacheKey: a.pkg,
            ),
            title: Row(
              children: [
                Flexible(child: Text(a.label.isNotEmpty ? a.label : a.pkg, overflow: TextOverflow.ellipsis)),
                if (a.system) ...[const SizedBox(width: 6), Pill(label: s.t('系统', 'System'), color: scheme.outline)],
              ],
            ),
            subtitle: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text('${a.pkg}${a.versionName.isNotEmpty ? ' · ${a.versionName}' : ''}',
                    maxLines: 1, overflow: TextOverflow.ellipsis, style: const TextStyle(fontSize: 12)),
                if (a.enabled && !a.injected && a.lastError.isNotEmpty) ...[
                  const SizedBox(height: 2),
                  Text(a.lastError,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(fontSize: 11, color: scheme.error)),
                ],
                const SizedBox(height: 3),
                Wrap(spacing: 4, runSpacing: 2, children: [
                  if (a.injected) Pill(label: '${s.injected}${a.pid > 0 ? ' pid ${a.pid}' : ''}', color: Colors.green, icon: Icons.bolt),
                  if (a.injected && a.scriptCount > 0) Pill(label: '${a.scriptCount} scripts', color: scheme.primary),
                  if (a.fuse) const Pill(label: '已熔断', color: Colors.red, icon: Icons.warning_amber),
                  if (a.enabled && !a.injected)
                    Pill(
                      label: _waitingLabel(s, a, status, settings),
                      color: _waitingLabel(s, a, status, settings) == s.t('等待进程', 'Waiting')
                          ? Colors.orange
                          : Colors.redAccent,
                    ),
                ]),
              ],
            ),
            trailing: Switch(
              value: effectiveEnabled,
              onChanged: pending != null ? null : (v) => _toggle(a, v),
            ),
          );
        },
      ),
    );
  }
}
