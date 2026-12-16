import 'dart:ui' show Rect;

import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/core/model/page.dart';
import 'package:sgline/core/model/stroke.dart';
import 'package:sgline/ink/render/transcribe_crop.dart';

InkStroke _stroke(String id, double x, double y, double size) => InkStroke(
  id: id,
  brush: BrushKind.pen,
  color: '#000000',
  style: StrokeStyle(size: size / 2),
  points: [InkPoint(x, y), InkPoint(x + size, y + size)],
);

NotePage _page({List<InkStroke> strokes = const []}) =>
    NotePage(id: 'p1', strokes: strokes);

void main() {
  group('whole-page transcription (no selection)', () {
    test('covers the full page, so no marquee is needed', () {
      final page = _page(strokes: [_stroke('a', 100, 100, 40)]);
      final crop = TranscribeCrop.forPage(page, const {});
      expect(crop, const Rect.fromLTWH(0, 0, a4Width, a4Height));
      expect(TranscribeCrop.scaleFor(crop!, wholePage: true), 2);
    });

    test('returns null on a blank page so the caller can explain why', () {
      expect(TranscribeCrop.forPage(_page(), const {}), isNull);
    });
  });

  group('selection transcription', () {
    test('crops tightly around the selected strokes only', () {
      final page = _page(
        strokes: [_stroke('near', 100, 100, 20), _stroke('far', 400, 700, 20)],
      );
      final crop = TranscribeCrop.forPage(page, {'near'})!;
      expect(crop.left, lessThan(100));
      expect(crop.right, lessThan(200));
      expect(crop.top, lessThan(100));
      expect(crop.bottom, lessThan(200));
    });

    test('small regions get 3x, larger ones 2x', () {
      expect(TranscribeCrop.scaleFor(const Rect.fromLTWH(0, 0, 120, 80)), 3);
      expect(TranscribeCrop.scaleFor(const Rect.fromLTWH(0, 0, 400, 300)), 2);
    });

    test('long canvases stay inside vision-model image limits', () {
      const region = Rect.fromLTWH(0, 0, a4Width, a4Height * 4);
      final scale = TranscribeCrop.scaleFor(region, wholePage: true);

      expect(scale, lessThan(2));
      expect(region.height * scale, lessThanOrEqualTo(2000.1));
    });

    test('ignores the selection argument for a page with no strokes', () {
      // Defensive: a stale selection id must not produce a bogus crop.
      expect(
        TranscribeCrop.forPage(_page(), {'ghost'}),
        isNotNull,
        reason: 'falls back to the full page bounds',
      );
    });
  });
}
