import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:material_ui/material_ui.dart';

import 'core/state/providers.dart';
import 'core/theme.dart';
import 'features/app_detail/app_detail_page.dart';
import 'features/dex/dex_browser_page.dart';
import 'features/dex/dex_dump_page.dart';
import 'features/hook_edit/hook_edit_page.dart';
import 'features/logs/logs_page.dart';
import 'features/script_edit/script_edit_page.dart';
import 'features/shell/home_shell.dart';
import 'features/smali/smali_page.dart';

final routerProvider = Provider<GoRouter>((ref) {
  return GoRouter(
    initialLocation: '/',
    routes: [
      GoRoute(path: '/', builder: (c, s) => const HomeShell(tab: 0)),
      GoRoute(path: '/records', builder: (c, s) => const HomeShell(tab: 1)),
      GoRoute(path: '/scripts', builder: (c, s) => const HomeShell(tab: 2)),
      GoRoute(path: '/settings', builder: (c, s) => const HomeShell(tab: 3)),
      GoRoute(
        path: '/app/:pkg',
        builder: (c, s) => AppDetailPage(
          pkg: s.pathParameters['pkg'] ?? '',
          initialTab: int.tryParse(s.uri.queryParameters['tab'] ?? '') ?? 0,
          initialLogScript: s.uri.queryParameters['script'] ?? '',
          initialCrashRecordId: int.tryParse(s.uri.queryParameters['crashRecordId'] ?? '') ?? 0,
        ),
      ),
      GoRoute(
        path: '/app/:pkg/hook',
        builder: (c, s) => HookEditPage(
          pkg: s.pathParameters['pkg'] ?? '',
          hookId: s.uri.queryParameters['id'],
          initialClassName: s.uri.queryParameters['className'] ?? '',
          initialMethodName: s.uri.queryParameters['methodName'] ?? '',
          initialParams: s.uri.queryParameters['params'] ?? '',
          initialMode: int.tryParse(s.uri.queryParameters['mode'] ?? '') ?? 0,
          initialFieldName: s.uri.queryParameters['fieldName'] ?? '',
          initialFieldType: s.uri.queryParameters['fieldType'] ?? '',
        ),
      ),
      GoRoute(
        path: '/app/:pkg/script',
        builder: (c, s) => ScriptEditPage(
          pkg: s.pathParameters['pkg'] ?? '',
          name: s.uri.queryParameters['name'],
        ),
      ),
      GoRoute(
        path: '/dex',
        builder: (c, s) => DexBrowserPage(
          initialPkg: s.uri.queryParameters['pkg'] ?? '',
          dumpBatch: s.uri.queryParameters['batch'] ?? '',
          dumpFile: s.uri.queryParameters['file'] ?? '',
        ),
      ),
      GoRoute(
        path: '/app/:pkg/dump',
        builder: (c, s) => DexDumpPage(pkg: s.pathParameters['pkg'] ?? ''),
      ),
      GoRoute(path: '/smali', builder: (c, s) => const SmaliPage()),
      GoRoute(path: '/logs', builder: (c, s) => const LogsPage()),
    ],
  );
});

class AndHookApp extends ConsumerWidget {
  const AndHookApp({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final settings = ref.watch(settingsProvider).value;
    final router = ref.watch(routerProvider);
    return MaterialApp.router(
      title: 'AndHook',
      debugShowCheckedModeBanner: false,
      theme: buildAndHookTheme(Brightness.light),
      darkTheme: buildAndHookTheme(Brightness.dark),
      themeMode: themeModeFor(settings?.theme ?? 'system'),
      routerConfig: router,
    );
  }
}