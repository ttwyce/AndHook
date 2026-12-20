import 'dart:convert';

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:material_ui/material_ui.dart';

import '../../core/models/models.dart';
import '../../core/theme.dart';
import '../../core/state/providers.dart';
import '../../core/widgets/common.dart';

/// Bottom sheet with the full details of one record plus mark/read/delete actions.
Future<void> showRecordDetail(
  BuildContext context,
  WidgetRef ref,
  Record rec, {
  VoidCallback? onChanged,
}) async {
  final bridge = ref.read(bridgeProvider);
  await showModalBottomSheet<void>(
    context: context,
    isScrollControlled: true,
    showDragHandle: true,
    builder: (ctx) {
      final scheme = Theme.of(ctx).colorScheme;
      Widget row(String label, String value) {
        if (value.isEmpty) return const SizedBox.shrink();
        return Padding(
          padding: const EdgeInsets.only(bottom: 8),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(label, style: TextStyle(fontSize: 11, color: scheme.outline, fontWeight: FontWeight.w600)),
              const SizedBox(height: 2),
              SelectableText(value, style: const TextStyle(fontFamily: 'monospace', fontSize: 12)),
            ],
          ),
        );
      }

      return SafeArea(
        child: ConstrainedBox(
          constraints: BoxConstraints(maxHeight: MediaQuery.of(ctx).size.height * 0.82),
          child: SingleChildScrollView(
            padding: const EdgeInsets.fromLTRB(16, 0, 16, 16),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                Row(children: [
                  Pill(label: rec.type, color: scheme.primary),
                  if (rec.subType.isNotEmpty) ...[const SizedBox(width: 6), Pill(label: rec.subType, color: scheme.secondary)],
                  const Spacer(),
                  IconButton(
                    tooltip: '复制 JSON',
                    icon: const Icon(Icons.copy),
                    onPressed: () => copyToClipboard(ctx, const JsonEncoder.withIndent('  ').convert(rec.toJson())),
                  ),
                ]),
                if (rec.title.isNotEmpty) ...[
                  const SizedBox(height: 4),
                  SelectableText(rec.title, style: Theme.of(ctx).textTheme.titleMedium),
                ],
                const SizedBox(height: 8),
                row('时间 / 进程', '${formatTime(rec.time)} · pid ${rec.pid} · ${rec.pkg}'),
                row('脚本', rec.script),
                row('参数 params', rec.params),
                row('结果 result', rec.result),
                row('字段 field', rec.fieldName),
                row('附加 extra', prettyJson(rec.extra)),
                row('调用栈 stack', rec.stack),
                const SizedBox(height: 8),
                Row(children: [
                  Expanded(
                    child: OutlinedButton.icon(
                      icon: Icon(rec.read ? Icons.drafts_outlined : Icons.mark_email_read_outlined),
                      label: Text(rec.read ? '标为未读' : '标为已读'),
                      onPressed: () async {
                        await bridge.invoke('recordSetState', {'id': rec.id, 'read': !rec.read});
                        if (ctx.mounted) Navigator.pop(ctx);
                        onChanged?.call();
                      },
                    ),
                  ),
                  const SizedBox(width: 8),
                  Expanded(
                    child: OutlinedButton.icon(
                      icon: Icon(rec.marked ? Icons.bookmark_remove : Icons.bookmark_add_outlined),
                      label: Text(rec.marked ? '取消标记' : '标记'),
                      onPressed: () async {
                        await bridge.invoke('recordSetState', {'id': rec.id, 'marked': !rec.marked});
                        if (ctx.mounted) Navigator.pop(ctx);
                        onChanged?.call();
                      },
                    ),
                  ),
                ]),
                const SizedBox(height: 8),
                FilledButton.tonalIcon(
                  icon: const Icon(Icons.delete_outline),
                  label: const Text('删除此记录'),
                  onPressed: () async {
                    await bridge.invoke('recordDelete', {'id': rec.id});
                    if (ctx.mounted) Navigator.pop(ctx);
                    onChanged?.call();
                  },
                ),
              ],
            ),
          ),
        ),
      );
    },
  );
}
