import '../../core/model/stroke.dart';

enum EditorTool {
  pen,
  highlighter,
  eraser,
  lasso,
  text,
  math,
  ai,
  hand;

  bool get drawsInk => this == pen || this == highlighter;
  bool get isSelection => this == lasso;
}

class EraserMode {
  static const wholeStroke = 'stroke';
  static const area = 'area';
}

/// Tool + style state, owned by the editor controller.
class ToolState {
  const ToolState({
    this.tool = EditorTool.pen,
    this.color = '#1B1A17',
    this.width = 3.2,
    this.highlighterColor = '#F2C14E',
    this.highlighterWidth = 12,
    this.eraserMode = EraserMode.wholeStroke,
    this.eraserSize = 16,
    this.penOnly = true,
  });

  final EditorTool tool;
  final String color;
  final double width;
  final String highlighterColor;
  final double highlighterWidth;
  final String eraserMode;
  final double eraserSize;
  final bool penOnly;

  BrushKind get brush =>
      tool == EditorTool.highlighter ? BrushKind.highlighter : BrushKind.pen;
  String get activeColor =>
      tool == EditorTool.highlighter ? highlighterColor : color;
  double get activeWidth =>
      tool == EditorTool.highlighter ? highlighterWidth : width;

  StrokeStyle get style => StrokeStyle(
    size: activeWidth,
    thinning: tool == EditorTool.highlighter ? 0.12 : 0.62,
    smoothing: 0.5,
    streamline: tool == EditorTool.highlighter ? 0.85 : 0.52,
  );

  static const palette = [
    '#1B1A17',
    '#C4553B',
    '#2F5D62',
    '#3E6FB0',
    '#7A5AA8',
    '#2E7D4F',
    '#B07A1E',
    '#6B6B6B',
  ];

  static const widths = [1.6, 2.4, 3.2, 5.0, 7.5];

  ToolState copyWith({
    EditorTool? tool,
    String? color,
    double? width,
    String? highlighterColor,
    double? highlighterWidth,
    String? eraserMode,
    double? eraserSize,
    bool? penOnly,
  }) => ToolState(
    tool: tool ?? this.tool,
    color: color ?? this.color,
    width: width ?? this.width,
    highlighterColor: highlighterColor ?? this.highlighterColor,
    highlighterWidth: highlighterWidth ?? this.highlighterWidth,
    eraserMode: eraserMode ?? this.eraserMode,
    eraserSize: eraserSize ?? this.eraserSize,
    penOnly: penOnly ?? this.penOnly,
  );
}
