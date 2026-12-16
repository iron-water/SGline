import 'dart:math' as math;
import 'dart:ui';

import '../../core/model/block.dart';

/// A vertical interval index for the active sheet. Legacy notes can be many
/// screens tall. Keep one entry per block, even for a very tall answer; retain
/// document order (paint/hit-test order) rather than sorting the UI by height.
class PageBlockLayout {
  PageBlockLayout(this.source, this.pageNumber, this.pageSize) {
    for (final block in source) {
      if (block.page != pageNumber) continue;
      final r = block.rect;
      final paint = Rect.fromLTWH(
        r.x,
        r.y,
        r.width,
        math.max(60, r.height) + 80,
      );
      _entries.add((rect: paint, order: blocks.length, block: block));
      blocks.add(block);
      if (r.bottom > pageSize.height ||
          r.right > pageSize.width ||
          r.y < 0 ||
          r.x < 0) {
        hasOverflow = true;
      }
    }
    _entries.sort((a, b) => a.rect.top.compareTo(b.rect.top));
    var bottom = double.negativeInfinity;
    for (final e in _entries) {
      bottom = math.max(bottom, e.rect.bottom);
      _maxBottom.add(bottom);
    }
  }

  final List<NoteBlock> source;
  final int pageNumber;
  final Size pageSize;
  final blocks = <NoteBlock>[];
  bool hasOverflow = false;
  final _entries = <({Rect rect, int order, NoteBlock block})>[];
  final _maxBottom = <double>[];

  List<NoteBlock> visible(Rect viewport) {
    final area = viewport.intersect(Offset.zero & pageSize);
    if (area.isEmpty) return const [];
    var lo = 0, hi = _entries.length;
    while (lo < hi) {
      final mid = (lo + hi) ~/ 2;
      if (_maxBottom[mid] <= area.top) {
        lo = mid + 1;
      } else {
        hi = mid;
      }
    }
    final hits = <int>[];
    for (var i = lo; i < _entries.length; i++) {
      final e = _entries[i];
      if (e.rect.top >= area.bottom) break;
      if (area.overlaps(e.rect)) hits.add(e.order);
    }
    hits.sort();
    return [for (final i in hits) blocks[i]];
  }
}
