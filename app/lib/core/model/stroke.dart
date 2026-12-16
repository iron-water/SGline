/// A single sampled ink point in page coordinates (points, 1/72 inch).
///
/// `lib/core` deliberately keeps zero Flutter imports so the whole document and
/// format layer can be tested and reused without a rendering binding.
class InkPoint {
  const InkPoint(this.x, this.y, [this.pressure = -1, this.tilt = -1]);

  final double x;
  final double y;

  /// Normalized 0..1, or -1 when the device reports no pressure.
  final double pressure;

  /// Tilt in radians, or -1 when unknown.
  final double tilt;

  InkPoint translate(double dx, double dy) =>
      InkPoint(x + dx, y + dy, pressure, tilt);

  InkPoint scaleAround(double cx, double cy, double s) =>
      InkPoint(cx + (x - cx) * s, cy + (y - cy) * s, pressure, tilt);

  @override
  bool operator ==(Object other) =>
      other is InkPoint &&
      other.x == x &&
      other.y == y &&
      other.pressure == pressure;

  @override
  int get hashCode => Object.hash(x, y, pressure);

  @override
  String toString() => 'InkPoint($x, $y, $pressure)';
}

enum BrushKind {
  pen,
  highlighter;

  static BrushKind fromName(String name) => BrushKind.values.firstWhere(
    (b) => b.name == name,
    orElse: () => BrushKind.pen,
  );

  bool get isEraser => false;
  bool get isHighlighter => this == BrushKind.highlighter;
}

/// Stroke shape options persisted with the stroke so old notes never change
/// appearance when tuning defaults.
class StrokeStyle {
  const StrokeStyle({
    this.size = 3.2,
    this.thinning = 0.62,
    this.smoothing = 0.5,
    this.streamline = 0.52,
    this.simulatePressure = false,
    this.capStart = true,
    this.capEnd = true,
  });

  final double size;
  final double thinning;
  final double smoothing;
  final double streamline;
  final bool simulatePressure;
  final bool capStart;
  final bool capEnd;

  StrokeStyle copyWith({
    double? size,
    double? thinning,
    double? smoothing,
    double? streamline,
    bool? simulatePressure,
    bool? capStart,
    bool? capEnd,
  }) => StrokeStyle(
    size: size ?? this.size,
    thinning: thinning ?? this.thinning,
    smoothing: smoothing ?? this.smoothing,
    streamline: streamline ?? this.streamline,
    simulatePressure: simulatePressure ?? this.simulatePressure,
    capStart: capStart ?? this.capStart,
    capEnd: capEnd ?? this.capEnd,
  );

  Map<String, Object?> toJson() => {
    'thinning': thinning,
    'smoothing': smoothing,
    'streamline': streamline,
    'simulatePressure': simulatePressure,
  };

  static StrokeStyle fromJson(
    Map<String, Object?>? json, {
    required double size,
  }) {
    if (json == null) return StrokeStyle(size: size);
    double d(String k, double fallback) =>
        (json[k] as num?)?.toDouble() ?? fallback;
    return StrokeStyle(
      size: size,
      thinning: d('thinning', 0.62),
      smoothing: d('smoothing', 0.5),
      streamline: d('streamline', 0.52),
      simulatePressure: json['simulatePressure'] as bool? ?? false,
    );
  }
}

/// An immutable completed stroke.
class InkStroke {
  InkStroke({
    required this.id,
    required this.brush,
    required this.color,
    required this.style,
    required List<InkPoint> points,
  }) : points = List.unmodifiable(points);

  final String id;
  final BrushKind brush;

  /// `#RRGGBB` or `#AARRGGBB`.
  final String color;
  final StrokeStyle style;
  final List<InkPoint> points;

  bool get isEmpty => points.isEmpty;

  InkStroke withId(String newId) => InkStroke(
    id: newId,
    brush: brush,
    color: color,
    style: style,
    points: points,
  );

  InkStroke withPoints(List<InkPoint> newPoints) => InkStroke(
    id: id,
    brush: brush,
    color: color,
    style: style,
    points: newPoints,
  );

  InkStroke translated(double dx, double dy) =>
      withPoints([for (final p in points) p.translate(dx, dy)]);

  /// Scales geometry and line width around a pivot.
  InkStroke scaledAround(double cx, double cy, double s) => InkStroke(
    id: id,
    brush: brush,
    color: color,
    style: style.copyWith(size: (style.size * s).clamp(0.4, 60)),
    points: [for (final p in points) p.scaleAround(cx, cy, s)],
  );

  InkStroke copyWith({
    String? id,
    List<InkPoint>? points,
    StrokeStyle? style,
  }) => InkStroke(
    id: id ?? this.id,
    brush: brush,
    color: color,
    style: style ?? this.style,
    points: points ?? this.points,
  );

  /// Bounding box as `[left, top, right, bottom]`, inflated by half the stroke
  /// width so eraser/hit tests include the drawn outline.
  late final List<double> bounds = _measureBounds();

  List<double> _measureBounds() {
    var minX = double.infinity, minY = double.infinity;
    var maxX = -double.infinity, maxY = -double.infinity;
    for (final p in points) {
      if (p.x < minX) minX = p.x;
      if (p.y < minY) minY = p.y;
      if (p.x > maxX) maxX = p.x;
      if (p.y > maxY) maxY = p.y;
    }
    final pad = style.size / 2 + 1;
    return List.unmodifiable([minX - pad, minY - pad, maxX + pad, maxY + pad]);
  }

  @override
  String toString() => 'InkStroke($id, ${brush.name}, ${points.length} pts)';
}
