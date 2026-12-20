import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:material_ui/material_ui.dart';

class HookEditPage extends ConsumerWidget {
  const HookEditPage({super.key, required this.pkg, this.hookId});
  final String pkg;
  final String? hookId;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    return Scaffold(appBar: AppBar(title: Text(pkg)), body: const SizedBox());
  }
}
