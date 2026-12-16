import 'dart:ui' as ui;

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/core/model/page.dart';
import 'package:sgline/core/model/stroke.dart';
import 'package:sgline/ink/geometry/stroke_outline.dart';
import 'package:sgline/ink/input/canvas_gesture_controller.dart';
import 'package:sgline/ink/ops/stroke_eraser.dart';
import 'package:sgline/ui/components/paper.dart';

InkStroke line(List<InkPoint> points, {String id = 'line'}) => InkStroke(
  id: id,
  brush: BrushKind.pen,
  color: '#000000',
  style: const StrokeStyle(size: 4),
  points: points,
);

void main() {
  test('two fingers translating together pan the view', () {
    final gesture = CanvasGestureController();
    const initial = ViewportTransform();
    gesture.updatePinch(const Offset(0, 0), const Offset(100, 0), initial);
    final result = gesture.updatePinch(
      const Offset(30, 40),
      const Offset(130, 40),
      initial,
    )!;
    expect(result.scale, 1);
    expect(result.offset, const Offset(30, 40));
  });

  test('area eraser splits a sparsely sampled segment', () {
    final stroke = line(const [InkPoint(0, 0), InkPoint(100, 0)]);
    final result = StrokeEraser.eraseArea(
      [stroke],
      x0: 50,
      y0: 0,
      x1: 50,
      y1: 0,
      radius: 5,
    );
    expect(result.removedIds, ['line']);
    expect(result.added, hasLength(2));
    expect(result.added.first.points.last.x, lessThanOrEqualTo(45.01));
    expect(result.added.last.points.first.x, greaterThanOrEqualTo(54.99));
  });

  test('outline cache reflects changed middle points', () {
    final a = line(const [InkPoint(0, 0), InkPoint(50, 0), InkPoint(100, 0)]);
    final b = line(const [InkPoint(0, 0), InkPoint(50, 80), InkPoint(100, 0)]);
    expect(
      StrokeOutline.pathFor(a).getBounds(),
      isNot(StrokeOutline.pathFor(b).getBounds()),
    );
  });

  testWidgets(
    'clipped graph background matches the same region of full paper',
    (tester) async {
      const size = Size(500, 500);
      const clip = Rect.fromLTWH(113, 157, 180, 190);
      Future<ui.Image> render(bool clipped) async {
        final recorder = ui.PictureRecorder();
        final canvas = Canvas(recorder);
        if (clipped) canvas.clipRect(clip);
        PaperPainter(
          paper: PaperKind.graph,
          tone: Colors.white,
          hairline: Colors.black,
        ).paint(canvas, size);
        return recorder.endRecording().toImage(500, 500);
      }

      await tester.runAsync(() async {
        final full = await render(false);
        final partial = await render(true);
        final a = (await full.toByteData(format: ui.ImageByteFormat.rawRgba))!;
        final b = (await partial.toByteData(
          format: ui.ImageByteFormat.rawRgba,
        ))!;
        for (var y = 160; y < 345; y++) {
          for (var x = 116; x < 290; x++) {
            final offset = (y * 500 + x) * 4;
            expect(a.getUint32(offset), b.getUint32(offset));
          }
        }
        full.dispose();
        partial.dispose();
      });
    },
  );
}
