import 'dart:math' as math;
import 'dart:ui' show Size;

import '../../core/model/page.dart';

/// Discrete overview steps for the two-finger pinch.
///
/// A step of `n` means "n A4 sheets visible": 1, 4 (2x2), 9 (3x3) and 16 (4x4).
/// Writing with the pen keeps continuous zoom; only the pinch lands on these,
/// so a gesture always ends at a predictable overview.
class ZoomLadder {
  const ZoomLadder._();

  /// Number of A4 sheets on screen at each step.
  static const List<int> steps = [1, 4, 9, 16];

  /// Sheets per row/column for a given step.
  static int acrossFor(int sheets) => math.sqrt(sheets).round();

  /// Scale that fits [sheets] A4 sheets inside [viewport].
  static double scaleFor(int sheets, Size viewport, {double margin = 24}) {
    final across = acrossFor(sheets);
    final width = math.max(64.0, viewport.width - margin * 2);
    final height = math.max(64.0, viewport.height - margin * 2);
    return math.min(width / (a4Width * across), height / (a4Height * across));
  }

  /// Nearest ladder scale to [scale], for the given viewport.
  static double snap(double scale, Size viewport) {
    var best = scaleFor(steps.first, viewport);
    var bestDistance = (scale - best).abs();
    for (final step in steps.skip(1)) {
      final candidate = scaleFor(step, viewport);
      final distance = (scale - candidate).abs();
      if (distance < bestDistance) {
        best = candidate;
        bestDistance = distance;
      }
    }
    return best;
  }

  /// Which step a scale corresponds to (1, 4, 9 or 16), for the HUD label.
  static int sheetsFor(double scale, Size viewport) {
    final snapped = snap(scale, viewport);
    for (final step in steps) {
      if ((scaleFor(step, viewport) - snapped).abs() < 1e-9) return step;
    }
    return steps.first;
  }
}
