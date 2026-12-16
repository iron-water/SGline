import 'dart:math' as math;

import '../../core/model/ids.dart';
import '../../core/model/stroke.dart';

/// Accumulates pointer samples into a stroke.
///
/// Resamples densely spaced input (digitisers can report 200+ Hz) so files stay
/// small without visible quality loss, and fills pressure for devices that
/// report none.
class StrokeSampler {
  StrokeSampler({
    required this.style,
    required this.color,
    required this.brush,
    this.minDistance = 0.7,
    this.pressureKnown = true,
    this.startAt,
  });

  final StrokeStyle style;
  final String color;
  final BrushKind brush;
  final double minDistance;

  /// False for mouse/touch: pressure is simulated from velocity instead.
  final bool pressureKnown;
  bool _simulatedPressure = false;

  final DateTime? startAt;
  final List<InkPoint> _points = [];
  InkPoint? _last;
  bool _closed = false;

  // Preview reads only the samples it hasn't consumed. No mutable list escapes.
  InkPoint pointAt(int index) => _points[index];
  late final strokeStyle = style.copyWith(
    size: brush == BrushKind.highlighter ? style.size * 4 : style.size,
    simulatePressure: !pressureKnown,
  );
  InkPoint? get last => _last;
  int get length => _points.length;

  /// Adds (or thickens) the point at [x], [y].
  bool add({
    required double x,
    required double y,
    double? pressure,
    double tilt = -1,
    double? velocity,
  }) {
    if (_closed) return false;
    final p = pressure != null && pressure >= 0
        ? pressure
        : (pressureKnown ? 0.5 : _simulate(velocity ?? 0));
    final point = InkPoint(x, y, p, tilt);
    if (_last == null) {
      _points.add(point);
      _last = point;
      return true;
    }
    final dx = x - _last!.x;
    final dy = y - _last!.y;
    final dist = math.sqrt(dx * dx + dy * dy);
    if (dist < minDistance) {
      // Move the last point a little so slow strokes still gain geometry.
      if (_points.length == 1 && dist > 0.15) {
        _points[0] = InkPoint(
          (x + _points[0].x) / 2,
          (y + _points[0].y) / 2,
          point.pressure,
          tilt,
        );
        return true;
      }
      return false;
    }
    _points.add(point);
    _last = point;
    return true;
  }

  /// Velocity-based pressure fallback (fast = thin), matches the feel of
  /// perfect-freehand's own simulation closely enough to look natural.
  double _simulate(double velocity) {
    if (velocity <= 0) return 0.5;
    final v = velocity.clamp(0.0, 3.0) / 3.0;
    _simulatedPressure = true;
    return (1.0 - v * 0.65).clamp(0.15, 1.0);
  }

  bool get usedSimulatedPressure => _simulatedPressure;

  /// Finalises and returns the stroke, or null if it was a single tap that did
  /// not move (callers decide whether to insert a dot).
  InkStroke? finish({bool allowDot = true}) {
    _closed = true;
    if (_points.isEmpty) return null;
    if (_points.length == 1) {
      if (!allowDot) return null;
      final p = _points.first;
      // A tap becomes a short vertical segment so it renders as a dot.
      return _stroke([
        InkPoint(p.x, p.y, p.pressure, p.tilt),
        InkPoint(p.x + 0.01, p.y + 0.01, p.pressure, p.tilt),
      ]);
    }
    return _stroke(_points);
  }

  InkStroke? cancel() {
    _closed = true;
    return null;
  }

  InkStroke _stroke(List<InkPoint> points) => InkStroke(
    id: Ids.next(),
    brush: brush,
    color: color,
    style: strokeStyle,
    points: points,
  );
}
