import 'dart:async';
import 'dart:convert';
import 'dart:ui' show FramePhase, FrameTiming;

import 'package:flutter/foundation.dart';
import 'package:flutter/scheduler.dart';

const _enabled = bool.fromEnvironment('SG_PERF');
const _limit = 10000;
bool _started = false;
final List<FrameTiming> _frames = [];

/// Opt-in, non-release-only frame timings. Contains no note or user data.
/// Invoke once after the Flutter binding is initialized.
void startFrameProbe() {
  if (!_enabled || kReleaseMode || _started) return;
  _started = true;
  SchedulerBinding.instance.addTimingsCallback((timings) {
    final remaining = _limit - _frames.length;
    if (remaining > 0) _frames.addAll(timings.take(remaining));
  });
  Timer.periodic(const Duration(seconds: 10), (_) {
    if (_frames.isEmpty) return;
    final frames = List<FrameTiming>.of(_frames);
    _frames.clear();
    final build = frames.map((f) => f.buildDuration.inMicroseconds).toList()
      ..sort();
    final raster = frames.map((f) => f.rasterDuration.inMicroseconds).toList()
      ..sort();
    final intervals = <int>[];
    for (var i = 1; i < frames.length; i++) {
      final delta =
          frames[i].timestampInMicroseconds(FramePhase.vsyncStart) -
          frames[i - 1].timestampInMicroseconds(FramePhase.vsyncStart);
      if (delta >= 0) intervals.add(delta);
    }
    intervals.sort();
    double ms(int micros) => micros / 1000;
    double? percentile(List<int> values, double p) =>
        values.isEmpty ? null : ms(values[((values.length - 1) * p).round()]);
    debugPrint(
      'SG_PERF ${jsonEncode({'frames': frames.length, 'buildP50': percentile(build, .50), 'buildP90': percentile(build, .90), 'buildP99': percentile(build, .99), 'rasterP50': percentile(raster, .50), 'rasterP90': percentile(raster, .90), 'rasterP99': percentile(raster, .99), 'maxBuild': ms(build.last), 'over16ms': build.where((v) => v > 16000).length, 'over33ms': build.where((v) => v > 33000).length, 'intervalP50': percentile(intervals, .50), 'intervalP90': percentile(intervals, .90), 'intervalP99': percentile(intervals, .99), 'unit': 'ms'})}',
    );
  });
}
