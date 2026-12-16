import 'dart:ui' as ui;

import 'package:flutter/material.dart';
import 'package:flutter/rendering.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/core/model/block.dart';
import 'package:sgline/core/model/page.dart';
import 'package:sgline/core/model/stroke.dart';
import 'package:sgline/ink/geometry/spatial_index.dart';
import 'package:sgline/ink/geometry/stroke_outline.dart';
import 'package:sgline/ink/input/stroke_sampler.dart';
import 'package:sgline/ink/render/ink_painter.dart';
import 'package:sgline/ink/render/live_trail.dart';
import 'package:sgline/ink/render/page_block_layout.dart';
import 'package:sgline/ink/render/paper_tiles.dart';
import 'package:sgline/ui/components/paper.dart';

class _Sampler extends StrokeSampler {
  _Sampler()
    : super(style: const StrokeStyle(), color: '#111111', brush: BrushKind.pen);
  int reads = 0;
  @override
  InkPoint pointAt(int index) {
    reads++;
    return super.pointAt(index);
  }
}

void main() {
  test('a long live trail consumes new samples only; commit keeps pressure and tilt', () {
    final sampler = _Sampler();
    final trail = LiveTrail(sampler);
    sampler.add(x: 5, y: 2, pressure: .4);
    trail.path;
    sampler.add(x: 5.4, y: 2, pressure: .6); // first dot can move
    trail.path;
    const moves = 2048;
    for (var i = 1; i <= moves; i++) {
      sampler.add(
        x: i + 5.0,
        y: 2.0 + i % 7,
        pressure: .25 + (i % 5) / 8,
        tilt: .3,
      );
      if (i % 4 == 0) trail.path;
    }
    expect(sampler.reads, lessThan(moves + 12));
    final reads = sampler.reads;
    expect(trail.path.getBounds().right, greaterThan(moves + 5));
    // The sawtooth has sharp turns as well as straight runs. Even counting
    // round joins, it must not send one disk plus one polygon per sample.
    expect(trail.path.computeMetrics().length, lessThan(moves ~/ 2));
    expect(sampler.reads, reads);
    final stroke = sampler.finish()!;
    expect(stroke.points, hasLength(moves + 1));
    expect(stroke.points.last.pressure, .25 + (moves % 5) / 8);
    expect(stroke.points.last.tilt, .3);
    expect(
      identical(StrokeOutline.pathFor(stroke), StrokeOutline.pathFor(stroke)),
      isTrue,
    );
  });

  test('pressure ribbon has no holes on chunk joins or a reversal', () {
    final sampler = _Sampler();
    final trail = LiveTrail(sampler);
    for (var i = 0; i < 145; i++) {
      sampler.add(x: i.toDouble(), y: 20, pressure: .9);
    }
    for (var i = 143; i >= 80; i--) {
      sampler.add(x: i.toDouble(), y: 20, pressure: .4);
    }
    final path = trail.path;
    for (var x = 0; x < 145; x++) {
      expect(
        path.contains(Offset(x.toDouble(), 20)),
        isTrue,
        reason: 'gap at $x',
      );
    }
  });

  test('long page query preserves document order and finds overlapping tall blocks', () {
    TextBlock block(String id, double y, double height, {int page = 1}) =>
        TextBlock(
          id: id,
          page: page,
          rect: BlockRect(12, y, 180, height),
          markdown: id,
        );
    final layout = PageBlockLayout(
      [
        block('front', 5000, 60),
        block('tall', 100, 5010),
        block('top', 0, 50),
        block('other', 5000, 60, page: 2),
        block('past-edge', 10010, 200),
      ],
      1,
      const Size(595, 10000),
    );
    expect(
      layout.visible(const Rect.fromLTWH(0, 5000, 200, 100)).map((b) => b.id),
      ['front', 'tall'],
    );
    expect(layout.visible(const Rect.fromLTWH(0, 10001, 200, 100)), isEmpty);
    expect(layout.blocks.last.id, 'past-edge'); // still available in the reader
    expect(layout.hasOverflow, isTrue);
  });

  for (final dark in [false, true]) {
    testWidgets(
      'tiled paper matches unpartitioned strokes at seams (dark=$dark)',
      (tester) async {
        const size = Size(384, 384);
        final rect = Offset.zero & size;
        final tone = dark ? const Color(0xff303135) : const Color(0xfff4ecd9);
        final grid = dark ? Colors.white70 : Colors.black54;
        final page = NotePage(
          id: 'p',
          width: size.width,
          height: size.height,
          paper: PaperKind.dot,
          strokes: [
            InkStroke(
              id: 'ink',
              brush: BrushKind.pen,
              color: '#101010',
              style: const StrokeStyle(size: 6),
              points: const [InkPoint(100, 100, 1), InkPoint(267, 267, .8)],
            ),
            InkStroke(
              id: 'marker',
              brush: BrushKind.highlighter,
              color: '#f2bb40',
              style: const StrokeStyle(size: 24, thinning: 1),
              points: const [
                InkPoint(24, 174, 1),
                InkPoint(170, 174, 1),
                InkPoint(356, 174, 1),
              ],
            ),
          ],
        );
        final key = GlobalKey();
        await tester.pumpWidget(
          Center(
            child: RepaintBoundary(
              key: key,
              child: SizedBox.fromSize(
                size: size,
                child: PaperTiles(
                  page: page,
                  visible: rect,
                  index: StrokeSpatialIndex()..ensure(page.strokes),
                  tone: tone,
                  hairline: grid,
                  darkInk: dark,
                  // Bake at the resolution the boundary is captured at.
                  pixelRatio: 1,
                ),
              ),
            ),
          ),
        );
        final boundary =
            key.currentContext!.findRenderObject()! as RenderRepaintBoundary;
        await tester.runAsync(() async {
          final tiled = await boundary.toImage();
          final recorder = ui.PictureRecorder();
          final canvas = Canvas(recorder, rect);
          PaperPainter(
            paper: page.paper,
            tone: tone,
            hairline: grid,
          ).paint(canvas, size);
          InkBrush.drawSaved(canvas, page.strokes, dark);
          final picture = recorder.endRecording();
          final flat = await picture.toImage(384, 384);
          final a = (await tiled.toByteData(
            format: ui.ImageByteFormat.rawRgba,
          ))!;
          final b = (await flat.toByteData(
            format: ui.ImageByteFormat.rawRgba,
          ))!;
          var flatDifferences = 0, maxDelta = 0;
          for (var y = 3; y < 381; y++) {
            for (var x = 3; x < 381; x++) {
              if ((x - 192).abs() > 3 && (y - 192).abs() > 3) continue;
              final i = 4 * (384 * y + x);
              final reference = b.getUint32(i);
              final flatColor = [
                -384,
                384,
                -1,
                1,
              ].every((d) => b.getUint32(i + 4 * d) == reference);
              if (flatColor && a.getUint32(i) != reference) flatDifferences++;
              for (var c = 0; c < 4; c++) {
                final delta = (a.getUint8(i + c) - b.getUint8(i + c)).abs();
                if (delta > maxDelta) maxDelta = delta;
              }
            }
          }
          tiled.dispose();
          flat.dispose();
          picture.dispose();
          expect(
            flatDifferences,
            0,
            reason: 'no gaps in paper, pigment or stroke interiors',
          );
          // Skia tessellates an antialiased curve slightly differently under a
          // smaller clip. A missing dot, double marker or broken pen is not AA.
          expect(
            maxDelta,
            lessThanOrEqualTo(26),
            reason: 'antialiased edge color',
          );
        });
      },
    );
  }
}
