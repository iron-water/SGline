import 'page.dart';

typedef GridPosition = ({int x, int y});

/// Bidirectional, sparse grid of the notebook. Missing/conflicting legacy
/// entries get the same first free positions down column zero as before.
class PageGrid {
  PageGrid(this.pages, this.raw) {
    final stored = raw;
    if (stored is Map) {
      for (var i = 0; i < pages.length; i++) {
        final item = stored[pages[i].id];
        if (item is! Map || item['x'] is! int || item['y'] is! int) continue;
        final pos = (x: item['x'] as int, y: item['y'] as int);
        if (!_at.containsKey(pos)) _place(i, pos);
      }
    }
    var y = 0;
    for (var i = 0; i < pages.length; i++) {
      if (_positions.containsKey(pages[i].id)) continue;
      while (_at.containsKey((x: 0, y: y))) {
        y++;
      }
      _place(i, (x: 0, y: y++));
    }
  }

  final List<NotePage> pages;
  final Object? raw;
  final _positions = <String, GridPosition>{};
  final _at = <GridPosition, int>{};
  late final Map<String, GridPosition> positions = Map.unmodifiable(_positions);

  void _place(int i, GridPosition pos) {
    _positions[pages[i].id] = pos;
    _at[pos] = i;
  }

  int? at(int x, int y) => _at[(x: x, y: y)];

  Iterable<MapEntry<GridPosition, int>> visible(
    int x0,
    int y0,
    int x1,
    int y1,
  ) sync* {
    // At minimum zoom the viewport can include vast stretches of empty desk.
    // Bound the traversal by the smaller of visible cells and existing pages.
    if ((x1 - x0 + 1) * (y1 - y0 + 1) > _at.length) {
      for (final entry in _at.entries) {
        final p = entry.key;
        if (p.x >= x0 && p.x <= x1 && p.y >= y0 && p.y <= y1) yield entry;
      }
    } else {
      for (var y = y0; y <= y1; y++) {
        for (var x = x0; x <= x1; x++) {
          final pos = (x: x, y: y);
          final index = _at[pos];
          if (index != null) yield MapEntry(pos, index);
        }
      }
    }
  }
}
