import 'dart:ui' as ui;

import '../../core/model/block.dart';
import '../../core/model/page.dart';
import '../../core/model/stroke.dart';
import '../geometry/stroke_outline.dart';

/// Vector SVG export of a page (ink outlines as filled paths).
///
/// Text and math blocks are emitted as `<foreignObject>`-free placeholders:
/// callers that need exact text should use the PDF exporter, which lays out
/// glyphs. SVG is aimed at vector illustration tools.
class SvgExporter {
  const SvgExporter._();

  static String page(
    NotePage page, {
    List<NoteBlock> blocks = const [],
    bool dark = false,
  }) {
    final width = page.width;
    final height = page.height;
    final bg = dark ? '#121316' : '#FBF8F1';
    final out = StringBuffer()
      ..writeln('<?xml version="1.0" encoding="UTF-8"?>')
      ..writeln(
        '<svg xmlns="http://www.w3.org/2000/svg" width="$width" height="$height" '
        'viewBox="0 0 $width $height">',
      )
      ..writeln('<rect width="$width" height="$height" fill="$bg"/>');

    // Highlighter first so pen ink stays legible above it.
    final ordered = [
      for (final s in page.strokes)
        if (s.brush == BrushKind.highlighter) s,
      for (final s in page.strokes)
        if (s.brush != BrushKind.highlighter) s,
    ];
    for (final stroke in ordered) {
      final path = StrokeOutline.pathFor(stroke);
      if (path.getBounds().isEmpty) continue;
      final opacity = stroke.brush == BrushKind.highlighter
          ? ' fill-opacity="0.35"'
          : '';
      out.writeln(
        '<path d="${_pathData(path)}" fill="${_hex(stroke.color)}"$opacity/>',
      );
    }

    for (final block in blocks) {
      final r = block.rect;
      final label = block.kind == BlockKind.math
          ? 'math'
          : block.kind == BlockKind.concept
          ? 'concept'
          : 'text';
      out.writeln(
        '<g data-block="${block.id}" data-kind="$label">'
        '<rect x="${r.x}" y="${r.y}" width="${r.width}" height="${r.height}" '
        'fill="none" stroke="${dark ? '#3A3B40' : '#DED6C6'}" stroke-width="0.5" '
        'stroke-dasharray="2 3"/></g>',
      );
    }
    out.writeln('</svg>');
    return out.toString();
  }

  static String _pathData(ui.Path path) {
    final out = StringBuffer();
    for (final metric in path.computeMetrics()) {
      // Outlines are closed polygons; emit the flattened contour.
      final contour = _flatten(metric);
      if (contour.isEmpty) continue;
      out.write('M ${_n(contour.first.dx)} ${_n(contour.first.dy)}');
      for (final point in contour.skip(1)) {
        out.write(' L ${_n(point.dx)} ${_n(point.dy)}');
      }
      out.write(' Z ');
    }
    return out.toString().trim();
  }

  static List<ui.Offset> _flatten(ui.PathMetric metric) {
    final length = metric.length;
    if (length <= 0) return const [];
    final steps = (length / 1.5).ceil().clamp(3, 4000);
    return [
      for (var i = 0; i <= steps; i++)
        metric.getTangentForOffset(length * i / steps)!.position,
    ];
  }

  static String _n(double v) => v.toStringAsFixed(2);

  static String _hex(String color) {
    final c = parseColor(color);
    final r = (c.r * 255).round();
    final g = (c.g * 255).round();
    final b = (c.b * 255).round();
    return '#${r.toRadixString(16).padLeft(2, '0')}'
        '${g.toRadixString(16).padLeft(2, '0')}'
        '${b.toRadixString(16).padLeft(2, '0')}';
  }
}
