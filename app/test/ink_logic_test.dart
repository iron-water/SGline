import 'package:flutter/gestures.dart';

import 'dart:ui' show Offset, Size;

import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/core/ai/sse.dart';
import 'package:sgline/core/ai/transcript.dart';
import 'package:sgline/core/history/edit_history.dart';
import 'package:sgline/core/model/stroke.dart';
import 'package:sgline/ink/input/canvas_gesture_controller.dart';
import 'package:sgline/ink/input/palm_filter.dart';
import 'package:sgline/ink/input/editor_tool.dart';
import 'package:sgline/ink/input/stylus_button.dart';
import 'package:sgline/ink/input/temporary_eraser.dart';
import 'package:sgline/ink/ops/lasso.dart';
import 'package:sgline/ink/ops/stroke_eraser.dart';

InkStroke _line(List<(double, double)> points, {String id = 's'}) => InkStroke(
  id: id,
  brush: BrushKind.pen,
  color: '#000000',
  style: const StrokeStyle(size: 4),
  points: [for (final p in points) InkPoint(p.$1, p.$2, 0.5)],
);

void main() {
  group('S Pen temporary eraser', () {
    test('recognizes both Flutter stylus barrel button bits', () {
      expect(StylusButton.isBarrelPressed(kPrimaryStylusButton), isTrue);
      expect(StylusButton.isBarrelPressed(kSecondaryStylusButton), isTrue);
      expect(StylusButton.isBarrelPressed(kStylusContact), isFalse);
    });

    test('holds eraser while barrel button is pressed and restores pen', () {
      final modifier = TemporaryEraserController();
      expect(
        modifier.toolFor(
          pointer: 7,
          selected: EditorTool.highlighter,
          barrelPressed: true,
          stylus: true,
        ),
        EditorTool.eraser,
      );
      expect(
        modifier.toolFor(
          pointer: 7,
          selected: EditorTool.highlighter,
          barrelPressed: false,
          stylus: true,
        ),
        EditorTool.eraser,
      );
      modifier.clear(7);
      expect(
        modifier.toolFor(
          pointer: 8,
          selected: EditorTool.highlighter,
          barrelPressed: false,
          stylus: true,
        ),
        EditorTool.highlighter,
      );
    });

    test('airborne press arms eraser until tip release', () {
      final modifier = TemporaryEraserController();
      modifier.armForNextContact(EditorTool.pen);
      expect(
        modifier.toolFor(
          pointer: 8,
          selected: EditorTool.pen,
          barrelPressed: false,
          stylus: true,
        ),
        EditorTool.eraser,
      );
      expect(
        modifier.toolFor(
          pointer: 8,
          selected: EditorTool.pen,
          barrelPressed: false,
          stylus: true,
        ),
        EditorTool.eraser,
      );
      modifier.clear(8);
      expect(
        modifier.toolFor(
          pointer: 9,
          selected: EditorTool.pen,
          barrelPressed: false,
          stylus: true,
        ),
        EditorTool.pen,
      );
    });

    test('finger buttons never activate the temporary eraser', () {
      final modifier = TemporaryEraserController();
      expect(
        modifier.toolFor(
          pointer: 3,
          selected: EditorTool.pen,
          barrelPressed: true,
          stylus: false,
        ),
        EditorTool.pen,
      );
    });
  });

  group('palm filter', () {
    test('pen-only blocks finger input', () {
      final filter = PalmFilter(penOnly: true);
      expect(filter.allowsTouch(at: DateTime.now(), x: 10, y: 10), isFalse);
    });

    test('pen contact suppresses nearby touches inside the grace window', () {
      final filter = PalmFilter(penOnly: false);
      final now = DateTime.now();
      filter.notePen(at: now, x: 100, y: 100, down: true);
      expect(filter.allowsTouch(at: now, x: 105, y: 104), isFalse);
      expect(
        filter.allowsTouch(at: now, x: 300, y: 400),
        isFalse,
        reason: 'memory window applies even far away',
      );
    });

    test('large contact radius is treated as a palm', () {
      final filter = PalmFilter(penOnly: false);
      final past = DateTime.now().subtract(const Duration(minutes: 1));
      expect(
        filter.allowsTouch(at: past, x: 1, y: 1, radiusMajor: 40),
        isFalse,
      );
    });

    test('allows fingers after the pen memory expires', () {
      final filter = PalmFilter(penOnly: false);
      final old = DateTime.now().subtract(const Duration(seconds: 10));
      filter.notePen(at: old, x: 0, y: 0, down: false);
      expect(filter.allowsTouch(at: DateTime.now(), x: 500, y: 500), isTrue);
    });
  });

  group('eraser', () {
    test('whole-stroke erase removes only touched strokes', () {
      final strokes = [
        _line([(0, 0), (50, 0)], id: 'near'),
        _line([(0, 200), (50, 200)], id: 'far'),
      ];
      final result = StrokeEraser.eraseWhole(
        strokes,
        x0: 20,
        y0: 2,
        x1: 20,
        y1: 2,
        radius: 6,
      );
      expect(result.removedIds, ['near']);
      expect(result.added, isEmpty);
    });

    test('area erase splits a stroke and keeps both ends', () {
      final stroke = _line([
        for (var i = 0; i <= 40; i++) (i * 5.0, 0.0),
      ], id: 'line');
      final result = StrokeEraser.eraseArea(
        [stroke],
        x0: 100,
        y0: 0,
        x1: 100,
        y1: 0,
        radius: 8,
      );
      expect(result.removedIds, ['line']);
      expect(result.added.length, 2);
      expect(result.added.every((s) => s.id != 'line'), isTrue);
      expect(result.added.first.points.last.x, lessThan(100));
      expect(result.added.last.points.first.x, greaterThan(100));
    });

    test('area erase leaves untouched strokes alone', () {
      final stroke = _line([(0, 0), (10, 0)], id: 'small');
      final result = StrokeEraser.eraseArea(
        [stroke],
        x0: 200,
        y0: 200,
        x1: 201,
        y1: 200,
        radius: 5,
      );
      expect(result.isEmpty, isTrue);
    });
  });

  group('lasso', () {
    test('selects strokes mostly inside the polygon', () {
      final inside = _line([(10, 10), (40, 40)], id: 'in');
      final outside = _line([(200, 200), (260, 260)], id: 'out');
      final polygon = [(0.0, 0.0), (100.0, 0.0), (100.0, 100.0), (0.0, 100.0)];
      final selected = Lasso.select([inside, outside], polygon);
      expect(selected.map((s) => s.id), ['in']);
    });

    test('bounds helper covers all selected strokes', () {
      final bounds = Lasso.boundsOf([
        _line([(10, 10), (20, 20)]),
        _line([(40, 40), (60, 60)]),
      ]);
      expect(bounds, isNotNull);
      expect(bounds![0], lessThan(10));
      expect(bounds[2], greaterThan(60));
    });

    test('simplify keeps endpoints', () {
      final points = [
        for (var i = 0; i < 50; i++) (i.toDouble(), (i % 2).toDouble()),
      ];
      final simplified = Lasso.simplify(points);
      expect(simplified.first, points.first);
      expect(simplified.last, points.last);
    });
  });

  group('undo history', () {
    test('undo and redo walk the stack', () {
      final history = EditHistory<String>();
      history.push(before: 'a', after: 'b', label: 'x');
      history.push(before: 'b', after: 'c', label: 'y');
      expect(history.undo('c'), 'b');
      expect(history.undo('b'), 'a');
      expect(history.undo('a'), isNull);
      expect(history.redo('a'), 'b');
      expect(history.redo('b'), 'c');
    });

    test('coalesces rapid same-label changes', () {
      final history = EditHistory<String>();
      history.push(before: 'a', after: 'b', label: 'type', coalesce: true);
      history.push(before: 'b', after: 'c', label: 'type', coalesce: true);
      expect(history.undoCount, 1);
      expect(history.undo('c'), 'a');
    });

    test('capacity drops the oldest entries', () {
      final history = EditHistory<int>(capacity: 3);
      for (var i = 0; i < 10; i++) {
        history.push(before: i, after: i + 1, label: 's');
      }
      expect(history.undoCount, 3);
    });

    test('a new edit clears redo', () {
      final history = EditHistory<String>();
      history.push(before: 'a', after: 'b', label: 'x');
      history.undo('b');
      expect(history.canRedo, isTrue);
      history.push(before: 'a', after: 'z', label: 'y');
      expect(history.canRedo, isFalse);
    });
  });

  group('SSE decoding', () {
    test('assembles deltas across chunk boundaries', () {
      final decoder = SseDecoder();
      final deltas = <String>[
        ...decoder.add('data: {"choices":[{"delta":{"content":"a + '),
        ...decoder.add('b = c"}}]}\n'),
        ...decoder.add('data: [DONE]\n'),
      ];
      expect(deltas.join(), 'a + b = c');
      expect(decoder.isDone, isTrue);
    });

    test('ignores comments and keep-alives', () {
      final decoder = SseDecoder();
      expect(decoder.add(': ping\n\n'), isEmpty);
      expect(decoder.add('data: {"choices":[]}\n'), isEmpty);
    });

    test('surfaces provider errors mid-stream', () {
      final decoder = SseDecoder();
      expect(
        () => decoder.add('data: {"error":{"message":"quota"}}\n'),
        throwsA(isA<StreamProviderError>()),
      );
    });
  });

  group('transcript normalizer', () {
    test('strips fences and preambles', () {
      final cleaned = TranscriptNormalizer.clean(
        '```markdown\nHere is the transcription:\n\$\$x^2\$\$\n\$\$y\$\$\n```',
      );
      expect(cleaned, contains(r'$$x^2$$'));
      expect(cleaned, isNot(contains('Here is')));
    });

    test('splits display math from text', () {
      final chunks = TranscriptNormalizer.split(
        'Let \$\$a=b\$\$ and inline \$c\$ be given.',
      );
      expect(chunks.where((c) => c.kind == TranscriptChunkKind.math).length, 1);
      expect(
        chunks.firstWhere((c) => c.kind == TranscriptChunkKind.math).content,
        'a=b',
      );
      expect(chunks.any((c) => c.kind == TranscriptChunkKind.text), isTrue);
    });

    test('flags unbalanced LaTeX', () {
      expect(LatexSanity.problems(r'\frac{a}{b'), isNotEmpty);
      expect(LatexSanity.problems(r'\left( x \right)'), isEmpty);
      expect(LatexSanity.problems(r'\begin{aligned} x \end{aligned}'), isEmpty);
      expect(
        LatexSanity.problems(r'\begin{cases} x \end{aligned}'),
        isNotEmpty,
      );
      expect(LatexSanity.problems(r'\frac{a}{b}'), isEmpty);
    });
  });

  group('viewport', () {
    test('fitPage keeps the whole page on screen and centres it', () {
      final view = ViewportTransform.fitPage(595, 842, const Size(1200, 800));
      final width = 595 * view.scale;
      final height = 842 * view.scale;
      expect(height, lessThanOrEqualTo(800));
      expect(width, lessThanOrEqualTo(1200));
      expect(view.offset.dx, closeTo((1200 - width) / 2, 0.01));
      expect(view.offset.dy, closeTo((800 - height) / 2, 0.01));
    });

    test('fitWidth fills the width (used by the zoom-to-width action)', () {
      final view = ViewportTransform.fitWidth(595, 1200);
      expect(595 * view.scale, closeTo(1152, 0.5));
    });

    test('zoomAt keeps the focal point stable and respects limits', () {
      const start = ViewportTransform(scale: 1, offset: Offset(10, 20));
      final zoomed = start.zoomAt(const Offset(100, 100), 2);
      expect(
        zoomed.toScene(const Offset(100, 100)),
        start.toScene(const Offset(100, 100)),
      );
      expect(zoomed.zoomAt(Offset.zero, 100).scale, ViewportTransform.maxScale);
      expect(
        zoomed.zoomAt(Offset.zero, 0.001).scale,
        ViewportTransform.minScale,
      );
    });
  });
}
