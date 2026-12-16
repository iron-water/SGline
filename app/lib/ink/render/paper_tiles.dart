import 'dart:async';
import 'dart:math' as math;
import 'dart:ui' as ui;

import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';

import '../../core/model/page.dart';
import '../../core/model/stroke.dart';
import '../../ui/components/paper.dart';
import '../geometry/spatial_index.dart';
import 'ink_painter.dart';

/// Paper and committed ink, baked into GPU images per 192 pt tile.
///
/// Impeller has no raster cache: a retained display list is still re-tessellated
/// and re-filled on every frame, so a dense page cost 20-35 ms of raster time on
/// the tablet. Each tile is now recorded once and rasterised once per zoom
/// bucket; a frame only draws the visible tile images. A committed stroke
/// re-bakes just the tiles whose draw list changed. While zooming, the previous
/// bucket is scaled and a sharp bucket is baked after the zoom settles.
class PaperTiles extends StatefulWidget {
  const PaperTiles({
    super.key,
    required this.page,
    required this.visible,
    required this.index,
    required this.tone,
    required this.hairline,
    required this.darkInk,
    this.omit = const {},
    this.viewScale = 1,
    this.pixelRatio,
  });

  final NotePage page;
  final Rect visible;
  final StrokeSpatialIndex index;
  final Color tone, hairline;
  final bool darkInk;
  final Set<String> omit;

  /// Logical-page to screen-logical scale applied by the parent transform.
  final double viewScale;

  /// Device pixels per logical pixel; defaults to the view's ratio.
  final double? pixelRatio;

  /// Raster scales step by sqrt(2); never blurrier than one bucket below.
  static double bucketFor(double pixelsPerUnit) {
    final p = pixelsPerUnit.clamp(0.25, _maxTilePixels / 192);
    final step = (math.log(p) / math.ln2 * 2).ceil();
    return math.pow(2, step / 2).toDouble();
  }

  static const _maxTilePixels = 2048.0;

  @override
  State<PaperTiles> createState() => _PaperTilesState();
}

class _Baked {
  _Baked(this.image, this.bucket, this.strokes, this.omitted, this.paper);
  final ui.Image image;
  final double bucket;
  final List<InkStroke> strokes;
  final Set<String> omitted;
  final PaperPainter paper;
}

class _PaperTilesState extends State<PaperTiles> {
  final _tiles = <(int, int), _Baked>{};
  Timer? _settle;
  double? _lastScale;

  @override
  void didUpdateWidget(PaperTiles old) {
    super.didUpdateWidget(old);
    if (!identical(old.page, widget.page) && old.page.id != widget.page.id) {
      _clear();
    }
  }

  @override
  void dispose() {
    _settle?.cancel();
    _clear();
    super.dispose();
  }

  void _clear() {
    for (final baked in _tiles.values) {
      baked.image.dispose();
    }
    _tiles.clear();
  }

  /// Re-bake sharp once the zoom has been still for a moment.
  void _scheduleSettle() {
    _settle?.cancel();
    _settle = Timer(const Duration(milliseconds: 180), () {
      if (mounted) setState(() {});
    });
  }

  _Baked _bake(
    Rect bounds,
    double bucket,
    List<InkStroke> strokes,
    Set<String> omitted,
    PaperPainter paper,
  ) {
    final size = Size(widget.page.width, widget.page.height);
    final w = math.max(1, (bounds.width * bucket).ceil());
    final h = math.max(1, (bounds.height * bucket).ceil());
    final recorder = ui.PictureRecorder();
    final canvas = Canvas(recorder);
    canvas.scale(w / bounds.width, h / bounds.height);
    canvas.clipRect(Offset.zero & bounds.size, doAntiAlias: false);
    canvas.translate(-bounds.left, -bounds.top);
    paper.paint(canvas, size);
    canvas.drawRect(
      Offset.zero & size,
      Paint()
        ..color = paper.hairline
        ..style = PaintingStyle.stroke
        ..strokeWidth = 0,
    );
    InkBrush.drawSaved(canvas, strokes, widget.darkInk, omit: omitted);
    final picture = recorder.endRecording();
    try {
      return _Baked(
        picture.toImageSync(w, h),
        bucket,
        strokes,
        omitted,
        paper,
      );
    } finally {
      picture.dispose();
    }
  }

