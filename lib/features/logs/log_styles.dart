import 'package:material_ui/material_ui.dart';

import '../../core/models/models.dart';

/// Shared semantic colors / icons for all five log levels (app + engine pages).
Color logLevelColor(BuildContext context, String level) {
  final dark = Theme.of(context).brightness == Brightness.dark;
  switch (normalizeLogLevel(level)) {
    case 'debug':
      return dark ? const Color(0xFF94A3B8) : const Color(0xFF64748B);
    case 'info':
      return dark ? const Color(0xFF60A5FA) : const Color(0xFF2563EB);
    case 'warn':
      return dark ? const Color(0xFFFBBF24) : const Color(0xFFD97706);
    case 'error':
      return dark ? const Color(0xFFF87171) : const Color(0xFFDC2626);
    default:
      return dark ? const Color(0xFFFB7185) : const Color(0xFFB91C1C);
  }
}

IconData logLevelIcon(String level) {
  switch (normalizeLogLevel(level)) {
    case 'debug':
      return Icons.code;
    case 'info':
      return Icons.info_outline;
    case 'warn':
      return Icons.warning_amber;
    case 'error':
      return Icons.error_outline;
    default:
      return Icons.report_problem_outlined;
  }
}

String logLevelLabel(String level) => normalizeLogLevel(level).toUpperCase();

String logSourceLabel(String source) {
  switch (source.trim().toLowerCase()) {
    case 'session':
      return '会话';
    case 'engine':
      return '引擎';
    case 'script':
    default:
      return '脚本';
  }
}

String logSourceParam(String label) {
  switch (label) {
    case '会话':
      return 'session';
    case '引擎':
      return 'engine';
    default:
      return 'script';
  }
}

String formatTimeMs(int millis) {
  if (millis <= 0) return '-';
  final dt = DateTime.fromMillisecondsSinceEpoch(millis);
  String two(int n) => n.toString().padLeft(2, '0');
  String three(int n) => n.toString().padLeft(3, '0');
  return '${two(dt.month)}-${two(dt.day)} ${two(dt.hour)}:${two(dt.minute)}:${two(dt.second)}.${three(dt.millisecond)}';
}

String formatDuration(int? ms) {
  if (ms == null || ms < 0) return '-';
  final s = ms ~/ 1000;
  final h = s ~/ 3600;
  final m = (s % 3600) ~/ 60;
  final sec = s % 60;
  if (h > 0) return '${h}h${m.toString().padLeft(2, '0')}m';
  if (m > 0) return '${m}m${sec.toString().padLeft(2, '0')}s';
  return '${sec}s';
}
