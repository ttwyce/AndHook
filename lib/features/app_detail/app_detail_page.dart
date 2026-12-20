import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:material_ui/material_ui.dart';

class AppDetailPage extends ConsumerWidget {
  const AppDetailPage({super.key, required this.pkg});
  final String pkg;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    return Scaffold(appBar: AppBar(title: Text(pkg)), body: const SizedBox());
  }
}