  @override
  Widget build(BuildContext context) {
    final page = widget.page;
    final size = Size(page.width, page.height);
    final area = widget.visible.intersect(Offset.zero & size);
    if (area.isEmpty) {
      _clear();
      return const SizedBox.shrink();
    }
    final ratio = widget.pixelRatio ?? View.of(context).devicePixelRatio;
    final bucket = PaperTiles.bucketFor(ratio * widget.viewScale);
    final step = widget.index.cellSize;
    final paper = PaperPainter(
      paper: page.paper,
      tone: widget.tone,
      hairline: widget.hairline,
    );

    // While the scale is moving, scale existing images instead of baking a
    // new bucket on every frame of a pinch.
    final zooming = _lastScale != null && _lastScale != widget.viewScale;
    _lastScale = widget.viewScale;
    final draws = <(Rect, ui.Image)>[];
    final keep = <(int, int)>{};
    var stale = false;
    for (
      var y = (area.top / step).floor();
      y < (area.bottom / step).ceil();
      y++
    ) {
      for (
        var x = (area.left / step).floor();
        x < (area.right / step).ceil();
        x++
      ) {
        final key = (x, y);
        final bounds = Rect.fromLTWH(
          x * step,
          y * step,
          step,
          step,
        ).intersect(Offset.zero & size);
        if (bounds.isEmpty) continue;
        keep.add(key);
        final strokes = widget.index.tile(x, y);
        final omitted = {
          for (final s in strokes)
            if (widget.omit.contains(s.id)) s.id,
        };
        var baked = _tiles[key];
        final contentChanged =
            baked == null ||
            !listEquals(baked.strokes, strokes) ||
            !setEquals(baked.omitted, omitted) ||
            baked.paper.shouldRepaint(paper) ||
            baked.paper.hairline != paper.hairline;
        if (contentChanged) {
          // Content must be current immediately; bake at the bucket the old
          // image used while a zoom is still settling, so a new stroke never
          // forces a full-resolution re-bake of the whole view mid-pinch.
          final at = baked != null && zooming ? baked.bucket : bucket;
          baked?.image.dispose();
          baked = _tiles[key] = _bake(bounds, at, strokes, omitted, paper);
          if (at != bucket) stale = true;
        } else if (baked.bucket != bucket) {
          if (zooming) {
            stale = true;
          } else {
            baked.image.dispose();
            baked = _tiles[key] = _bake(
              bounds,
              bucket,
              strokes,
              omitted,
              paper,
            );
          }
        }
        draws.add((bounds, baked.image));
      }
    }
    _tiles.removeWhere((key, baked) {
      if (keep.contains(key)) return false;
      baked.image.dispose();
      return true;
    });
    if (stale) _scheduleSettle();
    return CustomPaint(
      size: size,
      painter: _TileImages(draws),
    );
  }

  @override
  void reassemble() {
    super.reassemble();
    _clear();
  }
}

class _TileImages extends CustomPainter {
  _TileImages(this.draws);
  final List<(Rect, ui.Image)> draws;

  static final Paint _paint = Paint()
    // Disjoint, pixel-snapped edges: neighbouring tiles cover each device
    // pixel exactly once, so no desk colour bleeds through a seam.
    ..isAntiAlias = false
    ..filterQuality = FilterQuality.low;

  @override
  void paint(Canvas canvas, Size size) {
    for (final (rect, image) in draws) {
      canvas.drawImageRect(
        image,
        Rect.fromLTWH(0, 0, image.width.toDouble(), image.height.toDouble()),
        rect,
        _paint,
      );
    }
  }

  @override
  bool shouldRepaint(_TileImages old) {
    if (old.draws.length != draws.length) return true;
    for (var i = 0; i < draws.length; i++) {
      if (old.draws[i].$1 != draws[i].$1 ||
          !identical(old.draws[i].$2, draws[i].$2)) {
        return true;
      }
    }
    return false;
  }
}
