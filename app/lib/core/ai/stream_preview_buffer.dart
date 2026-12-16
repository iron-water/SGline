import 'dart:async';

/// Coalesces visual updates without dropping the final source text.
/// The transport and persisted result remain unthrottled.
class StreamPreviewBuffer {
  StreamPreviewBuffer(
    this.onPreview, {
    this.interval = const Duration(milliseconds: 80),
  });

  final void Function(String) onPreview;
  final Duration interval;
  Timer? _timer;
  String _latest = '';
  bool _disposed = false;

  void add(String value) {
    if (_disposed) return;
    _latest = value;
    _timer ??= Timer(interval, flush);
  }

  void flush() {
    _timer?.cancel();
    _timer = null;
    if (!_disposed) onPreview(_latest);
  }

  void clear() {
    _timer?.cancel();
    _timer = null;
    _latest = '';
  }

  void dispose() {
    clear();
    _disposed = true;
  }
}
