import 'dart:ui' show Size;

import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/ink/render/canvas_layout.dart';

/// The pinch ladder is about how many A4 sheets fit on screen: 1, then 2x2,
/// 3x3 and 4x4 — never "16 across", which would be a 16x1 strip.
void main() {
  const viewport = Size(1200, 900);
  const margin = 24.0;

  test('each step fits its sheet grid inside the viewport', () {
    for (final sheets in ZoomLadder.steps) {
      final scale = ZoomLadder.scaleFor(sheets, viewport);
      final across = ZoomLadder.acrossFor(sheets);
      expect(across * across, sheets);
      expect(
        595 * across * scale,
        lessThanOrEqualTo(viewport.width - margin * 2 + 0.01),
      );
      expect(
        842 * across * scale,
        lessThanOrEqualTo(viewport.height - margin * 2 + 0.01),
      );
    }
  });

  test('steps get progressively further out', () {
    final scales = [
      for (final s in ZoomLadder.steps) ZoomLadder.scaleFor(s, viewport),
    ];
    for (var i = 1; i < scales.length; i++) {
      expect(scales[i], lessThan(scales[i - 1]));
    }
  });

  test('snap picks the nearest step in both directions', () {
    final four = ZoomLadder.scaleFor(4, viewport);
    final nine = ZoomLadder.scaleFor(9, viewport);
    expect(ZoomLadder.snap(four * 1.08, viewport), closeTo(four, 1e-9));
    expect(ZoomLadder.snap(four * 0.94, viewport), closeTo(four, 1e-9));
    final midpoint = (four + nine) / 2;
    expect(ZoomLadder.snap(midpoint * 1.02, viewport), closeTo(four, 1e-9));
    expect(ZoomLadder.snap(midpoint * 0.98, viewport), closeTo(nine, 1e-9));
  });

  test('sheetsFor reports the step a scale belongs to', () {
    for (final step in ZoomLadder.steps) {
      final scale = ZoomLadder.scaleFor(step, viewport);
      expect(ZoomLadder.sheetsFor(scale, viewport), step);
    }
  });

  test('a tiny viewport still yields a positive scale', () {
    expect(ZoomLadder.scaleFor(16, const Size(40, 40)), greaterThan(0));
  });
}
