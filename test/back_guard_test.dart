import 'package:andhook/features/shell/back_guard.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  test('BackGuard exits only on a second press inside the window', () {
    final g = BackGuard(window: const Duration(seconds: 2));
    final t0 = DateTime(2026, 12, 21, 10, 0, 0);
    expect(g.onBackPressed(t0), isFalse);
    expect(g.onBackPressed(t0.add(const Duration(milliseconds: 1200))), isTrue);
    // Window resets after a confirmed exit attempt.
    expect(g.onBackPressed(t0.add(const Duration(milliseconds: 1300))), isFalse);
  });

  test('BackGuard ignores presses outside the window and resets on tab switch', () {
    final g = BackGuard(window: const Duration(seconds: 2));
    final t0 = DateTime(2026, 12, 21, 10, 0, 0);
    expect(g.onBackPressed(t0), isFalse);
    expect(g.onBackPressed(t0.add(const Duration(milliseconds: 2100))), isFalse);
    expect(g.onBackPressed(t0.add(const Duration(milliseconds: 3000))), isTrue);

    g.reset();
    expect(g.onBackPressed(t0.add(const Duration(seconds: 4))), isFalse);
    expect(g.onBackPressed(t0.add(const Duration(milliseconds: 4500))), isTrue);
  });
}
