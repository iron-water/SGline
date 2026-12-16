import 'dart:async';

import 'package:flutter/foundation.dart';

/// One measured phase, in microseconds.
class PerfSample {
  const PerfSample({
    required this.label,
    required this.micros,
    this.detail = const {},
  });

  final String label;
  final int micros;
  final Map<String, Object?> detail;

  double get millis => micros / 1000.0;

  Map<String, Object?> toJson() => {
    'label': label,
    'us': micros,
    if (detail.isNotEmpty) 'detail': detail,
  };

  @override
  String toString() {
    final tail = detail.isEmpty
        ? ''
        : ' ${detail.entries.map((e) => '${e.key}=${e.value}').join(' ')}';
    return '$label=${millis.toStringAsFixed(2)}ms$tail';
  }
}

/// In-app stopwatch that reports every phase on one line.
///
/// The line is printed with a stable tag so the whole measurement can be
/// recovered from `adb logcat` without a debugger attached:
///
/// ```
/// adb logcat -s SGlinePerf
/// ```
///
/// Rendering frames are *not* measured here — Flutter cannot measure its own
/// raster time from Dart. Frame cost is captured separately via
/// `adb shell dumpsys gfxinfo app.sgline.notes`.
class PerfTrace {
  PerfTrace(this.name);

  final String name;
  final List<PerfSample> samples = [];
  final Stopwatch _total = Stopwatch();
  bool _running = false;

  /// Print every trace to logcat. Tests turn this off.
  static bool echoToLog = kDebugMode || !kIsWeb;

  void start() {
    samples.clear();
    _total
      ..reset()
      ..start();
    _running = true;
  }

  /// Times [body] as one phase. An async phase measures wall time including
  /// awaits, which is what the user waits for.
  Future<T> phase<T>(
    String label,
    Future<T> Function() body, {
    Map<String, Object?> detail = const {},
  }) async {
    final watch = Stopwatch()..start();
    final value = await body();
    samples.add(
      PerfSample(
        label: label,
        micros: watch.elapsedMicroseconds,
        detail: {...detail, ..._extra(value)},
      ),
    );
    return value;
  }

  /// Times a synchronous phase (layout, index build, serialisation).
  T sync<T>(
    String label,
    T Function() body, {
    Map<String, Object?> detail = const {},
  }) {
    final watch = Stopwatch()..start();
    final value = body();
    samples.add(
      PerfSample(
        label: label,
        micros: watch.elapsedMicroseconds,
        detail: detail,
      ),
    );
    return value;
  }

  /// A phase whose duration is known (e.g. from a widget callback).
  void record(String label, int micros, [Map<String, Object?> detail = const {}]) {
    samples.add(PerfSample(label: label, micros: micros, detail: detail));
  }

  /// Sum of the recorded phases; the total includes phases not recorded.
  int get recordedMicros => samples.fold(0, (sum, s) => sum + s.micros);

  PerfSample? sampleOf(String label) {
    for (final sample in samples) {
      if (sample.label == label) return sample;
    }
    return null;
  }

  int? microsOf(String label) => sampleOf(label)?.micros;

  /// Ends the trace and emits one logcat line.
  String finish({Map<String, Object?> detail = const {}}) {
    if (_running) _total.stop();
    _running = false;
    final body = samples.map((s) => s.toString()).join(' | ');
    final line =
        'trace=$name total=${_total.elapsedMilliseconds}ms '
        'recorded=${(recordedMicros / 1000).toStringAsFixed(2)}ms '
        '${detail.entries.map((e) => '${e.key}=${e.value}').join(' ')} '
        '|| $body';
    if (echoToLog) debugPrint('SG_PERF $line');
    return line;
  }

  /// `[3, 5, 4]` → `3.0` (median). Even-length lists average the middle pair.
  static double median(List<num> values) {
    if (values.isEmpty) return 0;
    final sorted = [...values]..sort();
    final mid = sorted.length ~/ 2;
    if (sorted.length.isOdd) return sorted[mid].toDouble();
    return (sorted[mid - 1] + sorted[mid]) / 2.0;
  }

  static Map<String, Object?> _extra(Object? value) => switch (value) {
    int() => {'n': value},
    _ => const {},
  };
}
