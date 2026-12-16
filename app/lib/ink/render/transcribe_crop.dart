import 'dart:math' as math;
import 'dart:ui' show Rect;

import '../../core/model/page.dart';
import 'ink_painter.dart';

/// Chooses what the AI should look at.
///
/// The rule is deliberately simple and testable:
/// * nothing selected  → the whole page (one tap, no marquee needed)
/// * something selected → the bounding box of exactly those strokes
/// * nothing selected on a blank page → null (the caller shows "write something")
class TranscribeCrop {
  const TranscribeCrop._();

  static Rect? forPage(NotePage page, Set<String> selectedStrokeIds) {
    if (selectedStrokeIds.isEmpty) {
      if (page.strokes.isEmpty) return null;
      return Rect.fromLTWH(0, 0, page.width, page.height);
    }
    return InkRasterizer.regionFor(page, selectedStrokeIds);
  }

  /// Upscale factor: a single formula needs more detail than a whole page, and
  /// the long edge stays inside vision-model limits either way.
  ///
  /// The endless canvas can be several A4 sheets tall; without the long-edge
  /// clamp a two-sheet page would produce a 6736 px image that providers
  /// reject. 2000 px keeps the handwriting legible while staying under common
  /// vision-model limits (OpenAI/Qwen accept ~2048).
  static double scaleFor(Rect region, {bool wholePage = false}) {
    final base = wholePage ? 2.0 : (region.width < 200 ? 3.0 : 2.0);
    final longEdge = math.max(region.width, region.height);
    if (longEdge <= 0) return base;
    const maxEdge = 2000.0;
    if (longEdge * base <= maxEdge) return base;
    return maxEdge / longEdge;
  }
}
