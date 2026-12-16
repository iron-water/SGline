import 'dart:math' as math;

import 'dart:ui' show Size;

import 'package:flutter/gestures.dart';

/// What the current pointer sequence is doing.
enum CanvasMode { idle, drawing, erasing, lassoing, panning, transforming }

/// Viewport state for the page canvas (page points -> screen pixels).
class ViewportTransform {
  const ViewportTransform({this.scale = 1, this.offset = Offset.zero});

  final double scale;
  final Offset offset;

  static const minScale = 0.01;
  static const maxScale = 4.0;

  Offset toScene(Offset screen) => (screen - offset) / scale;
  Offset toScreen(Offset scene) => scene * scale + offset;

  ViewportTransform copyWith({double? scale, Offset? offset}) =>
      ViewportTransform(
        scale: scale ?? this.scale,
        offset: offset ?? this.offset,
      );

  /// Zoom around a fixed screen point.
  ViewportTransform zoomAt(Offset focalScreen, double factor) {
    final nextScale = (scale * factor).clamp(minScale, maxScale);
    if (nextScale == scale) return this;
    final scene = toScene(focalScreen);
    return ViewportTransform(
      scale: nextScale,
      offset: focalScreen - scene * nextScale,
    );
  }

  ViewportTransform panBy(Offset delta) => copyWith(offset: offset + delta);

  /// Fits a page of [pageWidth] into [viewportWidth] with a comfortable margin.
  static ViewportTransform fitWidth(
    double pageWidth,
    double viewportWidth, {
    double margin = 24,
  }) {
    final available = math.max(64.0, viewportWidth - margin * 2);
    final scale = (available / pageWidth).clamp(minScale, maxScale);
    return ViewportTransform(scale: scale, offset: Offset(margin, margin));
  }

  /// Fits the whole page inside the viewport and centres it.
  ///
  /// On a tablet this is the right default: an A4 page at fit-width is almost
  /// always taller than the screen, so the bottom of the page (and anything
  /// inserted there, such as a transcribed formula) would start off-screen.
  static ViewportTransform fitPage(
    double pageWidth,
    double pageHeight,
    Size viewport, {
    double margin = 20,
  }) {
    if (viewport.width <= 0 || viewport.height <= 0) {
      return const ViewportTransform();
    }
    final scale = math
        .min(
          (viewport.width - margin * 2) / pageWidth,
          (viewport.height - margin * 2) / pageHeight,
        )
        .clamp(minScale, maxScale)
        .toDouble();
    final offset = Offset(
      (viewport.width - pageWidth * scale) / 2,
      (viewport.height - pageHeight * scale) / 2,
    );
    return ViewportTransform(scale: scale, offset: offset);
  }
}

/// Pointer bookkeeping shared by the canvas widget.
///
/// The widget feeds raw pointer events here; this class decides whether the
/// gesture is a stroke, an erase, a lasso, a pan or a pinch. Keeping it out of
/// the widget makes the rules testable and prevents recognizer conflicts.
class CanvasGestureController {
  CanvasGestureController({this.penOnly = true});

  bool penOnly;

  final Map<int, PointerDeviceKind> _kinds = {};
  final Set<int> _stylusPointers = {};
  final Set<int> _touchPointers = {};
  CanvasMode mode = CanvasMode.idle;
  Offset? _panAnchor;
  double? _pinchStartDistance;
  Offset? _pinchStartCenter;
  ViewportTransform _pinchStartViewport = const ViewportTransform();

  int get pointerCount => _kinds.length;
  bool get stylusActive => _stylusPointers.isNotEmpty;

  bool isStylus(PointerDeviceKind kind) =>
      kind == PointerDeviceKind.stylus ||
      kind == PointerDeviceKind.invertedStylus ||
      kind == PointerDeviceKind.unknown && _stylusPointers.isNotEmpty;

  void down(int pointer, PointerDeviceKind kind) {
    _kinds[pointer] = kind;
    if (kind == PointerDeviceKind.stylus ||
        kind == PointerDeviceKind.invertedStylus) {
      _stylusPointers.add(pointer);
    } else {
      _touchPointers.add(pointer);
    }
  }

  void up(int pointer) {
    _kinds.remove(pointer);
    _stylusPointers.remove(pointer);
    _touchPointers.remove(pointer);
  }

  void reset() {
    _kinds.clear();
    _stylusPointers.clear();
    _touchPointers.clear();
    mode = CanvasMode.idle;
    _panAnchor = null;
    _pinchStartDistance = null;
    _pinchStartCenter = null;
  }

  /// Decides what a pointer-down means for the active [tool] ("pen",
  /// "highlighter", "eraser", "lasso", "hand", "text", "math", "ai").
  CanvasMode modeForDown({
    required PointerDeviceKind kind,
    required String tool,
    required int touchCount,
  }) {
    if (touchCount >= 2) return CanvasMode.panning;
    if (kind == PointerDeviceKind.touch) {
      if (penOnly || tool == 'hand') return CanvasMode.panning;
      if (stylusActive) return CanvasMode.panning;
    }
    if (tool == 'hand') return CanvasMode.panning;
    if (tool == 'eraser') return CanvasMode.erasing;
    if (tool == 'lasso') return CanvasMode.lassoing;
    if (tool == 'pen' || tool == 'highlighter') return CanvasMode.drawing;
    return CanvasMode.panning;
  }

  /// Pan state for one-finger/mouse drag.
  Offset? beginPan(Offset position) {
    _panAnchor = position;
    mode = CanvasMode.panning;
    return _panAnchor;
  }

  Offset? dragPan(Offset position) {
    final anchor = _panAnchor;
    if (anchor == null) return null;
    final delta = position - anchor;
    _panAnchor = position;
    return delta;
  }

  void endPan() {
    _panAnchor = null;
    if (mode == CanvasMode.panning) mode = CanvasMode.idle;
  }

  /// Two-finger pinch bookkeeping. Returns a new viewport for the given
  /// positions, or null when fewer than two pointers are tracked.
  ViewportTransform? updatePinch(
    Offset a,
    Offset b,
    ViewportTransform current,
  ) {
    return updatePinchPoints([a, b], current);
  }

  /// Uses all contacts: a third finger controls the notebook overview instead
  /// of being silently ignored. Reset on contact-count changes before calling.
  ViewportTransform? updatePinchPoints(
    List<Offset> points,
    ViewportTransform current,
  ) {
    if (points.length < 2) return null;
    final center = centroid(points);
    final distance =
        points.fold<double>(
          0,
          (sum, point) => sum + (point - center).distance,
        ) /
        points.length;
    if (_pinchStartDistance == null) {
      _pinchStartDistance = distance;
      _pinchStartCenter = center;
      _pinchStartViewport = current;
      return null;
    }
    final startDistance = _pinchStartDistance!;
    if (startDistance <= 0) return current;
    final scale = (_pinchStartViewport.scale * distance / startDistance).clamp(
      ViewportTransform.minScale,
      ViewportTransform.maxScale,
    );
    final scene = _pinchStartViewport.toScene(_pinchStartCenter!);
    return ViewportTransform(scale: scale, offset: center - scene * scale);
  }

  /// Whether a two-finger pinch is in progress (used to snap zoom on release).
  bool get pinchActive => _pinchStartDistance != null;

  void endPinch() {
    _pinchStartDistance = null;
    _pinchStartCenter = null;
  }

  static Offset centroid(Iterable<Offset> points) {
    if (points.isEmpty) return Offset.zero;
    var sum = Offset.zero;
    for (final p in points) {
      sum += p;
    }
    return sum / points.length.toDouble();
  }
}
