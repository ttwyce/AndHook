import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:material_ui/material_ui.dart';

import '../../core/bridge/core_bridge.dart';
import '../../core/models/models.dart';
import '../../core/state/providers.dart';
import '../../core/widgets/common.dart';

class HookEditPage extends ConsumerStatefulWidget {
  const HookEditPage({
    super.key,
    required this.pkg,
    this.hookId,
    this.initialClassName = '',
    this.initialMethodName = '',
    this.initialParams = '',
    this.initialMode = 0,
    this.initialFieldName = '',
    this.initialFieldType = '',
  });

  final String pkg;
  final String? hookId;
  final String initialClassName;
  final String initialMethodName;
  final String initialParams;
  final int initialMode;
  final String initialFieldName;
  final String initialFieldType;

  @override
  ConsumerState<HookEditPage> createState() => _HookEditPageState();
}

class _HookEditPageState extends ConsumerState<HookEditPage> {
  final _className = TextEditingController();
  final _methodName = TextEditingController();
  final _params = TextEditingController();
  final _fieldName = TextEditingController();
  final _fieldClassName = TextEditingController();
  final _resultValues = TextEditingController();
  final _returnClassName = TextEditingController();
  final _fieldType = TextEditingController();
  final _desc = TextEditingController();
  int _mode = 0;
  String _hookPoint = 'before';
  bool _enable = true;
  bool _loading = false;
  bool _saving = false;
  String _existingId = '';

  bool get _isEdit => _existingId.isNotEmpty;

  @override
  void initState() {
    super.initState();
    _mode = widget.initialMode.clamp(0, 10);
    _className.text = widget.initialClassName;
    _methodName.text = widget.initialMethodName;
    _params.text = widget.initialParams;
    _fieldName.text = widget.initialFieldName;
    _fieldType.text = widget.initialFieldType;
    if (widget.hookId != null && widget.hookId!.isNotEmpty) {
      _existingId = widget.hookId!;
      _loading = true;
      _loadExisting();
    }
  }

  Future<void> _loadExisting() async {
    try {
      final r = asMap(await ref.read(bridgeProvider).invoke('hookGet', {'pkg': widget.pkg, 'id': _existingId}));
      final hook = HookConfig.fromJson(asMap(r['hook']));
      if (!mounted) return;
      setState(() {
        _existingId = hook.id;
        _mode = hook.mode;
        _className.text = hook.className;
        _methodName.text = hook.methodName;
        _params.text = hook.params;
        _fieldName.text = hook.fieldName;
        _fieldClassName.text = hook.fieldClassName;
        _resultValues.text = hook.resultValues;
        _returnClassName.text = hook.returnClassName;
        _fieldType.text = hook.fieldType;
        _desc.text = hook.desc;
        _hookPoint = hook.hookPoint;
        _enable = hook.enable;
        _loading = false;
      });
    } catch (e) {
      if (!mounted) return;
      setState(() => _loading = false);
      showSnack(context, '$e');
    }
  }

  @override
  void dispose() {
    for (final c in [_className, _methodName, _params, _fieldName, _fieldClassName, _resultValues, _returnClassName, _fieldType, _desc]) {
      c.dispose();
    }
    super.dispose();
  }

