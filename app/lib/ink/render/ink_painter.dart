import 'dart:ui' as ui;

import 'package:flutter/material.dart';

import '../../core/model/page.dart';
import '../../core/model/stroke.dart';
import '../geometry/stroke_outline.dart';
import '../input/stroke_sampler.dart';
import 'live_trail.dart';

class InkBrush {
  static final Paint _fill = Paint()..style = PaintingStyle.fill;
  // Plain source-over: multiply needs a destination read per draw on mobile
  // GPUs and turns a highlighter invisible on dark paper. Highlighters are
  // drawn before pen ink, so pen strokes stay on top either way.
  static final Paint _highlight = Paint()..style = PaintingStyle.fill;

  static void draw(
    Canvas canvas,
    Path path,
    BrushKind brush,
    String color,
    bool dark,
  ) {
    final marker = brush == BrushKind.highlighter;
    final paint = marker ? _highlight : _fill;
    paint.color = parseColor(
      color,
      opacity: marker ? 0.34 : 1,
      paperLuminance: dark ? 0.1 : 0.9,
    );
    canvas.drawPath(path, paint);
  }

  static void drawSaved(
    Canvas canvas,
    List<InkStroke> strokes,
    bool dark, {
    Set<String> omit = const {},
  }) {
    for (final brush in const [BrushKind.highlighter, BrushKind.pen]) {
      for (final stroke in strokes) {
        if (stroke.brush == brush && !omit.contains(stroke.id)) {
          draw(
            canvas,
            StrokeOutline.pathFor(stroke),
            brush,
            stroke.color,
            dark,
          );
        }
      }
    }
  }
}

/// Transient ink and tool feedback only. This painter has no access to the
/// rest of the page, and is the only layer listening to pointer samples.
class LiveInkPainter extends CustomPainter {
  LiveInkPainter({
    required this.live,
    required this.darkInk,
    required this.eraserRadius,
    required this.selection,
    this.dragOffset,
  }) : super(repaint: live);

  final LiveStroke live;
  final bool darkInk;
  final double eraserRadius;
  final List<InkStroke> selection;
  final Offset? dragOffset;

  @override
  void paint(Canvas canvas, Size size) {
    final trail = live.trail;
    if (trail != null) {
      InkBrush.draw(
        canvas,
        trail.path,
        trail.sampler.brush,
        trail.sampler.color,
        darkInk,
      );
    }

    if (selection.isNotEmpty) {
      canvas.save();
      if (dragOffset case final delta?) {
        canvas.translate(delta.dx, delta.dy);
        InkBrush.drawSaved(canvas, selection, darkInk);
      }
      _paintSelection(canvas);
      canvas.restore();
    }
    final lasso = live.lasso;
    if (lasso != null && lasso.length > 1) {
      _paintLasso(canvas, lasso);
    }
    final eraser = live.eraser;
    if (eraser != null && eraserRadius > 0) {
      canvas.drawCircle(
        eraser,
        eraserRadius,
        Paint()
          ..style = PaintingStyle.stroke
          ..strokeWidth = 1.2
          ..color = const Color(0x99C4553B),
      );
      canvas.drawCircle(
        eraser,
        eraserRadius,
        Paint()..color = const Color(0x14C4553B),
      );
    }
  }

  void _paintSelection(Canvas canvas) {
    final paint = Paint()
      ..style = PaintingStyle.stroke
      ..strokeWidth = 1.2
      ..color = const Color(0xFFC4553B);
    Rect? union;
    for (final stroke in selection) {
      final b = stroke.bounds;
      final rect = Rect.fromLTRB(b[0], b[1], b[2], b[3]);
      union = union == null ? rect : union.expandToInclude(rect);
      canvas.drawRRect(
        RRect.fromRectAndRadius(
          Rect.fromLTRB(b[0] - 2, b[1] - 2, b[2] + 2, b[3] + 2),
          const Radius.circular(3),
        ),
        paint..color = const Color(0x66C4553B),
      );
    }
    // Bounding box of the whole selection.
    if (union == null) return;
    final rect = union.inflate(6);
    canvas.drawRRect(
      RRect.fromRectAndRadius(rect, const Radius.circular(6)),
      Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = 1.4
        ..color = const Color(0xFFC4553B),
    );
    final handle = Paint()..color = const Color(0xFFC4553B);
    for (final corner in [rect.bottomRight, rect.bottomLeft, rect.topRight]) {
      canvas.drawCircle(corner, 4.5, handle);
    }
  }

  void _paintLasso(Canvas canvas, List<Offset> points) {
    final path = Path()..moveTo(points.first.dx, points.first.dy);
    for (final p in points.skip(1)) {
      path.lineTo(p.dx, p.dy);
    }
    path.close();
    canvas.drawPath(path, Paint()..color = const Color(0x14C4553B));
    canvas.drawPath(
      path,
      Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = 1.2
        ..color = const Color(0xFFC4553B),
    );
  }

