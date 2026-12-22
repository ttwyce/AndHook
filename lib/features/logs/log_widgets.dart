import 'package:material_ui/material_ui.dart';

import '../../core/models/models.dart';
import 'log_styles.dart';

/// Colored, compact level badge used in log rows, filters and session cards.
class LogLevelBadge extends StatelessWidget {
  const LogLevelBadge({super.key, required this.level, this.compact = false});
  final String level;
  final bool compact;

  @override
  Widget build(BuildContext context) {
    final lv = normalizeLogLevel(level);
    final color = logLevelColor(context, lv);
    return Container(
      padding: EdgeInsets.symmetric(horizontal: compact ? 5 : 6, vertical: compact ? 1 : 2),
      decoration: BoxDecoration(
        color: color.withValues(alpha: 0.14),
        borderRadius: BorderRadius.circular(4),
        border: Border.all(color: color.withValues(alpha: 0.45)),
      ),
      child: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          Icon(logLevelIcon(lv), size: compact ? 10 : 11, color: color),
          const SizedBox(width: 2),
          Text(
            logLevelLabel(lv),
            style: TextStyle(fontSize: compact ? 9 : 10, fontWeight: FontWeight.w700, color: color, height: 1.2),
          ),
        ],
      ),
    );
  }
}

class LogTile extends StatelessWidget {
  const LogTile({
    super.key,
    required this.log,
    this.onTap,
    this.showSession = false,
    this.sourceLabel,
  });

  final LogLine log;
  final VoidCallback? onTap;
  final bool showSession;

  /// Overrides the source chip (e.g. the global engine log page).
  final String? sourceLabel;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final lv = normalizeLogLevel(log.level);
    final color = logLevelColor(context, lv);
    final resolvedSource = sourceLabel ?? (log.source == 'script' && log.script.isNotEmpty
        ? log.script
        : logSourceLabel(log.source));
    return InkWell(
      onTap: onTap,
      child: Container(
        decoration: BoxDecoration(
          border: Border(left: BorderSide(color: color, width: 3)),
        ),
        padding: const EdgeInsets.fromLTRB(8, 6, 12, 6),
        child: Row(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Padding(
              padding: const EdgeInsets.only(top: 1),
              child: LogLevelBadge(level: lv, compact: true),
            ),
            const SizedBox(width: 8),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Wrap(
                    spacing: 6,
                    runSpacing: 2,
                    crossAxisAlignment: WrapCrossAlignment.center,
                    children: [
                      Text(
                        formatTimeMs(log.ts),
                        style: TextStyle(fontSize: 10, color: scheme.outline, fontFamily: 'monospace'),
                      ),
                      if (log.pid > 0)
                        Text('PID ${log.pid}', style: TextStyle(fontSize: 10, color: scheme.outline)),
                      if (showSession && log.sessionId > 0)
                        Text('#${log.sessionId}', style: TextStyle(fontSize: 10, color: scheme.primary)),
                      Container(
                        padding: const EdgeInsets.symmetric(horizontal: 5, vertical: 1),
                        decoration: BoxDecoration(
                          color: scheme.surfaceContainerHighest.withValues(alpha: 0.7),
                          borderRadius: BorderRadius.circular(4),
                        ),
                        child: Text(
                          resolvedSource,
                          style: TextStyle(fontSize: 10, color: scheme.onSurfaceVariant),
                        ),
                      ),
                    ],
                  ),
                  const SizedBox(height: 3),
                  SelectableText(
                    log.message,
                    style: TextStyle(
                      fontFamily: 'monospace',
                      fontSize: 12.5,
                      height: 1.35,
                      color: lv == 'fatal' ? color : scheme.onSurface,
                      fontWeight: lv == 'fatal' ? FontWeight.w600 : FontWeight.normal,
                    ),
                  ),
                ],
              ),
            ),
          ],
        ),
      ),
    );
  }
}
