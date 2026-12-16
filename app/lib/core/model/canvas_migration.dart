import 'block.dart';
import 'note.dart';
import 'page.dart';
import 'stroke.dart';

/// Merges a note that still holds several stacked pages into one continuous
/// canvas.
///
/// Page-local ink is shifted down so page 1 sits at the top and each following
/// page continues below it; the page boundaries are then dropped. Notes that
/// are already a single canvas are returned unchanged.
NoteDoc flattenToCanvas(NoteDoc doc) {
  if (doc.pages.length <= 1 && doc.blocks.every((b) => b.page == 1)) {
    return doc;
  }

  final offsets = <String, double>{};
  var nextY = 0.0;
  for (final page in doc.pages) {
    offsets[page.id] = nextY;
    nextY += page.height;
  }

  final numberToId = {
    for (var i = 0; i < doc.pages.length; i++) i + 1: doc.pages[i].id,
  };

  final strokes = <InkStroke>[];
  var width = a4Width;
  var height = a4Height;
  for (final page in doc.pages) {
    final dy = offsets[page.id]!;
    for (final stroke in page.strokes) {
      strokes.add(stroke.translated(0, dy));
    }
    width = mathMax(width, page.width);
    height = mathMax(height, dy + page.height);
  }

  final blocks = <NoteBlock>[];
  for (final block in doc.blocks) {
    final pageId = numberToId[block.page];
    final dy = (pageId == null ? 0.0 : offsets[pageId]) ?? 0.0;
    final rect = BlockRect(
      block.rect.x,
      block.rect.y + dy,
      block.rect.width,
      block.rect.height,
    );
    blocks.add(block.copyWith(rect: rect, page: 1));
  }

  final canvas = NotePage(
    id: doc.pages.first.id,
    strokes: strokes,
    paper: doc.pages.first.paper,
    width: width,
    height: height,
    inkPath: doc.pages.first.inkPath,
  );
  return doc.copyWith(pages: [canvas], blocks: blocks);
}

double mathMax(double a, double b) => a > b ? a : b;
