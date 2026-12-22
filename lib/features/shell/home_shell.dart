import 'dart:async';

import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:material_ui/material_ui.dart';

import '../../core/bridge/core_bridge.dart';
import '../../core/state/providers.dart';
import '../home/home_page.dart';
import '../records/records_page.dart';
import '../scripts/scripts_page.dart';
import '../settings/settings_page.dart';
import 'back_guard.dart';

/// Four-tab shell: 首页 · 记录 · 脚本 · 设置 (DESIGN §2.2).
class HomeShell extends ConsumerStatefulWidget {
  const HomeShell({super.key, required this.tab});

  final int tab;

  static const _routes = ['/', '/records', '/scripts', '/settings'];

  @override
  ConsumerState<HomeShell> createState() => _HomeShellState();
}

class _HomeShellState extends ConsumerState<HomeShell> {
  final BackGuard _backGuard = BackGuard(window: const Duration(seconds: 2));
  int _recordBadge = 0;
  int _scriptBadge = 0;
  Timer? _badgeDebounce;
  StreamSubscription<Map<String, dynamic>>? _badgeSub;
  bool _badgeBusy = false;
  bool _badgeAgain = false;

  @override
  void initState() {
    super.initState();
    _refreshBadges();
    _badgeSub = ref.read(bridgeProvider).events.listen((ev) {
      final t = ev['type'];
      if (t != 'status' && t != 'record' && t != 'scripts_changed' && t != 'injectSuccess' && t != 'app_changed') return;
      if (t == 'record') {
        final data = ev['data'];
        final rt = data is Map ? '${data['type'] ?? ''}' : '';
        if (rt != 'CRASH' && rt != 'EXIT' && rt != 'ERROR') return;
      }
      _badgeDebounce?.cancel();
      _badgeDebounce = Timer(const Duration(milliseconds: 800), () {
        if (mounted) _refreshBadges();
      });
    });
  }

  @override
  void dispose() {
    _badgeDebounce?.cancel();
    _badgeSub?.cancel();
    super.dispose();
  }

  Future<void> _refreshBadges() async {
    if (_badgeBusy) {
      _badgeAgain = true;
      return;
    }
    _badgeBusy = true;
    try {
      do {
        _badgeAgain = false;
        final bridge = ref.read(bridgeProvider);
        var records = 0;
        var scripts = 0;
        try {
          final r = asMap(await bridge.invoke('recordStats', {}));
          records = r['unreadAudit'] is num
              ? (r['unreadAudit'] as num).toInt()
              : (r['unread'] is num ? (r['unread'] as num).toInt() : 0);
        } catch (_) {
          // Badge is optional; the tab still works when stats are unavailable.
        }
        try {
          final r = asMap(await bridge.invoke('scriptOverview', {}));
          for (final app in asMapList(r['apps'])) {
            for (final raw in asMapList(app['scripts'])) {
              if (raw['generated'] == true) continue;
              final status = '${raw['status'] ?? ''}';
              final failed = '${raw['lastError'] ?? ''}'.trim().isNotEmpty || status == 'failed' || status == 'error';
              if (failed) scripts++;
            }
          }
        } catch (_) {
          // Ignore badge failures.
        }
        if (!mounted) return;
        if (records != _recordBadge || scripts != _scriptBadge) {
          setState(() {
            _recordBadge = records;
            _scriptBadge = scripts;
          });
        }
      } while (_badgeAgain && mounted);
    } finally {
      _badgeBusy = false;
    }
  }

  Widget _badgedIcon(IconData icon, int count, Key badgeKey) {
    final child = Icon(icon);
    if (count <= 0) return child;
    return Badge(
      key: badgeKey,
      label: Text(count > 99 ? '99+' : '$count'),
      child: child,
    );
  }

  /// Only build the active tab. The old IndexedStack instantiated all four pages
  /// at startup, causing duplicate appList/recordList/listScripts requests and
  /// keeping every page subscribed to status/log events in the background.
  Widget _buildTab(int index) {
    return switch (index) {
      0 => const HomePage(),
      1 => const RecordsPage(),
      2 => const ScriptsPage(),
      _ => const SettingsPage(),
    };
  }

  @override
  void didUpdateWidget(covariant HomeShell oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.tab != widget.tab) _backGuard.reset();
  }

  void _handleBack(bool guardEnabled) {
    // Guard turned off in Settings: behave like the old immediate exit.
    if (!guardEnabled) {
      _backGuard.reset();
      SystemNavigator.pop();
      return;
    }
    // From another main tab, back first returns to the Home tab instead of exiting.
    if (widget.tab != 0) {
      _backGuard.reset();
      context.go('/');
      return;
    }
    // On the Home tab, require a second back press within 2 seconds.
    if (_backGuard.onBackPressed(DateTime.now())) {
      ScaffoldMessenger.of(context).hideCurrentSnackBar();
      SystemNavigator.pop();
      return;
    }
    final s = ref.read(stringsProvider);
    ScaffoldMessenger.of(context)
      ..hideCurrentSnackBar()
      ..showSnackBar(SnackBar(
        content: Text(s.pressBackAgainToExit),
        duration: const Duration(seconds: 2),
      ));
  }

  @override
  Widget build(BuildContext context) {
    final s = ref.watch(stringsProvider);
    final settings = ref.watch(settingsProvider).value;
    // Default to the guard while settings are still loading.
    final guardEnabled = settings?.backGuard ?? true;
    final pages = [for (var i = 0; i < 4; i++) i == widget.tab ? _buildTab(i) : const SizedBox.shrink()];
    return PopScope(
      canPop: false,
      onPopInvokedWithResult: (didPop, _) {
        if (didPop) return;
        _handleBack(guardEnabled);
      },
      child: Scaffold(
        body: SafeArea(
          child: IndexedStack(index: widget.tab, children: pages),
        ),
        bottomNavigationBar: NavigationBar(
          selectedIndex: widget.tab,
          onDestinationSelected: (i) {
            _backGuard.reset();
            context.go(HomeShell._routes[i]);
          },
          destinations: [
            NavigationDestination(icon: const Icon(Icons.apps), label: s.home),
            NavigationDestination(
              icon: _badgedIcon(Icons.receipt_long, _recordBadge, const Key('nav-records-badge')),
              label: s.records,
            ),
            NavigationDestination(
              icon: _badgedIcon(Icons.code, _scriptBadge, const Key('nav-scripts-badge')),
              label: s.scripts,
            ),
            NavigationDestination(icon: const Icon(Icons.settings), label: s.settings),
          ],
        ),
      ),
    );
  }
}
