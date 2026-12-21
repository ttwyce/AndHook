import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:material_ui/material_ui.dart';

import '../../core/bridge/core_bridge.dart';
import '../../core/state/providers.dart';
import '../../core/widgets/common.dart';

class DexBrowserPage extends ConsumerStatefulWidget {
  const DexBrowserPage({
    super.key,
    this.initialPkg = '',
    this.dumpBatch = '',
    this.dumpFile = '',
  });
  final String initialPkg;
  final String dumpBatch;
  final String dumpFile;

  @override
  ConsumerState<DexBrowserPage> createState() => _DexBrowserPageState();
}

class _DexBrowserPageState extends ConsumerState<DexBrowserPage> {
  late final TextEditingController _pkgCtrl;
  final _queryCtrl = TextEditingController();
  List<Map<String, dynamic>> _apks = [];
  String _apk = '';
  String _file = '';
  List<Map<String, dynamic>> _classes = [];
  int _totalClasses = 0;
  int _matched = 0;
  bool _truncated = false;
  bool _loading = false;
  String? _error;

  bool get _dumpMode => widget.dumpBatch.isNotEmpty && widget.dumpFile.isNotEmpty;

  @override
  void initState() {
    super.initState();
    _pkgCtrl = TextEditingController(text: widget.initialPkg);
    if (_dumpMode) {
      _loadDumpFile();
    } else if (widget.initialPkg.isNotEmpty) {
      _loadFiles(widget.initialPkg);
    }
  }

  Future<void> _loadDumpFile() async {
    if (!_dumpMode) return;
    setState(() {
      _loading = true;
      _error = null;
    });
    try {
      final r = asMap(await ref.read(bridgeProvider).invoke('dexDumpParse', {
        'pkg': widget.initialPkg,
        'batch': widget.dumpBatch,
        'file': widget.dumpFile,
        'query': _queryCtrl.text.trim(),
        'limit': 200,
      }));
      if (!mounted) return;
      setState(() {
        _classes = asMapList(r['classes']);
        _totalClasses = r['totalClasses'] is int ? r['totalClasses'] as int : 0;
        _matched = r['matched'] is int ? r['matched'] as int : _classes.length;
        _truncated = r['truncated'] == true;
        _loading = false;
      });
    } catch (e) {
      if (!mounted) return;
      setState(() {
        _loading = false;
        _error = '$e';
      });
    }
  }

  @override
  void dispose() {
    _pkgCtrl.dispose();
    _queryCtrl.dispose();
    super.dispose();
  }

  Future<void> _loadFiles(String pkg) async {
    setState(() {
      _loading = true;
      _error = null;
    });
    try {
      final r = asMap(await ref.read(bridgeProvider).invoke('dexFiles', {'pkg': pkg.trim()}));
      final apks = asMapList(r['apks']);
      if (!mounted) return;
      setState(() {
        _apks = apks;
        _apk = apks.isNotEmpty ? '${apks.first['path']}' : '';
        final dexes = apks.isNotEmpty ? asMapList(asMap(apks.first)['dexes']) : <Map<String, dynamic>>[];
        _file = dexes.isNotEmpty ? '${dexes.first['name']}' : '';
        _classes = [];
        if (apks.isEmpty) {
          _loading = false;
          _error = '该应用没有可读取的 APK';
        }
      });
      if (_apk.isNotEmpty && _file.isNotEmpty) await _parse();
    } catch (e) {
      if (!mounted) return;
      setState(() {
        _loading = false;
        _error = '$e';
      });
    }
  }

  Future<void> _parse() async {
    if (_dumpMode) return _loadDumpFile();
    if (_apk.isEmpty || _file.isEmpty) return;
    setState(() {
      _loading = true;
      _error = null;
    });
    try {
      final r = asMap(await ref.read(bridgeProvider).invoke('dexParse', {
        'pkg': _pkgCtrl.text.trim(),
        'apk': _apk,
        'file': _file,
        'query': _queryCtrl.text.trim(),
        'limit': 200,
      }));
      if (!mounted) return;
      setState(() {
        _classes = asMapList(r['classes']);
        _totalClasses = r['totalClasses'] is int ? r['totalClasses'] as int : 0;
        _matched = r['matched'] is int ? r['matched'] as int : _classes.length;
        _truncated = r['truncated'] == true;
        _loading = false;
      });
    } catch (e) {
      if (!mounted) return;
      setState(() {
        _loading = false;
        _error = '$e';
      });
    }
  }

  List<Map<String, dynamic>> get _dexes {
    final a = _apks.where((e) => e['path'] == _apk);
    return a.isEmpty ? const [] : asMapList(a.first['dexes']);
  }

