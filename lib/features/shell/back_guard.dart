/// Double-back guard: the first press arms a short window, a second press inside
/// [window] confirms exit. Pure logic so it can be unit tested without timers.
class BackGuard {
  BackGuard({this.window = const Duration(seconds: 2)});

  final Duration window;
  DateTime? _lastPressedAt;

  DateTime? get lastPressedAt => _lastPressedAt;

  /// Returns true when this press should actually exit the app.
  bool onBackPressed(DateTime now) {
    final last = _lastPressedAt;
    _lastPressedAt = now;
    if (last == null) return false;
    final diff = now.difference(last);
    if (diff.isNegative || diff > window) return false;
    _lastPressedAt = null;
    return true;
  }

  void reset() => _lastPressedAt = null;
}
