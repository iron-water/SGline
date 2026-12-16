import 'dart:math' as math;
import 'dart:ui';

import '../../core/model/stroke.dart';
import '../input/stroke_sampler.dart';

/// Wet ink only. Grow one filled ribbon from the samples received since the
/// last paint; do not copy the input or run perfect-freehand on its prefix on
/// every pointer move. One fill also avoids dark seams in a translucent marker.
/// The persisted stroke still uses all original samples and its normal outline.
class LiveTrail {
  LiveTrail(this.sampler);

  final StrokeSampler sampler;
  // Each chunk is a pair of continuous edges, NOT a disk and a quadrilateral
  // per point. Thousands of overlapping curves in one path are cheap to append
  // on the UI isolate but expensive to tessellate on the raster thread.
  static const _chunk = 48;
  final _prefix = Path();
  final _upper = <Offset>[], _lower = <Offset>[];
  Path _display = Path();
  int _count = 0;
  InkPoint? _first;
  Offset _tip = Offset.zero;
  Offset? _normal;
  double _radius = 0;

  Path get path {
    if (sampler.length == 0) return _display;
    // Slow sub-threshold motion can nudge the sampler's very first point.
    if (_count <= 1 && !identical(_first, sampler.pointAt(0))) {
      _prefix.reset();
      _upper.clear();
      _lower.clear();
      _normal = null;
      _count = 0;
      _first = sampler.pointAt(0);
    }
    if (_count == sampler.length) return _display;
    final style = sampler.strokeStyle;
    for (; _count < sampler.length; _count++) {
      final p = sampler.pointAt(_count);
      final next = Offset(p.x, p.y);
      final r = style.size * (0.5 + style.thinning * (p.pressure - 0.5));
      if (_count > 0) {
        final delta = next - _tip;
        if (delta.distanceSquared > 0) {
          final n = Offset(-delta.dy, delta.dx) / delta.distance;
          final previous = _normal;
          var edge = n * _radius;
          if (previous == null) {
            _prefix.addOval(Rect.fromCircle(center: _tip, radius: _radius));
          } else {
            final dot = previous.dx * n.dx + previous.dy * n.dy;
            if (dot < -.5) {
              // A tight reversal needs a round join rather than a miter spike.
              _prefix.addOval(Rect.fromCircle(center: _tip, radius: _radius));
            } else {
              edge = (previous + n) * (_radius / math.max(.75, 1 + dot));
            }
          }
          _upper.add(_tip - edge);
          _lower.add(_tip + edge);
          if (_upper.length == _chunk) {
            _prefix.addPolygon([..._upper, ..._lower.reversed], true);
            // Share the cross-section with the next strip; one fill means a
            // translucent marker never double-paints a joint.
            _upper.removeRange(0, _chunk - 1);
            _lower.removeRange(0, _chunk - 1);
          }
          _normal = n;
        }
      }
      _tip = next;
      _radius = r;
    }
    final result = Path.from(_prefix);
    if (_normal case final n?) {
      result.addPolygon([
        ..._upper,
        _tip - n * _radius,
        _tip + n * _radius,
        ..._lower.reversed,
      ], true);
    }
    result.addOval(Rect.fromCircle(center: _tip, radius: _radius));
    return _display = result;
  }
}