  void _hookMethod(Map<String, dynamic> cls, Map<String, dynamic> m) {
    final pkg = _pkgCtrl.text.trim();
    if (!pkg.contains('.')) {
      showSnack(context, '请先填写目标包名');
      return;
    }
    final desc = '${m['descriptor'] ?? ''}';
    final params = paramsFromMethodDescriptor(desc);
    context.push('/app/${Uri.encodeComponent(pkg)}/hook?className=${Uri.encodeComponent('${cls['javaName']}')}'
        '&methodName=${Uri.encodeComponent('${m['name']}')}'
        '&params=${Uri.encodeComponent(params)}&mode=0');
  }

  void _hookField(Map<String, dynamic> cls, Map<String, dynamic> f) {
    final pkg = _pkgCtrl.text.trim();
    if (!pkg.contains('.')) {
      showSnack(context, '请先填写目标包名');
      return;
    }
    final type = descriptorToJavaType('${f['descriptor'] ?? ''}');
    final isStatic = f['static'] == true;
    final mode = isStatic ? 3 : 4;
    context.push('/app/${Uri.encodeComponent(pkg)}/hook?className=${Uri.encodeComponent('${cls['javaName']}')}'
        '&mode=$mode&fieldName=${Uri.encodeComponent('${f['name']}')}'
        '&fieldType=${Uri.encodeComponent(type)}');
  }

