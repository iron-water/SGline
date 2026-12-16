import '../../core/model/stroke.dart';

/// Uniform-grid index over stroke bounding boxes for culling and hit tests.
///
/// Also owns the ordered, immutable draw list for each retained paper tile.
/// Appending ink replaces only snapshots of the cells it actually touches.
class StrokeSpatialIndex {
  StrokeSpatialIndex({this.cellSize = 192});

  final double cellSize;
  final _cells = <(int, int), _Cell>{};
  var _strokes = const <InkStroke>[];

  void rebuild(List<InkStroke> strokes) {
    _strokes = strokes;
    _cells.clear();
    for (var i = 0; i < strokes.length; i++) {
      _insert(i);
    }
  }

  void ensure(List<InkStroke> strokes) {
    if (identical(_strokes, strokes)) return;
    final old = _strokes;
    if (strokes.length > old.length) {
      var i = 0;
      while (i < old.length && identical(old[i], strokes[i])) {
        i++;
      }
      if (i == old.length) {
        _strokes = strokes;
        for (; i < strokes.length; i++) {
          _insert(i);
        }
        return;
      }
    }
    rebuild(strokes); // erase, reorder, undo, or a different page
  }

  void _insert(int i) {
    final stroke = _strokes[i];
    if (stroke.isEmpty) return;
    final b = stroke.bounds;
    // Full-pressure freehand radii can exceed half the nominal brush size.
    // Include that overhang (and curved caps) on both sides of tile seams.
    final pad = stroke.style.size * stroke.style.thinning.abs() / 2 + 2;
    for (final key in _cellsFor([
      b[0] - pad,
      b[1] - pad,
      b[2] + pad,
      b[3] + pad,
    ])) {
      final cell = _cells.putIfAbsent(key, _Cell.new);
      cell.indices.add(i);
      cell.snapshot = null;
    }
  }

  List<InkStroke> tile(int x, int y) {
    final cell = _cells[(x, y)];
    if (cell == null) return const [];
    return cell.snapshot ??= List.unmodifiable(
      cell.indices.map((i) => _strokes[i]),
    );
  }

  Iterable<(int, int)> _cellsFor(List<double> b) sync* {
    final x0 = (b[0] / cellSize).floor();
    final y0 = (b[1] / cellSize).floor();
    final x1 = (b[2] / cellSize).floor();
    final y1 = (b[3] / cellSize).floor();
    for (var x = x0; x <= x1; x++) {
      for (var y = y0; y <= y1; y++) {
        yield (x, y);
      }
    }
  }

  /// Indices of strokes whose bounds intersect the rectangle.
  Set<int> inRect(double left, double top, double right, double bottom) {
    final out = <int>{};
    final b = [left, top, right, bottom];
    for (final key in _cellsFor(b)) {
      final indices = _cells[key]?.indices;
      if (indices == null) continue;
      for (final i in indices) {
        final sb = _strokes[i].bounds;
        if (sb[0] <= right &&
            left <= sb[2] &&
            sb[1] <= bottom &&
            top <= sb[3]) {
          out.add(i);
        }
      }
    }
    return out;
  }

  List<InkStroke> strokesInRect(
    double left,
    double top,
    double right,
    double bottom,
  ) {
    final indices = inRect(left, top, right, bottom).toList()..sort();
    return [for (final i in indices) _strokes[i]];
  }
}

class _Cell {
  final indices = <int>[];
  List<InkStroke>? snapshot;
}
