import 'dart:convert';

import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:material_ui/material_ui.dart';

import '../../core/i18n.dart';
import '../../core/models/models.dart';
import '../../core/state/providers.dart';
import '../../core/widgets/common.dart';

const kAppVersion = '0.2.23';

class SettingsPage extends ConsumerWidget {
  const SettingsPage({super.key});

  Future<void> _patch(BuildContext context, WidgetRef ref,
      Settings Function(Settings) change) async {
    try {
      await ref.read(settingsProvider.notifier).patch(change);
    } catch (e) {
      if (context.mounted) showSnack(context, '$e');
    }
  }

  Future<void> _editText(BuildContext context, WidgetRef ref,
      {required String title,
      required String initial,
      required bool numeric,
      required Settings Function(Settings, String) apply}) async {
    final ctrl = TextEditingController(text: initial);
    final ok = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: Text(title),
        content: TextField(
          controller: ctrl,
          autofocus: true,
          keyboardType: numeric ? TextInputType.number : TextInputType.text,
        ),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx, false), child: const Text('Cancel')),
          FilledButton(onPressed: () => Navigator.pop(ctx, true), child: const Text('OK')),
        ],
      ),
    );
    if (ok == true && context.mounted) {
      await _patch(context, ref, (s) => apply(s, ctrl.text.trim()));
    }
  }

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final s = ref.watch(stringsProvider);
    final async = ref.watch(settingsProvider);
    final status = ref.watch(statusProvider).value;
    return Scaffold(
      appBar: AppBar(title: Text(s.settings)),
      body: async.when(
        loading: () => const Center(child: CircularProgressIndicator()),
        error: (e, _) => EmptyState(icon: Icons.error_outline, title: s.failed, subtitle: '$e'),
        data: (settings) => ListView(
          padding: const EdgeInsets.only(bottom: 32),
          children: [
            _injectionSection(context, ref, s, settings, status),
            _behaviorSection(context, ref, s, settings),
            _scriptSection(context, ref, s, settings),
            _recordSection(context, ref, s, settings),
            _mcpSection(context, ref, s, settings, status),
            _toolsSection(context, ref, s, settings),
            _appearanceSection(context, ref, s, settings),
            _aboutSection(context, ref, s, status),
          ],
        ),
      ),
    );
  }

  Widget _injectionSection(BuildContext context, WidgetRef ref, S s,
      Settings settings, EngineStatus? status) {
    final external = settings.injectMode == 'external';
    final server = status?.server;
    final embedded = status?.embedded;
    return SectionCard(
      title: s.settingsInjection,
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          SegmentedButton<String>(
            segments: [
              ButtonSegment(
                  value: 'external',
                  icon: const Icon(Icons.cable),
                  label: Text(s.external, overflow: TextOverflow.ellipsis)),
              ButtonSegment(
                  value: 'embedded',
                  icon: const Icon(Icons.memory),
                  label: Text(s.embedded, overflow: TextOverflow.ellipsis)),
            ],
            selected: {settings.injectMode},
            onSelectionChanged: (v) async {
              await _patch(context, ref, (cur) => cur.copyWith(injectMode: v.first));
              if (context.mounted) {
                await _invoke(context, ref, 'setInjectMode', {
                  'mode': v.first,
                  'host': settings.host,
                  'port': settings.port,
                });
              }
            },
          ),
          const SizedBox(height: 8),
          if (external) ...[
            ListTile(
              dense: true,
              contentPadding: EdgeInsets.zero,
              title: Text(s.host),
              subtitle: Text(settings.host),
              trailing: const Icon(Icons.edit_outlined),
              onTap: () => _editText(context, ref,
                  title: s.host,
                  initial: settings.host,
                  numeric: false,
                  apply: (cur, v) => cur.copyWith(host: v)),
            ),
            ListTile(
              dense: true,
              contentPadding: EdgeInsets.zero,
              title: Text(s.port),
              subtitle: Text('${settings.port}'),
              trailing: const Icon(Icons.edit_outlined),
              onTap: () => _editText(context, ref,
                  title: s.port,
                  initial: '${settings.port}',
                  numeric: true,
                  apply: (cur, v) => cur.copyWith(port: int.tryParse(v) ?? cur.port)),
            ),
            Row(
              children: [
                Expanded(
                  child: OutlinedButton.icon(
                    icon: const Icon(Icons.wifi_tethering),
                    label: Text(s.testConnection),
                    onPressed: () async {
                      final r = await _invoke(context, ref, 'testConnection', {
                        'host': settings.host,
                        'port': settings.port,
                      });
                      if (r is Map && context.mounted) {
                        showSnack(
                            context,
                            r['ok'] == true
                                ? '${s.connected} · ${r['version'] ?? ''}'
                                : '${s.disconnected} · ${r['error'] ?? ''}');
                      }
                    },
                  ),
                ),
                const SizedBox(width: 8),
                Expanded(
                  child: FilledButton.icon(
                    icon: Icon(server?.connected == true ? Icons.link_off : Icons.link),
                    label: Text(server?.connected == true ? s.disconnect : s.connect),
                    onPressed: () => _invoke(
                        context, ref, server?.connected == true ? 'stopServer' : 'startServer', {
                      'host': settings.host,
                      'port': settings.port,
                    }),
                  ),
                ),
              ],
            ),
            const SizedBox(height: 6),
            Text(
              server?.connected == true
                  ? '${s.connected} · frida ${server?.version ?? ''}'
                  : '${s.disconnected}${(server?.error ?? '').isNotEmpty ? ' · ${server!.error}' : ''}',
              style: Theme.of(context).textTheme.bodySmall,
            ),
          ] else ...[
            ListTile(
              dense: true,
              contentPadding: EdgeInsets.zero,
              title: Text(s.port),
              subtitle: Text('${settings.embeddedPort}'),
              trailing: const Icon(Icons.edit_outlined),
              onTap: () => _editText(context, ref,
                  title: s.port,
                  initial: '${settings.embeddedPort}',
                  numeric: true,
                  apply: (cur, v) => cur.copyWith(embeddedPort: int.tryParse(v) ?? cur.embeddedPort)),
            ),
            Row(
              children: [
                Expanded(
                  child: FilledButton.icon(
                    icon: Icon(embedded?.running == true ? Icons.stop : Icons.play_arrow),
                    label: Text(embedded?.running == true ? s.stop : s.start),
                    onPressed: () async {
                      final wasRunning = embedded?.running == true;
                      final r = await _invoke(context, ref, wasRunning ? 'stopEmbedded' : 'startEmbedded', {
                        'port': settings.embeddedPort,
                      });
                      if (r is Map && context.mounted) {
                        showSnack(
                            context,
                            wasRunning
                                ? s.saved
                                : '${s.running} · pid ${r['pid'] ?? 0} · ${r['version'] ?? ''}');
                      }
                    },
                  ),
                ),
              ],
            ),
            const SizedBox(height: 6),
            Text(
              '${embedded?.running == true ? s.running : s.stop} · port ${embedded?.port ?? settings.embeddedPort}'
              '${(embedded?.version ?? '').isNotEmpty ? ' · frida ${embedded!.version}' : ''}',
              style: Theme.of(context).textTheme.bodySmall,
            ),
          ],
        ],
      ),
    );
  }

  Widget _behaviorSection(BuildContext context, WidgetRef ref, S s, Settings settings) {
    return SectionCard(
      title: s.settingsBehavior,
      padding: const EdgeInsets.symmetric(vertical: 4),
      child: Column(
        children: [
          SwitchListTile(
            dense: true,
            title: Text(s.autostart),
            value: settings.autostart,
            onChanged: (v) => _patch(context, ref, (c) => c.copyWith(autostart: v)),
          ),
          SwitchListTile(
            dense: true,
            title: Text(s.autoAttach),
            value: settings.autoAttach,
            onChanged: (v) => _patch(context, ref, (c) => c.copyWith(autoAttach: v)),
          ),
          SwitchListTile(
            dense: true,
            title: Text(s.t('新应用默认自动脱壳', 'Auto dex dump for new apps')),
            subtitle: Text(s.t('默认关闭；仅对之后新增/启用的应用生效，已有应用保持不变', 'Off by default; applies to newly configured apps only')),
            value: settings.autoDexDumpDefault,
            onChanged: (v) => _patch(context, ref, (c) => c.copyWith(autoDexDumpDefault: v)),
          ),
          SwitchListTile(
            dense: true,
            title: Text(s.autoRelaunch),
            value: settings.autoRelaunch,
            onChanged: (v) => _patch(context, ref, (c) => c.copyWith(autoRelaunch: v)),
          ),
          SwitchListTile(
            dense: true,
            title: Text(s.spawnRelaunch),
            subtitle: Text(s.spawnRelaunchDesc),
            value: settings.spawnRelaunch,
            onChanged: (v) => _patch(context, ref, (c) => c.copyWith(spawnRelaunch: v)),
          ),
          SwitchListTile(
            dense: true,
            title: Text(s.injectSuccessNotify),
            subtitle: Text(s.injectSuccessNotifyDesc),
            value: settings.notifyOnInjectSuccess,
            onChanged: (v) => _patch(context, ref, (c) => c.copyWith(notifyOnInjectSuccess: v)),
          ),
          SwitchListTile(
            dense: true,
            title: Text(s.backGuard),
            subtitle: Text(s.backGuardDesc),
            value: settings.backGuard,
            onChanged: (v) => _patch(context, ref, (c) => c.copyWith(backGuard: v)),
          ),
          ListTile(
            dense: true,
            title: Text(s.fuseThreshold),
            subtitle: Text('${settings.fuseThreshold}'),
            trailing: const Icon(Icons.edit_outlined),
            onTap: () => _editText(context, ref,
                title: s.fuseThreshold,
                initial: '${settings.fuseThreshold}',
                numeric: true,
                apply: (c, v) => c.copyWith(fuseThreshold: int.tryParse(v) ?? c.fuseThreshold)),
          ),
        ],
      ),
    );
  }

  Widget _scriptSection(BuildContext context, WidgetRef ref, S s, Settings settings) {
    return SectionCard(
      title: s.settingsScript,
      padding: const EdgeInsets.symmetric(vertical: 4),
      child: SwitchListTile(
        dense: true,
        title: Text(s.prelude),
        subtitle: const Text('frida-java-bridge'),
        value: settings.prelude,
        onChanged: (v) => _patch(context, ref, (c) => c.copyWith(prelude: v)),
      ),
    );
  }

  Widget _recordSection(BuildContext context, WidgetRef ref, S s, Settings settings) {
    return SectionCard(
      title: s.settingsRecord,
      padding: const EdgeInsets.symmetric(vertical: 4),
      child: Column(
        children: [
          ListTile(
            dense: true,
            title: Text(s.maxRecordsMb),
            subtitle: Text('${settings.maxRecordsMb} MB'),
            trailing: const Icon(Icons.edit_outlined),
            onTap: () => _editText(context, ref,
                title: s.maxRecordsMb,
                initial: '${settings.maxRecordsMb}',
                numeric: true,
                apply: (c, v) => c.copyWith(maxRecordsMb: int.tryParse(v) ?? c.maxRecordsMb)),
          ),
          SwitchListTile(
            dense: true,
            title: Text(s.recordStack),
            value: settings.recordStack,
            onChanged: (v) => _patch(context, ref, (c) => c.copyWith(recordStack: v)),
          ),
          SwitchListTile(
            dense: true,
            title: Text(s.recordBase64),
            value: settings.recordBase64,
            onChanged: (v) => _patch(context, ref, (c) => c.copyWith(recordBase64: v)),
          ),
          SwitchListTile(
            dense: true,
            title: Text(s.recordHex),
            value: settings.recordHex,
            onChanged: (v) => _patch(context, ref, (c) => c.copyWith(recordHex: v)),
          ),
        ],
      ),
    );
  }

  Widget _mcpSection(
      BuildContext context, WidgetRef ref, S s, Settings settings, EngineStatus? status) {
    final mcp = status?.mcp;
    final token = settings.mcpToken;
    final config = {
      'mcpServers': {
        'andhook': {
          'type': 'http',
          'url': 'http://127.0.0.1:${settings.mcpPort}/mcp',
          'headers': {'Authorization': 'Bearer $token'},
        }
      }
    };
    return SectionCard(
      title: s.settingsMcp,
      padding: const EdgeInsets.symmetric(vertical: 4),
      child: Column(
        children: [
          SwitchListTile(
            dense: true,
            title: Text(s.mcpEnabled),
            subtitle: Text(
                '${mcp?.running == true ? s.mcpRunning : s.mcpStopped} · ${s.mcpTools}: ${mcp?.toolCount ?? 0} · :${mcp?.port ?? settings.mcpPort}'),
            value: settings.mcpEnabled,
            onChanged: (v) => _patch(context, ref, (c) => c.copyWith(mcpEnabled: v)),
          ),
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 2),
            child: Row(children: [
              Expanded(
                child: OutlinedButton.icon(
                  icon: const Icon(Icons.play_arrow, size: 18),
                  label: Text(s.t('启动 MCP', 'Start MCP')),
                  onPressed: () => _invoke(context, ref, 'mcpStart', {
                    'port': settings.mcpPort,
                    'lan': settings.mcpLan,
                  }),
                ),
              ),
              const SizedBox(width: 8),
              Expanded(
                child: OutlinedButton.icon(
                  icon: const Icon(Icons.stop, size: 18),
                  label: Text(s.t('停止 MCP', 'Stop MCP')),
                  onPressed: () => _invoke(context, ref, 'mcpStop', {}),
                ),
              ),
            ]),
          ),
          if (mcp != null)
            Padding(
              padding: const EdgeInsets.fromLTRB(12, 4, 12, 0),
              child: Text(
                '${mcp.running ? 'http://127.0.0.1:${mcp.port}/mcp' : s.mcpStopped} · requests ${mcp.requests}'
                '${mcp.tokenFingerprint.isNotEmpty ? ' · token fp ${mcp.tokenFingerprint}' : ''}',
                style: Theme.of(context).textTheme.bodySmall,
              ),
            ),
          ListTile(
            dense: true,
            title: Text(s.port),
            subtitle: Text('${settings.mcpPort}'),
            trailing: const Icon(Icons.edit_outlined),
            onTap: () => _editText(context, ref,
                title: s.port,
                initial: '${settings.mcpPort}',
                numeric: true,
                apply: (c, v) => c.copyWith(mcpPort: int.tryParse(v) ?? c.mcpPort)),
          ),
          SwitchListTile(
            dense: true,
            title: Text(s.mcpLan),
            value: settings.mcpLan,
            onChanged: (v) => _patch(context, ref, (c) => c.copyWith(mcpLan: v)),
          ),
          ListTile(
            dense: true,
            title: Text(s.mcpToken),
            subtitle: Text(token.isEmpty
                ? '-'
                : '${token.substring(0, 8)}…${token.substring(token.length - 6)}'),
            trailing: Row(
              mainAxisSize: MainAxisSize.min,
              children: [
                IconButton(
                  tooltip: s.copy,
                  icon: const Icon(Icons.copy),
                  onPressed: () async {
                    await Clipboard.setData(ClipboardData(text: token));
                    if (context.mounted) showSnack(context, s.copied);
                  },
                ),
                IconButton(
                  tooltip: s.reset,
                  icon: const Icon(Icons.refresh),
                  onPressed: () async {
                    await _invoke(context, ref, 'resetMcpToken', {});
                    await ref.read(settingsProvider.notifier).reload();
                  },
                ),
              ],
            ),
          ),
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 4),
            child: Row(
              children: [
                Expanded(
                  child: OutlinedButton.icon(
                    icon: const Icon(Icons.content_copy),
                    label: Text(s.mcpCopyConfig),
                    onPressed: () async {
                      await Clipboard.setData(
                          ClipboardData(text: const JsonEncoder.withIndent('  ').convert(config)));
                      if (context.mounted) showSnack(context, s.copied);
                    },
                  ),
                ),
              ],
            ),
          ),
        ],
      ),
    );
  }

  Widget _toolsSection(BuildContext context, WidgetRef ref, S s, Settings settings) {
    return SectionCard(
      title: s.t('工具与数据', 'Tools & data'),
      padding: const EdgeInsets.symmetric(vertical: 4),
      child: Column(children: [
        ListTile(
          dense: true,
          leading: const Icon(Icons.article_outlined),
          title: Text(s.t('软件内日志', 'App logs')),
          subtitle: Text(s.t('查看日志并一键导出分享诊断包', 'View logs and export/share diagnostics')),
          trailing: const Icon(Icons.chevron_right),
          onTap: () => context.push('/logs'),
        ),
        ListTile(
          dense: true,
          leading: const Icon(Icons.info_outline),
          title: Text(s.t('设备信息', 'Device info')),
          onTap: () async {
            final r = await _invoke(context, ref, 'deviceInfo', {});
            if (r is Map && context.mounted) {
              await showDialog<void>(
                context: context,
                builder: (ctx) => AlertDialog(
                  title: Text(s.t('设备信息', 'Device info')),
                  content: SizedBox(width: double.maxFinite, child: MonoBlock(prettyJson(jsonEncode(r)), maxHeight: 360)),
                  actions: [TextButton(onPressed: () => Navigator.pop(ctx), child: Text(s.close))],
                ),
              );
            }
          },
        ),
        ListTile(
          dense: true,
          leading: const Icon(Icons.health_and_safety_outlined),
          title: Text(s.t('运行诊断', 'Run diagnostics')),
          subtitle: Text(s.t('server / su / frida_version / conflicts', 'server / su / frida_version / conflicts')),
          onTap: () async {
            final check = await showModalBottomSheet<String>(
              context: context,
              showDragHandle: true,
              builder: (ctx) => ListView(
                shrinkWrap: true,
                children: [
                  for (final c in ['server', 'su', 'frida_version', 'conflicts'])
                    ListTile(title: Text(c), onTap: () => Navigator.pop(ctx, c)),
                ],
              ),
            );
            if (check == null || !context.mounted) return;
            final r = await _invoke(context, ref, 'diagRun', {'check': check});
            if (r is Map && context.mounted) {
              await showDialog<void>(
                context: context,
                builder: (ctx) => AlertDialog(
                  title: Text('diag: $check'),
                  content: SizedBox(width: double.maxFinite, child: MonoBlock(prettyJson(jsonEncode(r)), maxHeight: 380)),
                  actions: [TextButton(onPressed: () => Navigator.pop(ctx), child: Text(s.close))],
                ),
              );
            }
          },
        ),
        ListTile(
          dense: true,
          leading: const Icon(Icons.ios_share),
          title: Text(s.t('导出配置 JSON', 'Export config JSON')),
          onTap: () async {
            final r = await _invoke(context, ref, 'configExport', {});
            if (r is Map && context.mounted) {
              final text = const JsonEncoder.withIndent('  ').convert(r);
              await showDialog<void>(
                context: context,
                builder: (ctx) => AlertDialog(
                  title: Text(s.t('导出配置', 'Export config')),
                  content: SizedBox(width: double.maxFinite, child: MonoBlock(text, maxHeight: 360)),
                  actions: [
                    TextButton(onPressed: () => Navigator.pop(ctx), child: Text(s.close)),
                    FilledButton.icon(
                      icon: const Icon(Icons.copy, size: 18),
                      label: Text(s.copy),
                      onPressed: () async {
                        await Clipboard.setData(ClipboardData(text: text));
                        if (ctx.mounted) showSnack(ctx, s.copied);
                      },
                    ),
                  ],
                ),
              );
            }
          },
        ),
        ListTile(
          dense: true,
          leading: const Icon(Icons.download_outlined),
          title: Text(s.t('导入配置 JSON', 'Import config JSON')),
          onTap: () async {
            final ctrl = TextEditingController();
            final ok = await showDialog<bool>(
              context: context,
              builder: (ctx) => AlertDialog(
                title: Text(s.t('导入配置', 'Import config')),
                content: SizedBox(
                  width: double.maxFinite,
                  child: TextField(
                    controller: ctrl,
                    maxLines: 10,
                    style: const TextStyle(fontFamily: 'monospace', fontSize: 12),
                    decoration: InputDecoration(hintText: '{"schema":"andhook-config/0.2",...}', border: const OutlineInputBorder()),
                  ),
                ),
                actions: [
                  TextButton(onPressed: () => Navigator.pop(ctx, false), child: Text(s.cancel)),
                  FilledButton(onPressed: () => Navigator.pop(ctx, true), child: Text('merge')),
                  FilledButton(
                    style: FilledButton.styleFrom(backgroundColor: Theme.of(ctx).colorScheme.error),
                    onPressed: () => Navigator.pop(ctx, true),
                    child: const Text('replace'),
                  ),
                ],
              ),
            );
            if (ok != true || ctrl.text.trim().isEmpty || !context.mounted) return;
            final replace = !ctrl.text.contains('"mode": "merge"') && ctrl.text.trim().startsWith('{');
            try {
              final parsed = jsonDecode(ctrl.text);
              if (parsed is! Map) throw const FormatException('需要 JSON 对象');
              // merge by default; long-press style explicit choice via confirm below
              final doReplace = await confirmDialog(
                context,
                s.t('以 replace 模式导入？', 'Import in replace mode?'),
                message: s.t('replace 会删除未包含在导入数据中的应用配置；选择“取消”则按 merge 合并。', 'replace removes app configs not present in the import; Cancel = merge.'),
                destructive: true,
              );
              if (!context.mounted) return;
              final r = await _invoke(context, ref, 'configImport', {
                'data': Map<String, dynamic>.from(parsed),
                'mode': doReplace ? 'replace' : 'merge',
              });
              if (r != null && context.mounted) {
                showSnack(context, '${s.saved}: ${(r as Map)['appsImported'] ?? 0} apps');
                await ref.read(settingsProvider.notifier).reload();
              }
            } catch (e) {
              if (context.mounted) showSnack(context, 'JSON 解析失败: $e');
            }
            if (replace) {}
          },
        ),
      ]),
    );
  }

  Widget _appearanceSection(BuildContext context, WidgetRef ref, S s, Settings settings) {
    return SectionCard(
      title: s.settingsAppearance,
      padding: const EdgeInsets.symmetric(vertical: 4),
      child: Column(
        children: [
          ListTile(
            dense: true,
            title: Text(s.theme),
            trailing: DropdownButton<String>(
              value: settings.theme,
              underline: const SizedBox.shrink(),
              items: [
                DropdownMenuItem(value: 'system', child: Text(s.themeSystem)),
                DropdownMenuItem(value: 'light', child: Text(s.themeLight)),
                DropdownMenuItem(value: 'dark', child: Text(s.themeDark)),
              ],
              onChanged: (v) {
                if (v != null) _patch(context, ref, (c) => c.copyWith(theme: v));
              },
            ),
          ),
          ListTile(
            dense: true,
            title: Text(s.language),
            trailing: DropdownButton<String>(
              value: settings.locale,
              underline: const SizedBox.shrink(),
              items: [
                DropdownMenuItem(value: 'zh', child: Text(s.chinese)),
                DropdownMenuItem(value: 'en', child: Text(s.english)),
              ],
              onChanged: (v) {
                if (v != null) _patch(context, ref, (c) => c.copyWith(locale: v));
              },
            ),
          ),
        ],
      ),
    );
  }

  Widget _aboutSection(BuildContext context, WidgetRef ref, S s, EngineStatus? status) {
    return SectionCard(
      title: s.settingsAbout,
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text('${s.aboutVersion}: $kAppVersion'),
          const SizedBox(height: 4),
          Text(
              '${s.aboutFrida}: ${status?.fridaVersion.isNotEmpty == true ? status!.fridaVersion : '-'}'),
          const SizedBox(height: 4),
          const SelectableText('https://github.com/ttwyce/AndHook · Apache-2.0'),
          const SizedBox(height: 8),
          Row(
            children: [
              OutlinedButton.icon(
                icon: const Icon(Icons.hub_outlined),
                label: Text(s.dexBrowser),
                onPressed: () => context.push('/dex'),
              ),
              const SizedBox(width: 8),
              OutlinedButton.icon(
                icon: const Icon(Icons.code),
                label: Text(s.smaliToConfig),
                onPressed: () => context.push('/smali'),
              ),
            ],
          ),
        ],
      ),
    );
  }

  Future<dynamic> _invoke(
      BuildContext context, WidgetRef ref, String method, Map<String, dynamic> args) async {
    try {
      final r = await ref.read(bridgeProvider).invoke(method, args);
      await ref.read(statusProvider.notifier).refresh();
      return r;
    } catch (e) {
      if (context.mounted) showSnack(context, e.toString());
      return null;
    }
  }
}