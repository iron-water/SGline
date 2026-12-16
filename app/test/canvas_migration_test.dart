import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/core/model/block.dart';
import 'package:sgline/core/model/canvas_migration.dart';
import 'package:sgline/core/model/note.dart';
import 'package:sgline/core/model/page.dart';
import 'package:sgline/core/model/stroke.dart';

InkStroke _stroke(String id, double x, double y) => InkStroke(
  id: id,
  brush: BrushKind.pen,
  color: '#1B1A17',
  style: const StrokeStyle(),
  points: [InkPoint(x, y), InkPoint(x + 10, y + 10)],
);

NoteDoc _doc(List<NotePage> pages, List<NoteBlock> blocks) => NoteDoc(
  id: 'n',
  title: 't',
  pages: pages,
  blocks: blocks,
  created: DateTime.utc(2026),
  updated: DateTime.utc(2026),
);

void main() {
  test('a single-canvas note is returned untouched', () {
    final doc = _doc(
      [
        NotePage(id: 'a', strokes: [_stroke('s1', 10, 20)]),
      ],
      [
        TextBlock(
          id: 'b',
          page: 1,
          rect: const BlockRect(40, 60, 200, 80),
          markdown: 'x',
        ),
      ],
    );
    expect(identical(flattenToCanvas(doc), doc), isTrue);
  });

  test('stacked pages merge into one canvas, one under another', () {
    final doc = _doc(
      [
        NotePage(id: 'a', strokes: [_stroke('s1', 10, 20)]),
        NotePage(id: 'b', strokes: [_stroke('s2', 10, 20)], height: 600),
      ],
      [
        TextBlock(
          id: 't1',
          page: 1,
          rect: const BlockRect(40, 60, 200, 80),
          markdown: 'one',
        ),
        TextBlock(
          id: 't2',
          page: 2,
          rect: const BlockRect(40, 60, 200, 80),
          markdown: 'two',
        ),
      ],
    );

    final flat = flattenToCanvas(doc);
    expect(flat.pages, hasLength(1));
    final canvas = flat.pages.single;
    expect(canvas.width, a4Width);
    expect(canvas.height, a4Height + 600);

    expect(flat.blocks.map((b) => b.page), everyElement(1));
    expect(flat.blocks[0].rect.y, 60);
    expect(flat.blocks[1].rect.y, a4Height + 60);

    final strokes = {for (final s in canvas.strokes) s.id: s};
    expect(strokes['s1']!.points.first.y, 20);
    expect(strokes['s2']!.points.first.y, a4Height + 20);
  });
}