  Future<void> _save() async {
    if (_className.text.trim().isEmpty) {
      showSnack(context, '类名不能为空');
      return;
    }
    if (HookMode.needsMethod(_mode) && _methodName.text.trim().isEmpty) {
      showSnack(context, '方法名不能为空');
      return;
    }
    if (HookMode.needsField(_mode) && _fieldName.text.trim().isEmpty) {
      showSnack(context, '字段名不能为空');
      return;
    }
    setState(() => _saving = true);
    final hook = HookConfig(
      id: _existingId,
      mode: _mode,
      className: _className.text.trim(),
      methodName: HookMode.needsMethod(_mode) ? _methodName.text.trim() : '',
      params: _params.text.trim(),
      fieldName: HookMode.needsField(_mode) ? _fieldName.text.trim() : '',
      fieldClassName: HookMode.needsFieldClass(_mode) ? _fieldClassName.text.trim() : '',
      resultValues: _resultValues.text,
      hookPoint: _hookPoint,
      returnClassName: HookMode.needsReturnClass(_mode) ? _returnClassName.text.trim() : '',
      fieldType: _fieldType.text.trim(),
      desc: _desc.text.trim(),
      enable: _enable,
    );
    try {
      final bridge = ref.read(bridgeProvider);
      if (_isEdit) {
        await bridge.invoke('hookUpdate', {'pkg': widget.pkg, 'id': _existingId, 'hook': hook.toJson()});
      } else {
        await bridge.invoke('hookAdd', {'pkg': widget.pkg, 'hook': hook.toJson()});
      }
      if (mounted) {
        showSnack(context, '已保存');
        context.pop();
      }
    } catch (e) {
      if (mounted) showSnack(context, '$e');
    } finally {
      if (mounted) setState(() => _saving = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final s = ref.watch(stringsProvider);
    final scheme = Theme.of(context).colorScheme;
    return Scaffold(
      appBar: AppBar(
        title: Text(_isEdit ? '编辑 Hook' : '新增 Hook'),
        actions: [
          IconButton(
            tooltip: s.save,
            icon: _saving
                ? const SizedBox(width: 18, height: 18, child: CircularProgressIndicator(strokeWidth: 2))
                : const Icon(Icons.check),
            onPressed: _saving ? null : _save,
          ),
        ],
      ),
      body: _loading
          ? const Center(child: CircularProgressIndicator())
          : ListView(
              padding: const EdgeInsets.fromLTRB(12, 8, 12, 32),
              children: [
                SectionCard(
                  title: widget.pkg,
                  child: Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
                    DropdownButtonFormField<int>(
                      initialValue: _mode,
                      decoration: const InputDecoration(labelText: 'Hook 模式', border: OutlineInputBorder(), isDense: true),
                      items: [
                        for (var m = 0; m <= 10; m++)
                          DropdownMenuItem(value: m, child: Text('$m · ${HookMode.nameOf(m)}', overflow: TextOverflow.ellipsis)),
                      ],
                      onChanged: (v) {
                        if (v != null) setState(() => _mode = v);
                      },
                    ),
                    const SizedBox(height: 6),
                    Text(HookMode.summary(_mode), style: TextStyle(fontSize: 12, color: scheme.outline)),
                    const SizedBox(height: 10),
                    _field(_className, '类名（如 com.demo.A 或 com.demo.Outer\$Inner）', required: true),
                    if (HookMode.needsMethod(_mode)) ...[
                      _field(_methodName, '方法名（构造方法写 <init>）', required: true),
                      _field(_params, '参数类型，逗号分隔（如 java.lang.String,int；留空=无参；* 通配）', hint: 'java.lang.String,int'),
                    ],
                    if (HookMode.needsField(_mode)) ...[
                      _field(_fieldName, '字段名', required: true),
                      _field(_fieldType, '字段类型（如 java.lang.String / int）'),
                    ],
                    if (HookMode.needsFieldClass(_mode)) _field(_fieldClassName, '字段所属类（静态字段，如 com.demo.A）'),
                    if (HookMode.needsResult(_mode))
                      _field(
                        _resultValues,
                        _mode == 1 ? '替换参数值（空位不改，如 java.lang.String:abc,123）' : '结果值（如 true / 123 / java.lang.String:text / JSON）',
                        multiline: true,
                      ),
                    if (HookMode.needsReturnClass(_mode)) _field(_returnClassName, '返回值类（JSON 转实例，如 com.demo.Result）'),
                    if (HookMode.needsHookPoint(_mode))
                      Padding(
                        padding: const EdgeInsets.only(bottom: 10),
                        child: SegmentedButton<String>(
                          segments: const [
                            ButtonSegment(value: 'before', label: Text('before（方法执行前）')),
                            ButtonSegment(value: 'after', label: Text('after（方法执行后）')),
                          ],
                          selected: {_hookPoint},
                          onSelectionChanged: (v) => setState(() => _hookPoint = v.first),
                        ),
                      ),
                    _field(_desc, '备注（可选）'),
                    SwitchListTile(
                      dense: true,
                      contentPadding: EdgeInsets.zero,
                      title: const Text('启用此条 Hook'),
                      value: _enable,
                      onChanged: (v) => setState(() => _enable = v),
                    ),
                    const SizedBox(height: 6),
                    FilledButton.icon(
                      icon: const Icon(Icons.save_outlined),
                      label: Text(s.saveAndApply),
                      onPressed: _saving ? null : _save,
                    ),
                  ]),
                ),
              ],
            ),
    );
  }

  Widget _field(TextEditingController c, String label, {bool required = false, bool multiline = false, String? hint}) {
    return Padding(
      padding: const EdgeInsets.only(bottom: 10),
      child: TextField(
        controller: c,
        minLines: multiline ? 2 : 1,
        maxLines: multiline ? 4 : 1,
        style: const TextStyle(fontSize: 13),
        decoration: InputDecoration(
          labelText: required ? '$label *' : label,
          hintText: hint,
          isDense: true,
          border: const OutlineInputBorder(),
        ),
      ),
    );
  }
}
