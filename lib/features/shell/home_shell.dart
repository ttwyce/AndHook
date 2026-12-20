import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:material_ui/material_ui.dart';

import '../../core/state/providers.dart';
import '../home/home_page.dart';
import '../records/records_page.dart';
import '../scripts/scripts_page.dart';
import '../settings/settings_page.dart';

/// Four-tab shell: 首页 · 记录 · 脚本 · 设置 (DESIGN §2.2).
class HomeShell extends ConsumerWidget {
  const HomeShell({super.key, required this.tab});

  final int tab;

  static const _routes = ['/', '/records', '/scripts', '/settings'];

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final s = ref.watch(stringsProvider);
    final pages = const [HomePage(), RecordsPage(), ScriptsPage(), SettingsPage()];
    return Scaffold(
      body: SafeArea(
        child: IndexedStack(index: tab, children: pages),
      ),
      bottomNavigationBar: NavigationBar(
        selectedIndex: tab,
        onDestinationSelected: (i) => context.go(_routes[i]),
        destinations: [
          NavigationDestination(icon: const Icon(Icons.apps), label: s.home),
          NavigationDestination(icon: const Icon(Icons.receipt_long), label: s.records),
          NavigationDestination(icon: const Icon(Icons.code), label: s.scripts),
          NavigationDestination(icon: const Icon(Icons.settings), label: s.settings),
        ],
      ),
    );
  }
}