  @override
  bool shouldRepaint(LiveInkPainter old) =>
      old.live != live ||
      old.darkInk != darkInk ||
      old.eraserRadius != eraserRadius ||
      old.selection != selection ||
      old.dragOffset != dragOffset;
}

/// A live stroke buffer that paints without rebuilding the widget tree.
class LiveStroke extends ChangeNotifier {
  LiveTrail? _trail;
  Offset? _eraser;
  List<Offset>? _lasso;

  LiveTrail? get trail => _trail;
  Offset? get eraser => _eraser;
  List<Offset>? get lasso => _lasso;

  void setStroke(StrokeSampler? value) {
    _trail = value == null ? null : LiveTrail(value);
    notifyListeners();
  }

  void sampleChanged() => notifyListeners();

  void setEraser(Offset? value) {
    _eraser = value;
    notifyListeners();
  }

  void setLasso(List<Offset>? value) {
    _lasso = value;
    notifyListeners();
  }

  void clear() {
    _trail = null;
    _eraser = null;
    _lasso = null;
    notifyListeners();
  }
}

/// Rasterises a page region for AI transcription and thumbnails.
class InkRasterizer {
  const InkRasterizer._();

  /// Renders [rect] of [page] at [scale] onto a white background.
  ///
  /// Only strokes intersecting the region are drawn, so a cropped formula does
  /// not carry the rest of the page into the model's context.
  static Future<ui.Image> renderRegion(
    NotePage page,
    Rect rect, {
    double scale = 2,
    bool includeBlocks = false,
    Set<String>? onlyStrokeIds,
  }) async {
    final output = Size(rect.width * scale, rect.height * scale);
    final recorder = ui.PictureRecorder();
    final canvas = Canvas(recorder, Offset.zero & output);
    canvas.scale(scale);
    canvas.translate(-rect.left, -rect.top);
    canvas.drawRect(rect, Paint()..color = const Color(0xFFFFFFFF));

    final highlighter = <InkStroke>[];
    final pens = <InkStroke>[];
    for (final stroke in strokesFor(page, rect, onlyIds: onlyStrokeIds)) {
      (stroke.brush == BrushKind.highlighter ? highlighter : pens).add(stroke);
    }
    final fill = Paint()..style = PaintingStyle.fill;
    for (final s in highlighter) {
      fill.color = parseColor(s.color, opacity: 0.30, paperLuminance: 0.9);
      canvas.drawPath(StrokeOutline.pathFor(s), fill);
    }
    for (final s in pens) {
      fill.color = parseColor(s.color, paperLuminance: 0.9);
      canvas.drawPath(StrokeOutline.pathFor(s), fill);
    }
    final picture = recorder.endRecording();
    try {
      return await picture.toImage(output.width.round(), output.height.round());
    } finally {
      picture.dispose();
    }
  }

  static Future<ui.Image> renderPage(NotePage page, {double scale = 2}) =>
      renderRegion(
        page,
        Rect.fromLTWH(0, 0, page.width, page.height),
        scale: scale,
      );

  /// Strokes that intersect [rect], optionally restricted to [onlyIds].
  ///
  /// A selection crop must not leak nearby, unselected handwriting into the
  /// model; the paint pass and the crop contract both use this filter.
  static List<InkStroke> strokesFor(
    NotePage page,
    Rect rect, {
    Set<String>? onlyIds,
  }) {
    final out = <InkStroke>[];
    for (final stroke in page.strokes) {
      if (onlyIds != null && !onlyIds.contains(stroke.id)) continue;
      final b = stroke.bounds;
      if (b[0] > rect.right ||
          b[2] < rect.left ||
          b[1] > rect.bottom ||
          b[3] < rect.top) {
        continue;
      }
      out.add(stroke);
    }
    return out;
  }

  /// Bounding box of [strokeIds] inflated by [padding], clipped to the page.
  static Rect regionFor(
    NotePage page,
    Set<String> strokeIds, {
    double padding = 32,
  }) {
    var minX = double.infinity, minY = double.infinity;
    var maxX = -double.infinity, maxY = -double.infinity;
    for (final s in page.strokes) {
      if (strokeIds.isNotEmpty && !strokeIds.contains(s.id)) continue;
      if (s.isEmpty) continue;
      final b = s.bounds;
      if (b[0] < minX) minX = b[0];
      if (b[1] < minY) minY = b[1];
      if (b[2] > maxX) maxX = b[2];
      if (b[3] > maxY) maxY = b[3];
    }
    if (minX == double.infinity) {
      return Rect.fromLTWH(0, 0, page.width, page.height);
    }
    return Rect.fromLTRB(
      (minX - padding).clamp(0, page.width),
      (minY - padding).clamp(0, page.height),
      (maxX + padding).clamp(0, page.width),
      (maxY + padding).clamp(0, page.height),
    );
  }
}
