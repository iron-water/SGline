import 'dart:math' as math;

import '../../core/model/ids.dart';
import '../../core/model/stroke.dart';

/// Result of an eraser gesture segment. All output is deterministic so the
/// editor can record a single undo step for a whole erase drag.
class EraseResult {
  const EraseResult({required this.removedIds, required this.added});

  final List<String> removedIds;
  final List<InkStroke> added;

  bool get isEmpty => removedIds.isEmpty && added.isEmpty;
  int get strokeDelta => added.length - removedIds.length;
}

class StrokeEraser {
  /// Whole-stroke erase: removes every stroke whose outline touches the segment.
  static EraseResult eraseWhole(
    List<InkStroke> strokes, {
    required double x0,
    required double y0,
    required double x1,
    required double y1,
    required double radius,
  }) {
    final removed = <String>[];
    for (final stroke in strokes) {
      if (_segmentHitsStroke(stroke, x0, y0, x1, y1, radius)) {
        removed.add(stroke.id);
      }
    }
    return EraseResult(removedIds: removed, added: const []);
  }

  /// Area erase: splits strokes at the eraser circle, keeping the surviving
  /// pieces as new strokes (new ids so redo/undo are unambiguous).
  static EraseResult eraseArea(
    List<InkStroke> strokes, {
    required double x0,
    required double y0,
    required double x1,
    required double y1,
    required double radius,
  }) {
    final removed = <String>[];
    final added = <InkStroke>[];
    for (final stroke in strokes) {
      if (!_segmentHitsStroke(stroke, x0, y0, x1, y1, radius)) continue;
      final pieces = _split(stroke, x0, y0, x1, y1, radius);
      if (pieces.length == 1 && _samePoints(pieces.first, stroke.points)) {
        continue; // grazing the outline without removing samples is a no-op
      }
      removed.add(stroke.id);
      for (final piece in pieces) {
        if (piece.length < 2) continue;
        added.add(
          InkStroke(
            id: Ids.next(),
            brush: stroke.brush,
            color: stroke.color,
            style: stroke.style,
            points: piece,
          ),
        );
      }
    }
    return EraseResult(removedIds: removed, added: added);
  }

  static bool _samePoints(List<InkPoint> a, List<InkPoint> b) {
    if (a.length != b.length) return false;
    for (var i = 0; i < a.length; i++) {
      if (!identical(a[i], b[i]) && a[i] != b[i]) return false;
    }
    return true;
  }

  static List<List<InkPoint>> _split(
    InkStroke stroke,
    double x0,
    double y0,
    double x1,
    double y1,
    double radius,
  ) {
    final pieces = <List<InkPoint>>[];
    var current = <InkPoint>[];
    final pts = stroke.points;
    final left = math.min(x0, x1) - radius, right = math.max(x0, x1) + radius;
    final top = math.min(y0, y1) - radius, bottom = math.max(y0, y1) + radius;
    void append(InkPoint p) {
      if (current.isEmpty || current.last.x != p.x || current.last.y != p.y) {
        current.add(p);
      }
    }

    void flush() {
      if (current.length >= 2) pieces.add(current);
      current = <InkPoint>[];
    }

    InkPoint pointAt(InkPoint a, InkPoint b, double t) => InkPoint(
      a.x + (b.x - a.x) * t,
      a.y + (b.y - a.y) * t,
      a.pressure + (b.pressure - a.pressure) * t,
      a.tilt + (b.tilt - a.tilt) * t,
    );
    for (var i = 0; i + 1 < pts.length; i++) {
      final a = pts[i], b = pts[i + 1];
      // A long stroke can touch the eraser at just one sample. Don't solve
      // the capsule intersection on every distant segment of that stroke.
      if ((a.x < left && b.x < left) ||
          (a.x > right && b.x > right) ||
          (a.y < top && b.y < top) ||
          (a.y > bottom && b.y > bottom)) {
        append(a);
        append(b);
        continue;
      }
      double distance(double t) {
        final p = pointAt(a, b, t);
        return _distanceToSegment(p.x, p.y, x0, y0, x1, y1);
      }

      // Distance to a line segment is convex along another segment. Locate
      // the minimum, then bisect both boundaries of the swept eraser capsule.
      var lo = 0.0, hi = 1.0;
      for (var n = 0; n < 45; n++) {
        final l = (2 * lo + hi) / 3, r = (lo + 2 * hi) / 3;
        if (distance(l) < distance(r)) {
          hi = r;
        } else {
          lo = l;
        }
      }
      final middle = (lo + hi) / 2;
      if (distance(middle) > radius) {
        append(a);
        append(b);
        continue;
      }
      if (distance(0) > radius) {
        lo = 0;
        hi = middle;
        for (var n = 0; n < 45; n++) {
          final mid = (lo + hi) / 2;
          if (distance(mid) > radius) {
            lo = mid;
          } else {
            hi = mid;
          }
        }
        append(a);
        append(pointAt(a, b, lo));
      }
      flush();
      if (distance(1) > radius) {
        lo = middle;
        hi = 1;
        for (var n = 0; n < 45; n++) {
          final mid = (lo + hi) / 2;
          if (distance(mid) <= radius) {
            lo = mid;
          } else {
            hi = mid;
          }
        }
        append(pointAt(a, b, hi));
        append(b);
      }
    }
    flush();
    return pieces;
  }

