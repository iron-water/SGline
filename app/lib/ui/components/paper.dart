import 'package:flutter/material.dart';

import '../../core/model/page.dart';
import '../theme/palette.dart';

/// Procedural paper background: crisp at any zoom, no bitmaps.
class PaperPainter extends CustomPainter {
  PaperPainter({
    required this.paper,
    required this.tone,
    required this.hairline,
    this.showMargin = false,
  });

  final PaperKind paper;
  final Color tone;
  final Color hairline;
  final bool showMargin;

  static const _dotSpacing = 24.0;
  static const _ruleSpacing = 32.0;
  static const _gridSpacing = 24.0;

  @override
  void paint(Canvas canvas, Size size, {Offset origin = Offset.zero}) {
    canvas.drawRect(Offset.zero & size, Paint()..color = tone);
    // Marks centered on a tile boundary extend onto both tiles. Enumerate the
    // one-pixel overhang, but keep the actual canvas clip hard and disjoint.
    final visible = canvas
        .getLocalClipBounds()
        .inflate(2)
        .intersect(Offset.zero & size);
    if (visible.isEmpty) return;
    double first(double value, double spacing, double offset) =>
        origin == Offset.zero
        ? (value / spacing).floor().clamp(1, double.infinity) * spacing
        : ((value + offset) / spacing).floor() * spacing - offset;
    switch (paper) {
      case PaperKind.blank:
        break;
      case PaperKind.dot:
        final paint = Paint()..color = hairline.withValues(alpha: 0.85);
        for (
          var y = first(visible.top, _dotSpacing, origin.dy);
          y < visible.bottom;
          y += _dotSpacing
        ) {
          for (
            var x = first(visible.left, _dotSpacing, origin.dx);
            x < visible.right;
            x += _dotSpacing
          ) {
            canvas.drawCircle(Offset(x, y), 0.9, paint);
          }
        }
      case PaperKind.rule:
        final paint = Paint()
          ..color = hairline.withValues(alpha: 0.65)
          ..strokeWidth = 0.6;
        for (
          var y = first(visible.top, _ruleSpacing, origin.dy);
          y < visible.bottom;
          y += _ruleSpacing
        ) {
          canvas.drawLine(Offset(0, y), Offset(size.width, y), paint);
        }
      case PaperKind.grid:
        final paint = Paint()
          ..color = hairline.withValues(alpha: 0.55)
          ..strokeWidth = 0.5;
        for (
          var y = first(visible.top, _gridSpacing, origin.dy);
          y < visible.bottom;
          y += _gridSpacing
        ) {
          canvas.drawLine(Offset(0, y), Offset(size.width, y), paint);
        }
        for (
          var x = first(visible.left, _gridSpacing, origin.dx);
          x < visible.right;
          x += _gridSpacing
        ) {
          canvas.drawLine(Offset(x, 0), Offset(x, size.height), paint);
        }
      case PaperKind.graph:
        final minor = Paint()
          ..color = hairline.withValues(alpha: 0.35)
          ..strokeWidth = 0.4;
        final major = Paint()
          ..color = hairline.withValues(alpha: 0.8)
          ..strokeWidth = 0.8;
        var i =
            ((first(visible.top, _gridSpacing, origin.dy) + origin.dy) /
                    _gridSpacing)
                .round() -
            1;
        for (
          var y = first(visible.top, _gridSpacing, origin.dy);
          y < visible.bottom;
          y += _gridSpacing, i++
        ) {
          canvas.drawLine(
            Offset(0, y),
            Offset(size.width, y),
            i % 5 == 0 ? major : minor,
          );
        }
        i =
            ((first(visible.left, _gridSpacing, origin.dx) + origin.dx) /
                    _gridSpacing)
                .round() -
            1;
        for (
          var x = first(visible.left, _gridSpacing, origin.dx);
          x < visible.right;
          x += _gridSpacing, i++
        ) {
          canvas.drawLine(
            Offset(x, 0),
            Offset(x, size.height),
            i % 5 == 0 ? major : minor,
          );
        }
    }
    if (showMargin) {
      final margin = Paint()
        ..color = Palette.vermilion.withValues(alpha: 0.22)
        ..strokeWidth = 0.8;
      canvas.drawLine(const Offset(44, 0), Offset(44, size.height), margin);
    }
  }

  @override
  bool shouldRepaint(PaperPainter old) =>
      old.paper != paper || old.tone != tone || old.hairline != hairline;
}
