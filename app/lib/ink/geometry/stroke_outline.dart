import 'dart:math' as math;
import 'dart:ui' as ui;

import 'package:perfect_freehand/perfect_freehand.dart';

import '../../core/model/stroke.dart';

/// Converts model strokes to filled outlines via perfect-freehand.
class StrokeOutline {
  const StrokeOutline._();

  // Weak identity keys: closing a note/evicting undo history releases its
  // geometry. A long session never flushes all the other warm paths at once.
  static final _paths = Expando<ui.Path>('completed ink');

  static List<ui.Offset> _compute(InkStroke stroke) {
    if (stroke.points.isEmpty) return const [];
    final style = stroke.style;
    final pressureKnown = stroke.points.any((p) => p.pressure >= 0);
    final points = <PointVector>[
      for (final p in stroke.points)
        PointVector(
          p.x,
          p.y,
          pressureKnown && p.pressure >= 0 ? p.pressure : null,
        ),
    ];
    return getStroke(
      points,
      options: StrokeOptions(
        size: style.size,
        thinning: style.thinning,
        smoothing: style.smoothing,
        streamline: style.streamline,
        simulatePressure: style.simulatePressure || !pressureKnown,
        isComplete: true,
        start: StrokeEndOptions.start(cap: style.capStart),
        end: StrokeEndOptions.end(cap: style.capEnd),
      ),
    );
  }

  /// Borrowed, read-only filled path. Callers transform the canvas, not this path.
  static ui.Path pathFor(InkStroke stroke) =>
      _paths[stroke] ??= _makePath(_compute(stroke));

  static ui.Path _makePath(List<ui.Offset> pts) {
    final path = ui.Path();
    if (pts.isEmpty) return path;
    path.moveTo(pts.first.dx, pts.first.dy);
    // Quadratic smoothing through midpoints keeps outlines soft without
    // changing the geometry perfect-freehand produced.
    for (var i = 1; i < pts.length - 1; i++) {
      final mid = ui.Offset(
        (pts[i].dx + pts[i + 1].dx) / 2,
        (pts[i].dy + pts[i + 1].dy) / 2,
      );
      path.quadraticBezierTo(pts[i].dx, pts[i].dy, mid.dx, mid.dy);
    }
    path.lineTo(pts.last.dx, pts.last.dy);
    path.close();
    return path;
  }
}

/// Parses `#RRGGBB` / `#AARRGGBB` (also accepts `#RGB`).
///
/// [paperLuminance] flips very dark inks to a warm light tone on dark paper so a
/// stroke keeps the intent of "written in ink" instead of vanishing. Fully
/// saturated colours (accent red, teal) are left alone.
ui.Color parseColor(String hex, {double opacity = 1, double? paperLuminance}) {
  var value = hex.trim().replaceFirst('#', '');
  if (value.length == 3) {
    value = value.split('').map((c) => '$c$c').join();
  }
  if (value.length == 6) value = 'FF$value';
  final parsed = int.tryParse(value, radix: 16) ?? 0xFF1B1A17;
  var base = ui.Color(parsed);
  if (paperLuminance != null && paperLuminance < 0.4) {
    final hsl = _Hsl.fromColor(base);
    if (hsl.lightness < 0.28) {
      // Near-black handwriting becomes the warm vellum ink used on dark paper.
      base = _Hsl(hsl.hue, math.min(1, hsl.saturation * 0.9), 0.90).toColor();
    } else if (hsl.lightness < 0.45) {
      base = _Hsl(hsl.hue, hsl.saturation, 0.72).toColor();
    }
  }
  return opacity >= 1 ? base : base.withValues(alpha: base.a * opacity);
}

class _Hsl {
  const _Hsl(this.hue, this.saturation, this.lightness);

  final double hue;
  final double saturation;
  final double lightness;

  static _Hsl fromColor(ui.Color color) {
    final r = color.r, g = color.g, b = color.b;
    final maxC = math.max(r, math.max(g, b));
    final minC = math.min(r, math.min(g, b));
    final l = (maxC + minC) / 2;
    if (maxC == minC) return _Hsl(0, 0, l);
    final d = maxC - minC;
    final s = l > 0.5 ? d / (2 - maxC - minC) : d / (maxC + minC);
    double h;
    if (maxC == r) {
      h = (g - b) / d + (g < b ? 6 : 0);
    } else if (maxC == g) {
      h = (b - r) / d + 2;
    } else {
      h = (r - g) / d + 4;
    }
    return _Hsl(h / 6, s, l);
  }

  ui.Color toColor() {
    double hue2rgb(double p, double q, double t) {
      if (t < 0) t += 1;
      if (t > 1) t -= 1;
      if (t < 1 / 6) return p + (q - p) * 6 * t;
      if (t < 1 / 2) return q;
      if (t < 2 / 3) return p + (q - p) * (2 / 3 - t) * 6;
      return p;
    }

    if (saturation == 0) {
      return ui.Color.from(
        alpha: 1,
        red: lightness,
        green: lightness,
        blue: lightness,
      );
    }
    final q = lightness < 0.5
        ? lightness * (1 + saturation)
        : lightness + saturation - lightness * saturation;
    final p = 2 * lightness - q;
    return ui.Color.from(
      alpha: 1,
      red: hue2rgb(p, q, hue + 1 / 3),
      green: hue2rgb(p, q, hue),
      blue: hue2rgb(p, q, hue - 1 / 3),
    );
  }
}
