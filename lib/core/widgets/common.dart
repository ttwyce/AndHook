import 'dart:convert';

import 'package:flutter/services.dart';

import 'package:material_ui/material_ui.dart';


/// Installed-app icon decoded from base64 PNG, with a letter fallback.
class AppIcon extends StatelessWidget {
  const AppIcon({
    super.key,
    required this.icon,
    required this.label,
    this.size = 40,
    this.cacheKey,
  });

  final String icon;
  final String label;
  final double size;
  final String? cacheKey;

  static final Map<String, _DecodedIcon> _decodedCache = {};

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final text = label.trim();
    final fallback = Container(
      width: size,
      height: size,
      alignment: Alignment.center,
      decoration: BoxDecoration(
        color: scheme.primaryContainer,
        borderRadius: BorderRadius.circular(size * 0.24),
      ),
      child: Text(
        text.isNotEmpty ? text.substring(0, 1).toUpperCase() : '?',
        style: TextStyle(
          fontWeight: FontWeight.w700,
          fontSize: size * 0.42,
          color: scheme.onPrimaryContainer,
        ),
      ),
    );
    if (icon.isEmpty) return fallback;
    try {
      final key = cacheKey ?? '$label:${icon.length}';
      final cached = _decodedCache[key];
      final Uint8List bytes;
      if (cached != null && cached.source == icon) {
        bytes = cached.bytes;
      } else {
        bytes = base64Decode(icon);
        if (_decodedCache.length > 256) _decodedCache.clear();
        _decodedCache[key] = _DecodedIcon(icon, bytes);
      }
      return ClipRRect(
        borderRadius: BorderRadius.circular(size * 0.24),
        child: Image.memory(
          bytes,
          width: size,
          height: size,
          fit: BoxFit.cover,
          gaplessPlayback: true,
          errorBuilder: (_, _, _) => fallback,
        ),
      );
    } catch (_) {
      return fallback;
    }
  }
}

class _DecodedIcon {
  const _DecodedIcon(this.source, this.bytes);
  final String source;
  final Uint8List bytes;
}

class EmptyState extends StatelessWidget {
  const EmptyState({
    super.key,
    required this.icon,
    required this.title,
    this.subtitle = '',
    this.actionLabel,
    this.onAction,
  });

  final IconData icon;
  final String title;
  final String subtitle;
  final String? actionLabel;
  final VoidCallback? onAction;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Center(
      child: Padding(
        padding: const EdgeInsets.all(32),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Icon(icon, size: 56, color: scheme.outline),
            const SizedBox(height: 12),
            Text(title, style: Theme.of(context).textTheme.titleMedium),
            if (subtitle.isNotEmpty) ...[
              const SizedBox(height: 6),
              Text(
                subtitle,
                textAlign: TextAlign.center,
                style: Theme.of(context)
                    .textTheme
                    .bodySmall
                    ?.copyWith(color: scheme.outline),
              ),
            ],
            if (actionLabel != null && onAction != null) ...[
              const SizedBox(height: 12),
              TextButton.icon(
                onPressed: onAction,
                icon: const Icon(Icons.refresh, size: 16),
                label: Text(actionLabel!),
              ),
            ],
          ],
        ),
      ),
    );
  }
}

class SectionCard extends StatelessWidget {
  const SectionCard({
    super.key,
    this.title,
    this.trailing,
    required this.child,
    this.padding = const EdgeInsets.all(12),
  });

  final String? title;
  final Widget? trailing;
  final Widget child;
  final EdgeInsets padding;

  @override
  Widget build(BuildContext context) {
    return Card(
      margin: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
      child: Padding(
        padding: padding,
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            if (title != null)
              Padding(
                padding: const EdgeInsets.only(bottom: 8),
                child: Row(
                  children: [
                    Expanded(
                      child: Text(
                        title!,
                        style: Theme.of(context)
                            .textTheme
                            .titleSmall
                            ?.copyWith(fontWeight: FontWeight.w600),
                      ),
                    ),
                    ?trailing,
                  ],
                ),
              ),
            child,
          ],
        ),
      ),
    );
  }
}

class Pill extends StatelessWidget {
  const Pill({super.key, required this.label, this.color, this.icon});

