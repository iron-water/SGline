/// A rectangle on a page, in page points.
class BlockRect {
  const BlockRect(this.x, this.y, this.width, this.height);

  final double x;
  final double y;
  final double width;
  final double height;

  double get right => x + width;
  double get bottom => y + height;

  BlockRect translate(double dx, double dy) =>
      BlockRect(x + dx, y + dy, width, height);

  BlockRect resize({double? width, double? height}) =>
      BlockRect(x, y, width ?? this.width, height ?? this.height);

  bool intersects(BlockRect other) =>
      x < other.right &&
      other.x < right &&
      y < other.bottom &&
      other.y < bottom;

  bool contains(double px, double py) =>
      px >= x && px < right && py >= y && py < bottom;

  List<double> toJson() => [x, y, width, height];

  static BlockRect? fromJson(Object? json) {
    if (json is! List || json.length < 4) return null;
    final v = json.map((e) => e is num ? e.toDouble() : null).toList();
    if (v.any((e) => e == null)) return null;
    return BlockRect(v[0]!, v[1]!, v[2]!, v[3]!);
  }

  @override
  bool operator ==(Object other) =>
      other is BlockRect &&
      other.x == x &&
      other.y == y &&
      other.width == width &&
      other.height == height;

  @override
  int get hashCode => Object.hash(x, y, width, height);

  @override
  String toString() => 'BlockRect($x, $y, $width x $height)';
}

enum BlockKind {
  text,
  math,

  /// Reserved for SGline concept cards; parsed but rendered as a plain card.
  concept;

  static BlockKind? fromName(String name) {
    for (final k in BlockKind.values) {
      if (k.name == name) return k;
    }
    return null;
  }
}

/// A content block anchored to a rectangle on a page.
sealed class NoteBlock {
  NoteBlock({
    required this.id,
    required this.page,
    required this.rect,
    Map<String, Object?>? extra,
  }) : extra = Map.unmodifiable(extra ?? const {});

  final String id;

  /// 1-based page number.
  final int page;
  final BlockRect rect;

  /// Unknown anchor metadata preserved round-trip.
  final Map<String, Object?> extra;

  BlockKind get kind;

  /// Canonical body text (Markdown for text, LaTeX for math).
  String get source;

  NoteBlock copyWith({BlockRect? rect, int? page, String? source});

  Map<String, Object?> anchorMeta() => {
    'page': page,
    'rect': rect.toJson(),
    ...extra,
  };
}

final class TextBlock extends NoteBlock {
  TextBlock({
    required super.id,
    required super.page,
    required super.rect,
    required this.markdown,
    this.fontSize = 17,
    super.extra,
  });

  final String markdown;
  final double fontSize;

  @override
  BlockKind get kind => BlockKind.text;

  @override
  String get source => markdown;

  @override
  Map<String, Object?> anchorMeta() => {
    ...super.anchorMeta(),
    if (fontSize != 17) 'size': fontSize,
  };

  @override
  TextBlock copyWith({
    BlockRect? rect,
    int? page,
    String? source,
    double? fontSize,
  }) => TextBlock(
    id: id,
    page: page ?? this.page,
    rect: rect ?? this.rect,
    markdown: source ?? markdown,
    fontSize: fontSize ?? this.fontSize,
    extra: extra,
  );
}

final class MathBlock extends NoteBlock {
  MathBlock({
    required super.id,
    required super.page,
    required super.rect,
    required this.latex,
    this.display = true,
    this.fontSize = 20,
    this.confidence,
    this.model,
    super.extra,
  });

  final String latex;
  final bool display;
  final double fontSize;

  /// Set when the block came from AI transcription.
  final double? confidence;
  final String? model;

  @override
  BlockKind get kind => BlockKind.math;

  @override
  String get source => latex;

  @override
  Map<String, Object?> anchorMeta() => {
    ...super.anchorMeta(),
    if (!display) 'display': false,
    if (fontSize != 20) 'size': fontSize,
    if (confidence != null) 'confidence': confidence,
    if (model != null) 'model': model,
  };

  @override
  MathBlock copyWith({
    BlockRect? rect,
    int? page,
    String? source,
    bool? display,
    double? fontSize,
    double? confidence,
    String? model,
  }) => MathBlock(
    id: id,
    page: page ?? this.page,
    rect: rect ?? this.rect,
    latex: source ?? latex,
    display: display ?? this.display,
    fontSize: fontSize ?? this.fontSize,
    confidence: confidence ?? this.confidence,
    model: model ?? this.model,
    extra: extra,
  );
}

/// Reserved block for a linked SGline concept.
final class ConceptBlock extends NoteBlock {
  ConceptBlock({
    required super.id,
    required super.page,
    required super.rect,
    required this.conceptId,
    this.label = '',
    super.extra,
  });

  final String conceptId;
  final String label;

  @override
  BlockKind get kind => BlockKind.concept;

  @override
  String get source => conceptId;

  @override
  ConceptBlock copyWith({BlockRect? rect, int? page, String? source}) =>
      ConceptBlock(
        id: id,
        page: page ?? this.page,
        rect: rect ?? this.rect,
        conceptId: source ?? conceptId,
        label: label,
        extra: extra,
      );
}