  @override
  Widget build(BuildContext context) {
    final s = ref.watch(stringsProvider);
    final scheme = Theme.of(context).colorScheme;
    return Scaffold(
      appBar: AppBar(
        title: Text(_dumpMode ? '脱壳 DEX · ${widget.dumpFile}' : s.dexBrowser),
        actions: [
          if (!_dumpMode)
            IconButton(
              icon: const Icon(Icons.inventory_2_outlined),
              tooltip: '内存脱壳',
              onPressed: () {
                final pkg = _pkgCtrl.text.trim();
                if (!pkg.contains('.')) {
                  showSnack(context, '请先填写目标包名');
                  return;
                }
                context.push('/app/${Uri.encodeComponent(pkg)}/dump');
              },
            ),
        ],
      ),
      body: Column(children: [
        if (_dumpMode)
          Padding(
            padding: const EdgeInsets.fromLTRB(12, 8, 12, 4),
            child: Container(
              width: double.infinity,
              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
              decoration: BoxDecoration(
                color: scheme.secondaryContainer.withValues(alpha: 0.55),
                borderRadius: BorderRadius.circular(10),
              ),
              child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                Text('内存脱壳 · ${widget.initialPkg}', style: const TextStyle(fontSize: 13, fontWeight: FontWeight.w600)),
                const SizedBox(height: 2),
                Text('批次 ${widget.dumpBatch} · ${widget.dumpFile}', style: TextStyle(fontSize: 11, color: scheme.onSecondaryContainer)),
              ]),
            ),
          )
        else
          Padding(
            padding: const EdgeInsets.fromLTRB(12, 8, 12, 4),
            child: Row(children: [
              Expanded(
                child: TextField(
                  controller: _pkgCtrl,
                  decoration: const InputDecoration(
                    isDense: true,
                    labelText: '应用包名',
                    hintText: 'com.example.app',
                    border: OutlineInputBorder(),
                  ),
                  onSubmitted: (v) => _loadFiles(v),
                ),
              ),
              const SizedBox(width: 8),
              FilledButton(onPressed: () => _loadFiles(_pkgCtrl.text), child: const Text('加载')),
            ]),
          ),
        if (!_dumpMode && _apks.isNotEmpty)
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 12),
            child: Row(children: [
              Expanded(
                child: DropdownButton<String>(
                  isExpanded: true,
                  value: _apk,
                  items: _apks
                      .map((a) => DropdownMenuItem(value: '${a['path']}', child: Text('${a['name']}', overflow: TextOverflow.ellipsis, style: const TextStyle(fontSize: 12))))
                      .toList(),
                  onChanged: (v) {
                    if (v == null) return;
                    setState(() {
                      _apk = v;
                      final a = _apks.firstWhere((e) => e['path'] == v, orElse: () => {});
                      final dexes = asMapList(a['dexes']);
                      _file = dexes.isNotEmpty ? '${dexes.first['name']}' : '';
                    });
                    _parse();
                  },
                ),
              ),
              const SizedBox(width: 8),
              DropdownButton<String>(
                value: _file,
                items: _dexes
                    .map((d) => DropdownMenuItem(value: '${d['name']}', child: Text('${d['name']}', style: const TextStyle(fontSize: 12))))
                    .toList(),
                onChanged: (v) {
                  if (v == null) return;
                  setState(() => _file = v);
                  _parse();
                },
              ),
            ]),
          ),
        if (_dumpMode || _apks.isNotEmpty)
          Padding(
            padding: const EdgeInsets.fromLTRB(12, 6, 12, 4),
            child: Row(children: [
              Expanded(
                child: TextField(
                  controller: _queryCtrl,
                  onSubmitted: (_) => _parse(),
                  decoration: InputDecoration(
                    isDense: true,
                    prefixIcon: const Icon(Icons.search, size: 18),
                    hintText: '过滤类名（如 demo.A）',
                    border: OutlineInputBorder(borderRadius: BorderRadius.circular(20)),
                    suffixIcon: IconButton(icon: const Icon(Icons.arrow_forward), onPressed: _parse),
                  ),
                ),
              ),
              const SizedBox(width: 8),
              Text('$_matched / $_totalClasses 类', style: TextStyle(fontSize: 11, color: scheme.outline)),
            ]),
          ),
        if (_truncated)
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 12),
            child: Text('结果过多，仅显示前 ${_classes.length} 个类，请输入关键字缩小范围。', style: TextStyle(fontSize: 11, color: Colors.orange.shade800)),
          ),
        Expanded(
          child: _loading
              ? const Center(child: CircularProgressIndicator())
              : _error != null
                  ? EmptyState(icon: Icons.error_outline, title: '无法读取 DEX', subtitle: _error!)
                  : _classes.isEmpty
                      ? EmptyState(
                          icon: Icons.manage_search,
                          title: _dumpMode
                              ? s.t('没有匹配的类', 'No matching classes')
                              : (_pkgCtrl.text.isEmpty ? s.t('输入包名以读取 APK 中的 classes*.dex', 'Enter a package to read its DEX files') : s.t('没有匹配的类', 'No matching classes')),
                          subtitle: _dumpMode
                              ? '当前筛选条件下没有类，可清空关键字重试'
                              : '纯 Kotlin DEX 解析器 · 支持方法/字段列表与一键生成 Hook 配置',
                        )
                      : ListView.builder(
                          padding: const EdgeInsets.only(bottom: 32),
                          itemCount: _classes.length,
                          itemBuilder: (ctx, i) {
                            final cls = _classes[i];
                            final methods = asMapList(cls['methods']);
                            final fields = asMapList(cls['fields']);
                            return ExpansionTile(
                              tilePadding: const EdgeInsets.symmetric(horizontal: 14),
                              title: Text('${cls['javaName']}', style: const TextStyle(fontSize: 13, fontFamily: 'monospace', fontWeight: FontWeight.w600)),
                              subtitle: Text(
                                '${cls['isInterface'] == true ? 'interface' : 'class'} · extends ${cls['superclass']} · ${cls['methodCount']} methods / ${cls['fieldCount']} fields',
                                style: const TextStyle(fontSize: 11),
                                overflow: TextOverflow.ellipsis,
                              ),
                              childrenPadding: const EdgeInsets.only(left: 8, right: 8, bottom: 8),
                              children: [
                                if (methods.isEmpty && fields.isEmpty)
                                  const Padding(padding: EdgeInsets.all(8), child: Text('无方法/字段（可能为外部类或仅有注解）', style: TextStyle(fontSize: 11))),
                                for (final m in methods)
                                  ListTile(
                                    dense: true,
                                    visualDensity: VisualDensity.compact,
                                    title: Text('${m['name']}${m['descriptor']}', style: const TextStyle(fontSize: 12, fontFamily: 'monospace')),
                                    subtitle: Text([if (m['static'] == true) 'static', 'flags 0x${(m['accessFlags'] as int? ?? 0).toRadixString(16)}'].join(' · '), style: const TextStyle(fontSize: 10)),
                                    trailing: IconButton(
                                      icon: const Icon(Icons.add_circle_outline, size: 20),
                                      tooltip: '生成 Hook 配置',
                                      onPressed: () => _hookMethod(cls, m),
                                    ),
                                  ),
                                for (final f in fields)
                                  ListTile(
                                    dense: true,
                                    visualDensity: VisualDensity.compact,
                                    title: Text('${f['name']}: ${descriptorToJavaType('${f['descriptor']}')}', style: const TextStyle(fontSize: 12, fontFamily: 'monospace')),
                                    subtitle: Text([if (f['static'] == true) 'static', 'flags 0x${(f['accessFlags'] as int? ?? 0).toRadixString(16)}'].join(' · '), style: const TextStyle(fontSize: 10)),
                                    trailing: IconButton(
                                      icon: const Icon(Icons.add_circle_outline, size: 20),
                                      tooltip: '生成字段 Hook 配置',
                                      onPressed: () => _hookField(cls, f),
                                    ),
                                  ),
                              ],
                            );
                          },
                        ),
        ),
      ]),
    );
  }
}
