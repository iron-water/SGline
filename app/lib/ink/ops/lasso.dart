import 'dart:math' as math;

import '../../core/model/stroke.dart';

/// Polygon hit-testing for the lasso tool.
class Lasso {
  const Lasso._();

  /// A stroke is selected when more than half of its points fall inside the
  /// polygon (or, for coarse samples, when its bounding box is fully inside).
  static bool selects(InkStroke stroke, List<(double, double)> polygon) {
    if (polygon.length < 3 || stroke.points.isEmpty) return false;
    var inside = 0;
    for (final p in stroke.points) {
      if (contains(polygon, p.x, p.y)) inside++;
    }
    if (inside / stroke.points.length > 0.5) return true;
    // Short strokes (dots, ticks) need a lower bar: any point inside counts.
    return stroke.points.length <= 3 && inside > 0;
  }

  static List<InkStroke> select(
    List<InkStroke> strokes,
    List<(double, double)> polygon,
  ) => [
    for (final s in strokes)
      if (selects(s, polygon)) s,
  ];

  /// Even-odd ray casting.
  static bool contains(List<(double, double)> polygon, double x, double y) {
    var inside = false;
    for (var i = 0, j = polygon.length - 1; i < polygon.length; j = i++) {
      final (xi, yi) = polygon[i];
      final (xj, yj) = polygon[j];
      final intersects =
          ((yi > y) != (yj > y)) &&
          (x <
              (xj - xi) *
                      (y - yi) /
                      ((yj - yi).abs() < 1e-12 ? 1e-12 : (yj - yi)) +
                  xi);
      if (intersects) inside = !inside;
    }
    return inside;
  }

  /// Bounding box `[left, top, right, bottom]` of selected strokes.
  static List<double>? boundsOf(Iterable<InkStroke> strokes) {
    var minX = double.infinity, minY = double.infinity;
    var maxX = -double.infinity, maxY = -double.infinity;
    var any = false;
    for (final s in strokes) {
      if (s.points.isEmpty) continue;
      any = true;
      final b = s.bounds;
      minX = math.min(minX, b[0]);
      minY = math.min(minY, b[1]);
      maxX = math.max(maxX, b[2]);
      maxY = math.max(maxY, b[3]);
    }
    return any ? [minX, minY, maxX, maxY] : null;
  }

  /// Simplifies a raw lasso path for rendering (Douglas–Peucker, 2 pt).
  static List<(double, double)> simplify(
    List<(double, double)> points, {
    double epsilon = 2,
  }) {
    if (points.length < 3) return points;
    final keep = List<bool>.filled(points.length, false);
    keep[0] = true;
    keep[points.length - 1] = true;
    final stack = <(int, int)>[(0, points.length - 1)];
    while (stack.isNotEmpty) {
      final (start, end) = stack.removeLast();
      var maxDist = 0.0;
      var index = -1;
      for (var i = start + 1; i < end; i++) {
        final d = _pointLineDistance(points[i], points[start], points[end]);
        if (d > maxDist) {
          maxDist = d;
          index = i;
        }
      }
      if (index > 0 && maxDist > epsilon) {
        keep[index] = true;
        stack
          ..add((start, index))
          ..add((index, end));
      }
    }
    return [
      for (var i = 0; i < points.length; i++)
        if (keep[i]) points[i],
    ];
  }

  static double _pointLineDistance(
    (double, double) p,
    (double, double) a,
    (double, double) b,
  ) {
    final dx = b.$1 - a.$1;
    final dy = b.$2 - a.$2;
    final lenSq = dx * dx + dy * dy;
    if (lenSq == 0) {
      final ex = p.$1 - a.$1, ey = p.$2 - a.$2;
      return math.sqrt(ex * ex + ey * ey);
    }
    var t = ((p.$1 - a.$1) * dx + (p.$2 - a.$2) * dy) / lenSq;
    t = t.clamp(0.0, 1.0);
    final cx = a.$1 + t * dx;
    final cy = a.$2 + t * dy;
    final ex = p.$1 - cx, ey = p.$2 - cy;
    return math.sqrt(ex * ex + ey * ey);
  }
}
