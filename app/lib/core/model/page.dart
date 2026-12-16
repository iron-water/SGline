import 'stroke.dart';

/// Procedural paper backgrounds. Drawn, never bitmapped, so any zoom is crisp.
enum PaperKind {
  blank,
  dot,
  rule,
  grid,
  graph;

  static PaperKind fromName(String? name) {
    for (final p in PaperKind.values) {
      if (p.name == name) return p;
    }
    return PaperKind.dot;
  }
}

/// A4 at 72 dpi, in points.
const double a4Width = 595.0;
const double a4Height = 842.0;

class NotePage {
  NotePage({
    required this.id,
    required List<InkStroke> strokes,
    this.paper = PaperKind.dot,
    this.width = a4Width,
    this.height = a4Height,
    this.inkPath,
  }) : strokes = List.unmodifiable(strokes);

  NotePage._({
    required this.id,
    required this.strokes,
    required this.paper,
    required this.width,
    required this.height,
    this.inkPath,
  });

  final String id;
  final PaperKind paper;
  final double width;
  final double height;

  /// Vault-relative sidecar path, or null until the page is first written.
  final String? inkPath;

  final List<InkStroke> strokes;

  NotePage copyWith({
    List<InkStroke>? strokes,
    PaperKind? paper,
    double? width,
    double? height,
    String? inkPath,
  }) => NotePage._(
    id: id,
    strokes: strokes == null ? this.strokes : List.unmodifiable(strokes),
    paper: paper ?? this.paper,
    width: width ?? this.width,
    height: height ?? this.height,
    inkPath: inkPath ?? this.inkPath,
  );

  /// Bounding box of all ink, or null when the page is blank.
  List<double>? get inkBounds {
    if (strokes.isEmpty) return null;
    var minX = double.infinity, minY = double.infinity;
    var maxX = -double.infinity, maxY = -double.infinity;
    for (final s in strokes) {
      if (s.isEmpty) continue;
      final b = s.bounds;
      if (b[0] < minX) minX = b[0];
      if (b[1] < minY) minY = b[1];
      if (b[2] > maxX) maxX = b[2];
      if (b[3] > maxY) maxY = b[3];
    }
    if (minX == double.infinity) return null;
    return [minX, minY, maxX, maxY];
  }
}
