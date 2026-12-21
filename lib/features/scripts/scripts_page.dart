import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:material_ui/material_ui.dart';

import '../../core/bridge/core_bridge.dart';
import '../../core/models/models.dart';
import '../../core/state/providers.dart';
import '../../core/script_import.dart';
import '../../core/widgets/common.dart';

class ScriptsPage extends ConsumerStatefulWidget {
  const ScriptsPage({super.key});

  @override
  ConsumerState<ScriptsPage> createState() => _ScriptsPageState();
}

class _ScriptsPageState extends ConsumerState<ScriptsPage> {
  bool _loading = true;
  String? _error;
  List<InstalledApp> _apps = const [];
  Map<String, List<Script>> _scripts = {};

  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load() async {
    final bridge = ref.read(bridgeProvider);
    try {
      final raw = await bridge.invoke(
        'appList',
        {'includeSystem': false, 'limit': 500, 'includeIcons': false, 'configuredOnly': true},
      );
      final apps = asMapList(asMap(raw)['apps']).map(InstalledApp.fromJson).toList();
      final interesting = apps.where((a) => a.configured || a.enabled || a.scriptCount > 0).toList();
      final scripts = <String, List<Script>>{};
      final targets = interesting.take(30).toList();
      // The backend read lane has several workers now, so fetch scripts in small
      // parallel batches instead of serializing 30 round trips.
      for (var i = 0; i < targets.length; i += 4) {
        final batch = targets.sublist(i, i + 4 > targets.length ? targets.length : i + 4);
        final results = await Future.wait(batch.map((a) async {
          try {
            final r = await bridge.invoke('listScripts', {'pkg': a.pkg});
            return MapEntry(a.pkg, asMapList(asMap(r)['scripts']).map(Script.fromJson).toList());
          } catch (_) {
            return MapEntry(a.pkg, <Script>[]);
          }
        }));
        for (final e in results) {
          scripts[e.key] = e.value;
        }
      }
      if (!mounted) return;
      setState(() {
        _apps = interesting;
        _scripts = scripts;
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
                            _pickAppThenNew();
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

  Future<String?> _pickApp([String title = '选择目标应用']) async {
    if (_apps.isEmpty) await _load();
    if (!mounted) return null;
    if (_apps.isEmpty) {
      showSnack(context, '请先在首页开启某个应用的开关');
      return null;
    }
    return showModalBottomSheet<String>(
      context: context,
      showDragHandle: true,
      builder: (ctx) => ListView(
        shrinkWrap: true,
        children: [
          ListTile(title: Text(title, style: const TextStyle(fontWeight: FontWeight.w600))),
          ..._apps.map((a) => ListTile(
                leading: CircleAvatar(child: Text((a.label.isNotEmpty ? a.label : a.pkg).substring(0, 1).toUpperCase())),
                title: Text(a.label.isNotEmpty ? a.label : a.pkg),
                subtitle: Text(a.pkg),
                onTap: () => Navigator.pop(ctx, a.pkg),
              )),
        ],
      ),
    );
  }

  Future<void> _pickAppThenNew() async {
    final pkg = await _pickApp();
    if (pkg == null || !mounted) return;
    context.push('/app/${Uri.encodeComponent(pkg)}/script');
  }

  Future<void> _pickAppThenImport() async {
    final pkg = await _pickApp('选择要导入脚本的应用');
    if (pkg == null || !mounted) return;
    final existing = (_scripts[pkg] ?? const <Script>[])
        .where((e) => !e.generated)
        .map((e) => e.name)
        .toList();
    final count = await showImportScriptSheet(
      context: context,
      bridge: ref.read(bridgeProvider),
      pkg: pkg,
      existingNames: existing,
      onImported: () async {},
    );
    if (count > 0 && mounted) await _load();
  }

  @override
  Widget build(BuildContext context) {
    final s = ref.watch(stringsProvider);
    final scheme = Theme.of(context).colorScheme;
    return Scaffold(
      appBar: AppBar(
        title: Text(s.t('脚本仓库', 'Script repository')),
        actions: [
          IconButton(icon: const Icon(Icons.file_upload_outlined), tooltip: s.t('导入脚本', 'Import script'), onPressed: _pickAppThenImport),
          IconButton(icon: const Icon(Icons.auto_awesome), tooltip: s.templates, onPressed: _showTemplates),
          IconButton(icon: const Icon(Icons.refresh), tooltip: s.refresh, onPressed: _load),
        ],
      ),
      floatingActionButton: FloatingActionButton.extended(
        heroTag: 'scripts-new-script',
        onPressed: _pickAppThenNew,
        icon: const Icon(Icons.add),
        label: Text(s.newScript),
      ),
      body: _loading
          ? const Center(child: CircularProgressIndicator())
          : _error != null
              ? EmptyState(icon: Icons.error_outline, title: s.failed, subtitle: _error!)
              : _apps.isEmpty
                  ? EmptyState(
                      icon: Icons.code_off,
                      title: s.t('还没有配置脚本的应用', 'No apps with scripts yet'),
                      subtitle: s.t('先在首页开启应用，再新建或从模板导入脚本', 'Enable an app on Home, then add scripts'),
                    )
                  : RefreshIndicator(
                      onRefresh: _load,
                      child: ListView.builder(
                        padding: const EdgeInsets.only(bottom: 88),
                        itemCount: _apps.length,
                        itemBuilder: (ctx, i) {
                          final a = _apps[i];
                          final list = _scripts[a.pkg] ?? const <Script>[];
                          final userScripts = list.where((e) => !e.generated).toList();
                          final gen = list.where((e) => e.generated).toList();
                          return Card(
                            margin: const EdgeInsets.symmetric(horizontal: 12, vertical: 5),
                            child: InkWell(
                              onTap: () => context.push('/app/${Uri.encodeComponent(a.pkg)}'),
                              child: Padding(
                                padding: const EdgeInsets.all(12),
                                child: Column(
                                  crossAxisAlignment: CrossAxisAlignment.start,
                                  children: [
                                    Row(children: [
                                      CircleAvatar(radius: 16, child: Text((a.label.isNotEmpty ? a.label : a.pkg).substring(0, 1).toUpperCase())),
                                      const SizedBox(width: 8),
                                      Expanded(
                                        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                                          Text(a.label.isNotEmpty ? a.label : a.pkg, style: const TextStyle(fontWeight: FontWeight.w600)),
                                          Text(a.pkg, style: TextStyle(fontSize: 11, color: scheme.outline)),
                                        ]),
                                      ),
                                      if (a.injected) const Pill(label: '已注入', color: Colors.green),
                                    ]),
                                    const SizedBox(height: 8),
                                    if (userScripts.isEmpty && gen.isEmpty)
                                      Text(s.t('暂无脚本', 'No scripts'), style: TextStyle(fontSize: 12, color: scheme.outline))
                                    else
                                      Wrap(spacing: 6, runSpacing: 4, children: [
                                        if (gen.isNotEmpty) const Pill(label: '__generated__.js', color: Colors.deepPurple, icon: Icons.auto_awesome),
                                        ...userScripts.map((sc) => Pill(
                                              label: sc.name,
                                              color: sc.enabled ? (sc.loaded ? Colors.green : scheme.primary) : scheme.outline,
                                              icon: sc.enabled ? (sc.loaded ? Icons.bolt : Icons.check) : Icons.pause,
                                            )),
                                      ]),
                                  ],
                                ),
                              ),
                            ),
                          );
                        },
                      ),
                    ),
    );
  }
}