  final String label;
  final Color? color;
  final IconData? icon;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final c = color ?? scheme.primary;
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 3),
      decoration: BoxDecoration(
        color: c.withValues(alpha: 0.12),
        borderRadius: BorderRadius.circular(20),
        border: Border.all(color: c.withValues(alpha: 0.4)),
      ),
      child: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          if (icon != null) ...[
            Icon(icon, size: 12, color: c),
            const SizedBox(width: 3),
          ],
          Text(label, style: TextStyle(fontSize: 11, color: c, fontWeight: FontWeight.w600)),
        ],
      ),
    );
  }
}

void showSnack(BuildContext context, String message) {
  ScaffoldMessenger.of(context)
    ..hideCurrentSnackBar()
    ..showSnackBar(SnackBar(content: Text(message)));
}

/// Monospace scrollable text block used for JSON / logs / code previews.
class MonoBlock extends StatelessWidget {
  const MonoBlock(this.text, {super.key, this.maxHeight = 320});

  final String text;
  final double maxHeight;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Container(
      width: double.infinity,
      constraints: BoxConstraints(maxHeight: maxHeight),
      padding: const EdgeInsets.all(10),
      decoration: BoxDecoration(
        color: scheme.surfaceContainerHighest.withValues(alpha: 0.6),
        borderRadius: BorderRadius.circular(8),
      ),
      child: SingleChildScrollView(
        child: SelectableText(
          text,
          style: const TextStyle(fontFamily: 'monospace', fontSize: 12, height: 1.4),
        ),
      ),
    );
  }
}

/// Pretty prints raw JSON text when possible.
String prettyJson(String raw) {
  if (raw.trim().isEmpty) return '';
  try {
    return const JsonEncoder.withIndent('  ').convert(jsonDecode(raw));
  } catch (_) {
    return raw;
  }
}

/// Confirmation dialog used for destructive actions (delete / clear / replace import).
Future<bool> confirmDialog(
  BuildContext context,
  String title, {
  String message = '',
  bool destructive = false,
}) async {
  final scheme = Theme.of(context).colorScheme;
  final ok = await showDialog<bool>(
    context: context,
    builder: (ctx) => AlertDialog(
      title: Text(title),
      content: message.isEmpty ? null : Text(message),
      actions: [
        TextButton(onPressed: () => Navigator.pop(ctx, false), child: const Text('取消')),
        FilledButton(
          style: destructive
              ? FilledButton.styleFrom(backgroundColor: scheme.error, foregroundColor: scheme.onError)
              : null,
          onPressed: () => Navigator.pop(ctx, true),
          child: const Text('确定'),
        ),
      ],
    ),
  );
  return ok == true;
}

Future<void> copyToClipboard(BuildContext context, String text) async {
  await Clipboard.setData(ClipboardData(text: text));
  if (context.mounted) showSnack(context, '已复制 / Copied');
}

String formatBytes(int n) {
  if (n < 1024) return '$n B';
  if (n < 1024 * 1024) return '${(n / 1024).toStringAsFixed(1)} KB';
  return '${(n / 1024 / 1024).toStringAsFixed(2)} MB';
}

/// Converts a smali/JVM type descriptor to a Java type name.
String descriptorToJavaType(String d) {
  var dims = 0;
  var i = 0;
  while (i < d.length && d[i] == '[') {
    dims++;
    i++;
  }
  final rest = d.substring(i);
  String base;
  if (rest.startsWith('L') && rest.endsWith(';') && rest.length > 2) {
    base = rest.substring(1, rest.length - 1).replaceAll('/', '.');
  } else {
    base = const {
      'V': 'void',
      'Z': 'boolean',
      'B': 'byte',
      'S': 'short',
      'C': 'char',
      'I': 'int',
      'J': 'long',
      'F': 'float',
      'D': 'double',
    }[rest] ??
        rest;
  }
  return base + ('[]' * dims);
}

/// "(Ljava/lang/String;I)V" → "java.lang.String,int"
String paramsFromMethodDescriptor(String desc) {
  final start = desc.indexOf('(');
  final end = desc.indexOf(')');
  if (start < 0 || end <= start) return '';
  final inner = desc.substring(start + 1, end);
  final out = <String>[];
  var i = 0;
  while (i < inner.length) {
    final s = i;
    while (i < inner.length && inner[i] == '[') {
      i++;
    }
    if (i >= inner.length) break;
    if (inner[i] == 'L') {
      final e = inner.indexOf(';', i);
      if (e < 0) break;
      i = e + 1;
    } else {
      i++;
    }
    out.add(descriptorToJavaType(inner.substring(s, i)));
  }
  return out.join(',');
}
