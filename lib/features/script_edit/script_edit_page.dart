import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:material_ui/material_ui.dart';

class ScriptEditPage extends ConsumerWidget {
  const ScriptEditPage({super.key, required this.pkg, this.name});
  final String pkg;
  final String? name;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    return Scaffold(appBar: AppBar(title: Text(pkg)), body: const SizedBox());
  }
}