  static bool _segmentHitsStroke(
    InkStroke stroke,
    double x0,
    double y0,
    double x1,
    double y1,
    double radius,
  ) {
    final b = stroke.bounds;
    if (b[0] > math.max(x0, x1) + radius ||
        b[2] < math.min(x0, x1) - radius ||
        b[1] > math.max(y0, y1) + radius ||
        b[3] < math.min(y0, y1) - radius) {
      return false;
    }
    final reach = radius + stroke.style.size / 2;
    final pts = stroke.points;
    if (pts.length == 1) {
      return _distanceToSegment(pts[0].x, pts[0].y, x0, y0, x1, y1) <= reach;
    }
    for (var i = 0; i < pts.length - 1; i++) {
      if (_segmentDistance(
            pts[i].x,
            pts[i].y,
            pts[i + 1].x,
            pts[i + 1].y,
            x0,
            y0,
            x1,
            y1,
          ) <=
          reach) {
        return true;
      }
    }
    return false;
  }

  static double _distanceToSegment(
    double px,
    double py,
    double x0,
    double y0,
    double x1,
    double y1,
  ) {
    final dx = x1 - x0;
    final dy = y1 - y0;
    final lenSq = dx * dx + dy * dy;
    if (lenSq == 0) {
      return math.sqrt((px - x0) * (px - x0) + (py - y0) * (py - y0));
    }
    var t = ((px - x0) * dx + (py - y0) * dy) / lenSq;
    t = t.clamp(0.0, 1.0);
    final cx = x0 + t * dx;
    final cy = y0 + t * dy;
    return math.sqrt((px - cx) * (px - cx) + (py - cy) * (py - cy));
  }

  static double _segmentDistance(
    double ax,
    double ay,
    double bx,
    double by,
    double cx,
    double cy,
    double dx,
    double dy,
  ) {
    if (_segmentsIntersect(ax, ay, bx, by, cx, cy, dx, dy)) return 0;
    return [
      _distanceToSegment(ax, ay, cx, cy, dx, dy),
      _distanceToSegment(bx, by, cx, cy, dx, dy),
      _distanceToSegment(cx, cy, ax, ay, bx, by),
      _distanceToSegment(dx, dy, ax, ay, bx, by),
    ].reduce(math.min);
  }

  static bool _segmentsIntersect(
    double ax,
    double ay,
    double bx,
    double by,
    double cx,
    double cy,
    double dx,
    double dy,
  ) {
    double cross(
      double ox,
      double oy,
      double px,
      double py,
      double qx,
      double qy,
    ) => (px - ox) * (qy - oy) - (py - oy) * (qx - ox);
    final d1 = cross(ax, ay, bx, by, cx, cy);
    final d2 = cross(ax, ay, bx, by, dx, dy);
    final d3 = cross(cx, cy, dx, dy, ax, ay);
    final d4 = cross(cx, cy, dx, dy, bx, by);
    return ((d1 > 0 && d2 < 0) || (d1 < 0 && d2 > 0)) &&
        ((d3 > 0 && d4 < 0) || (d3 < 0 && d4 > 0));
  }
}
