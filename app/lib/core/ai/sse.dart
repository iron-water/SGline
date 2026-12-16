import 'dart:convert';

/// Incremental parser for OpenAI-style `text/event-stream` chat completions.
///
/// Feed decoded text chunks; each `data:` line is processed when complete, so a
/// JSON object split across network frames is never mis-parsed.
class SseDecoder {
  final StringBuffer _buffer = StringBuffer();
  bool _done = false;
  bool _finished = false;

  bool get isDone => _done;
  bool get isComplete => _done || _finished;

  /// Returns the incremental text deltas found in [chunk].
  ///
  /// Throws [FormatException] only for a `data:` line that is complete but not
  /// valid JSON, so callers can report a provider bug instead of hanging.
  List<String> add(String chunk) {
    if (_done) return const [];
    _buffer.write(chunk);
    final text = _buffer.toString();
    final out = <String>[];
    var consumed = 0;
    while (true) {
      final newline = text.indexOf('\n', consumed);
      if (newline < 0) break;
      final line = text.substring(consumed, newline).replaceAll('\r', '');
      consumed = newline + 1;
      final delta = _handleLine(line);
      if (delta != null && delta.isNotEmpty) out.add(delta);
      if (_done) break;
    }
    if (consumed > 0) {
      _buffer
        ..clear()
        ..write(text.substring(consumed));
    }
    return out;
  }

  /// Flushes a trailing partial line at end of stream.
  List<String> finish() {
    final rest = _buffer.toString().trim();
    _buffer.clear();
    if (rest.isEmpty || _done) return const [];
    final delta = _handleLine(rest);
    return delta == null || delta.isEmpty ? const [] : [delta];
  }

  String? _handleLine(String line) {
    if (line.isEmpty || line.startsWith(':')) return null;
    if (!line.startsWith('data:')) return null; // ignore id:, event:, retry:
    final payload = line.substring(5).trim();
    if (payload == '[DONE]') {
      _done = true;
      return null;
    }
    if (payload.isEmpty) return null;
    Object? json;
    try {
      json = jsonDecode(payload);
    } on FormatException {
      return null; // tolerate provider keep-alives / non-JSON pings
    }
    if (json is! Map) return null;
    final error = json['error'];
    if (error is Map) {
      throw StreamProviderError(
        error['message'] is String
            ? error['message'] as String
            : 'Provider stream error',
      );
    }
    final choices = json['choices'];
    if (choices is! List || choices.isEmpty) return null;
    final first = choices.first;
    if (first is! Map) return null;
    if (first['finish_reason'] != null) _finished = true;
    final delta = first['delta'];
    if (delta is Map && delta['content'] is String) {
      return delta['content'] as String;
    }
    // Some providers send full messages without `delta`.
    final message = first['message'];
    if (message is Map && message['content'] is String) {
      return first['finish_reason'] == null
          ? null
          : message['content'] as String;
    }
    return null;
  }
}

class StreamProviderError implements Exception {
  StreamProviderError(this.message);

  final String message;

  @override
  String toString() => message;
}
