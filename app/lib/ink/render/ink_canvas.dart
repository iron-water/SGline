import 'dart:math' as math;

import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';

import '../../core/model/block.dart';
import '../../core/model/page.dart';
import '../../core/model/page_grid.dart';
import '../../core/model/stroke.dart';
import '../../ui/theme/palette.dart';
import '../geometry/spatial_index.dart';
import '../input/canvas_gesture_controller.dart';
import '../input/editor_tool.dart';
import '../input/palm_filter.dart';
import '../input/pointer_claims.dart';
import '../input/stroke_sampler.dart';
import '../input/stylus_button.dart';
import '../input/stylus_button_bridge.dart';
import '../input/stylus_button_gesture.dart';
import '../input/temporary_eraser.dart';
import '../ops/lasso.dart';
import '../ops/stroke_eraser.dart';
import 'canvas_document.dart';
import 'ink_painter.dart';
import 'page_block_layout.dart';
import 'paper_tiles.dart';

/// The pure ink canvas: paper tiles, ink, raw pointer routing and positioned
/// slots for host-supplied block overlays.
///
/// Gestures are handled with a [Listener] rather than the gesture arena so the
/// first pen sample paints immediately and never waits for a recognizer
/// timeout. Pinch/pan are computed here from raw pointers.
class InkCanvas extends StatefulWidget {
  const InkCanvas({
    super.key,
    required this.controller,
    required this.onRequestBlock,
    required this.onEditBlock,
    this.paperTone,
    this.paperGridColor,
    this.blockBuilder,
    this.blockCacheToken,
    this.onReadPageAnswers,
    this.onSelectionChanged,
    required this.onStylusRingRequested,
    required this.onStylusRingDismissed,
    required this.menuOpen,
    this.showGuides = true,
    this.onStylusRingButton,
    this.onStrokeCompleted,
    this.pageOverlay,
    this.screenOverlay,
    this.pageNavigationLocked = false,
    this.onToolConsumed,
    this.highlightBlockId,
    this.onViewportChanged,
    this.onSideDockToggle,
    this.onTopDockFlip,
  });

  final InkCanvasController controller;
  final void Function(Offset scenePoint) onRequestBlock;
  final void Function(NoteBlock block) onEditBlock;
  final Color? paperTone;
  final Color? paperGridColor;
  final InkBlockBuilder? blockBuilder;
  final Object? Function(NoteBlock block)? blockCacheToken;
  final void Function(List<NoteBlock> blocks, int pageNumber, String docId)?
  onReadPageAnswers;
  final ValueChanged<Set<String>>? onSelectionChanged;
  final ValueChanged<Offset> onStylusRingRequested;
  final VoidCallback onStylusRingDismissed;
  final bool menuOpen;

  /// Retained for compatibility with stored guide preferences.
  final bool showGuides;
  final ValueChanged<OffsetEvent>? onStylusRingButton;
  final ValueChanged<InkStroke>? onStrokeCompleted;
  final Widget? pageOverlay;
  final Widget? screenOverlay;
  final bool pageNavigationLocked;
  final VoidCallback? onToolConsumed;

  /// Block to ring with a highlight (set when arriving from the graph page).
  final String? highlightBlockId;

  /// Reports the current overview step so the dock can show it.
  final ValueChanged<int>? onViewportChanged;

  /// Two-finger horizontal swipe: show/hide the side dock.
  final ValueChanged<bool>? onSideDockToggle;

  /// Two-finger vertical swipe: move the top dock to the opposite edge.
  final VoidCallback? onTopDockFlip;

  @override
  State<InkCanvas> createState() => InkCanvasState();
}

class InkCanvasState extends State<InkCanvas> {
  final _live = LiveStroke();

  @override
  void initState() {
    super.initState();
    _stylusBridge.listen(onEvent: _onNativeStylusButton);
  }

  @override
  void dispose() {
    _stylusBridge.dispose();
    _live.dispose();
    super.dispose();
  }

  @override
  void didUpdateWidget(covariant InkCanvas oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (!oldWidget.menuOpen && widget.menuOpen) _cancelForMenu();
  }

  void _cancelForMenu() {
    _sampler = null;
    _eraserPoint = null;
    _lasso = null;
    _pointerPositions.clear();
    _pointerKinds.clear();
    _ignoredPointers.clear();
    _palm.reset();
    _live.clear();
    _temporaryEraser.reset();
    _stylusButtons.reset();
    _gesture.reset();
    _touchStart = null;
    _edgePull = Offset.zero;
    _multiTouchSequence = false;
  }

  final _gesture = CanvasGestureController();
  final _palm = PalmFilter();
  final Map<int, Offset> _pointerPositions = {};
  final Map<int, PointerDeviceKind> _pointerKinds = {};
  final Set<int> _ignoredPointers = {};
  StrokeSampler? _sampler;
  ViewportTransform _viewport = const ViewportTransform();
  bool _overview = false;
  bool get inOverview => _overview;
  Offset? _touchStart;
  Offset _edgePull = Offset.zero;
  bool _multiTouchSequence = false;
  final Map<
    String,
    ({NoteBlock block, bool dark, Object? token, Widget widget})
  >
  _blockCache = {};
  PageBlockLayout? _blockLayout;
  final _index =
      StrokeSpatialIndex(); // current page only; no retained closed sheets

  Size _viewportSize = Size.zero;
  String? _pageId;
  List<Offset>? _lasso;
  Set<String> get _selected =>
      widget.controller.current?.selectedStrokeIds ?? const {};
  Set<String>? _lastIds;
  List<InkStroke>? _selectionSource;
  List<InkStroke> _selection = const [];

  List<InkStroke> _selectionOn(NotePage page) {
    final ids = _selected;
    if (ids.isEmpty) {
      _selectionSource = null;
      _lastIds = null;
      return _selection = const [];
    }
    if (!identical(_selectionSource, page.strokes) ||
        !identical(_lastIds, ids)) {
      _selectionSource = page.strokes;
      _lastIds = ids;
      _selection = page.strokes.where((s) => ids.contains(s.id)).toList();
    }
    return _selection;
  }

  final _temporaryEraser = TemporaryEraserController();
  final _stylusButtons = StylusButtonGestureController();
  final _stylusBridge = StylusButtonBridge();
  Offset? _eraserPoint;
  Offset? _selectionDragStart;
  List<InkStroke>? _selectionDragOriginals;
  Offset _selectionDragDelta = Offset.zero;
  bool _selectionDragCancelled = false;

  /// Exposed so the toolbar can fit the page or zoom.
  ViewportTransform get viewport => _viewport;

  /// Compatibility for old diagnostics; no discrete zoom ladder remains.
  int get sheetsVisible =>
      _overview ? widget.controller.current!.doc.pages.length : 1;

  /// Ink is accepted on finite sheets, at any continuous page zoom. Legacy
  /// oversized sheets remain accessible without changing their saved geometry.
  bool get atPageScale => !_overview && !isLegacyPage;

  bool get isLegacyPage {
    final page = widget.controller.current?.page;
    return page != null &&
        (page.width > a4Width + 1 || page.height > a4Height + 1);
  }

  void _notifyViewport() {
    if (_viewportSize == Size.zero) return;
    widget.onViewportChanged?.call(sheetsVisible);
  }

  void cycleZoomLadder() => fitPage();

  void fitPage() {
    final page = widget.controller.current?.page;
    if (page != null) revealPage(page);
  }

  void zoomBy(double factor) {
    final focal = Offset(_viewportSize.width / 2, _viewportSize.height / 2);
    setState(() => _viewport = _clampViewport(_viewport.zoomAt(focal, factor)));
    _notifyViewport();
  }

  /// Brings [page] to the middle of the viewport, zooming out first when the
  /// sheet does not fit. Used after adding a neighbour so the new sheet is
  /// never half off-screen with its handles out of reach.
  void revealPage(NotePage page, {double margin = 28}) {
    if (_viewportSize == Size.zero) return;
    _overview = false;
    // The canvas may be several A4 sheets long; opening a note should put you
    // at writing size on the first sheet, not zoom out until everything fits.
    final fitScale = math.min(
      (_viewportSize.width - margin * 2) / a4Width,
      (_viewportSize.height - margin * 2) / a4Height,
    );
    // New sheets open fitted to A4. Legacy oversized sheets retain writing-size
    // text and can be panned, rather than shrinking all historical content.
    final target = fitScale.clamp(
      ViewportTransform.minScale,
      ViewportTransform.maxScale,
    );
    final drawnWidth = page.width * target;
    final drawnHeight = page.height * target;
    final offset = Offset(
      drawnWidth + margin * 2 <= _viewportSize.width
          ? (_viewportSize.width - drawnWidth) / 2
          : margin,
      drawnHeight + margin * 2 <= _viewportSize.height
          ? (_viewportSize.height - drawnHeight) / 2
          : margin,
    );
    setState(() {
      _viewport = _clampViewport(
        ViewportTransform(scale: target, offset: offset),
      );
    });
    _notifyViewport();
  }

  /// Pans just enough to bring [rect] into view. Used when a pen-talk answer is
  /// written below the fold. Never moves while a pointer is down: the paper
  /// must not slide under a pen that is still writing.
  void revealRect(Rect rect, {double margin = 72}) {
    if (_viewportSize == Size.zero) return;
    if (_pointerPositions.isNotEmpty) return;
    final topLeft = _viewport.toScreen(rect.topLeft);
    final bottomRight = _viewport.toScreen(rect.bottomRight);
    var dx = 0.0;
    var dy = 0.0;
    if (topLeft.dx < margin) dx = margin - topLeft.dx;
    if (bottomRight.dx > _viewportSize.width - margin) {
      dx = _viewportSize.width - margin - bottomRight.dx;
    }
    if (topLeft.dy < margin) dy = margin - topLeft.dy;
    if (bottomRight.dy > _viewportSize.height - margin) {
      dy = _viewportSize.height - margin - bottomRight.dy;
    }
    // A tall answer cannot fit: show its newest (bottom) end instead of its
    // top, because that is where the stream is writing.
    if (rect.height * _viewport.scale > _viewportSize.height - margin * 2) {
      dy = _viewportSize.height - margin - bottomRight.dy;
    }
    if (dx.abs() < 0.5 && dy.abs() < 0.5) return;
    setState(() => _viewport = _clampViewport(_viewport.panBy(Offset(dx, dy))));
  }

  void fitToWidth() {
    final editor = widget.controller.current;
    if (editor == null) return;
    setState(() {
      _viewport = ViewportTransform.fitWidth(
        editor.page.width,
        _viewportSize.width,
      );
    });
  }

  /// Each sheet stores local page coordinates; the notebook grid is only used
  /// in the three-finger overview.
  Offset _plane(Offset local) => _viewport.toScene(local);

  /// Screen point -> canvas point (what the ink sidecar stores).
  Offset _toScene(Offset local) => _plane(local);

  /// Two-finger transforms stay inside the active sheet. Only the overview can
  /// show empty desk; drawing there cannot create a sheet.
  ViewportTransform _clampViewport(ViewportTransform v) {
    if (_overview) return v;
    final page = widget.controller.current?.page;
    if (page == null || _viewportSize == Size.zero) return v;
    final min = ViewportTransform.fitPage(
      a4Width,
      a4Height,
      _viewportSize,
      margin: 28,
    ).scale;
    final scale = v.scale.clamp(min, ViewportTransform.maxScale);
    double clampAxis(double offset, double length, double screen) {
      final drawn = length * scale;
      if (drawn <= screen - 56) return (screen - drawn) / 2;
      return offset.clamp(screen - drawn - 28, 28);
    }

    return ViewportTransform(
      scale: scale,
      offset: Offset(
        clampAxis(v.offset.dx, page.width, _viewportSize.width),
        clampAxis(v.offset.dy, page.height, _viewportSize.height),
      ),
    );
  }

  void _enterOverview() {
    final editor = widget.controller.current;
    if (_overview || editor == null) return;
    final origin = _overviewRect(widget.controller.pagePosition(editor.page)!)
        .topLeft;
    _viewport = _viewport.copyWith(
      offset: _viewport.offset - origin * _viewport.scale,
    );
    _overview = true;
    _edgePull = Offset.zero;
    widget.controller.clearSelection();
    widget.onSelectionChanged?.call(const {});
  }

  /// A single-finger overscroll is an explicit page request. Pinches, pen
  /// contacts and ordinary in-page pans can never allocate pages.
  void _finishPageSwipe() {
    if (widget.pageNavigationLocked ||
        _overview ||
        _multiTouchSequence ||
        _edgePull.distance < 96) {
      return;
    }
    final horizontal = _edgePull.dx.abs() > _edgePull.dy.abs();
    final dx = horizontal ? (_edgePull.dx < 0 ? 1 : -1) : 0;
    final dy = horizontal ? 0 : (_edgePull.dy < 0 ? 1 : -1);
    if (widget.controller.navigatePage(dx, dy)) fitPage();
  }

  Widget _cachedBlock(NoteBlock block, bool dark, String docId) {
    final builder = widget.blockBuilder;
    if (builder == null) return const SizedBox.shrink();
    final token = widget.blockCacheToken?.call(block);
    final cached = _blockCache[block.id];
    if (cached != null &&
        identical(cached.block, block) &&
        cached.dark == dark &&
        identical(cached.token, token)) {
      return cached.widget;
    }
    final child = RepaintBoundary(
      child: builder(
        context,
        block,
        dark,
        '$docId:${block.page}:${block.id}',
      ),
    );
    _blockCache[block.id] = (
      block: block,
      dark: dark,
      token: token,
      widget: child,
    );
    return child;
  }

  void _readPageAnswers() {
    final editor = widget.controller.current;
    final reader = widget.onReadPageAnswers;
    if (editor == null || reader == null) return;
    reader(_layoutFor(editor).blocks, editor.pageNumber, editor.doc.id);
  }

  // ---- pointer routing ---------------------------------------------------

  /// The S Pen barrel button is a temporary modifier. The selected toolbar
  /// tool is restored as soon as the button is released or the pointer is
  /// cancelled, so a user never gets stuck in eraser mode.
  EditorTool _toolForPointer(InkCanvasStateView editor, PointerEvent event) {
    return _temporaryEraser.toolFor(
      pointer: event.pointer,
      selected: editor.tool.tool,
      barrelPressed: StylusButton.isBarrelPressed(event.buttons),
      stylus: _gesture.isStylus(event.kind),
    );
  }

  void _clearTemporaryTool(int pointer) {
    _temporaryEraser.clear(pointer);
  }

  bool _isStylus(PointerEvent event) =>
      _gesture.isStylus(event.kind) ||
      event.kind == PointerDeviceKind.stylus ||
      event.kind == PointerDeviceKind.invertedStylus;

  void _handleStylusButtons(PointerEvent event) {
    if (!_isStylus(event)) return;
    final editor = widget.controller.current;
    // Flutter hover samples often report buttons=0 even while Android has
    // already delivered the airborne S Pen button press. The native bridge is
    // authoritative for that edge; clearing here made the next tip contact
    // lose temporary-eraser mode on real Samsung hardware.
    if (StylusButton.isBarrelPressed(event.buttons) && editor != null) {
      _temporaryEraser.armForNextContact(editor.tool.tool);
    }
    final action = _stylusButtons.update(
      pointer: event.pointer,
      stylus: true,
      buttons: event.buttons,
      position: event.localPosition,
    );
    if (action == StylusButtonAction.doubleTap) {
      _temporaryEraser.clearArmed();
      widget.onStylusRingRequested(event.localPosition);
    }
  }

  Offset _nativeToCanvas(Offset position) {
    final renderObject = context.findRenderObject();
    if (renderObject is RenderBox) {
      return renderObject.globalToLocal(position);
    }
    return position;
  }

  void _onNativeStylusButton(OffsetEvent event) {
    final position = _nativeToCanvas(event.position);
    if (widget.menuOpen) {
      widget.onStylusRingButton?.call(event.copyWith(position: position));
      return;
    }
    final editor = widget.controller.current;
    if (event.type == 'press') {
      if (editor != null) {
        _temporaryEraser.armForNextContact(editor.tool.tool);
      }
    } else if (event.type == 'release') {
      _temporaryEraser.clearArmed();
    }
    final action = _stylusButtons.update(
      pointer: event.pointerId ?? -1,
      stylus: true,
      buttons: event.buttons,
      position: position,
      now: event.time,
    );
    if (action == StylusButtonAction.doubleTap && !widget.menuOpen) {
      _temporaryEraser.clearArmed();
      widget.onStylusRingRequested(position);
    }
  }

  void _onPointerHover(PointerHoverEvent event) {
    if (widget.menuOpen) return;
    _handleStylusButtons(event);
  }

  void _onPointerDown(PointerDownEvent event) {
    if (InkPointerClaims.take(event.pointer)) {
      // A control on the paper (slider, button) owns this pointer.
      _ignoredPointers.add(event.pointer);
      return;
    }
    if (widget.menuOpen) return;
    final editor = widget.controller.current;
    if (editor == null) return;
    final selection = _selectionScreenBounds(editor);
    if (selection != null && selection.contains(event.localPosition)) {
      // The selection drag recognizer owns this sequence; raw routing must
      // not also start a new pen stroke underneath it.
      _ignoredPointers.add(event.pointer);
      return;
    }
    if (_selected.isNotEmpty) {
      widget.controller.clearSelection();
      widget.onSelectionChanged?.call(const {});
      setState(() {});
    }
    if (event.kind == PointerDeviceKind.touch &&
        (_gesture.stylusActive ||
            event.radiusMajor > _palm.maxPalmRadius ||
            event.radiusMinor > _palm.maxPalmRadius)) {
      _ignoredPointers.add(event.pointer);
      return;
    }
    if (event.kind == PointerDeviceKind.stylus ||
        event.kind == PointerDeviceKind.invertedStylus) {
      // A resting hand must not prevent the pen from starting a stroke.
      final touches = _pointerKinds.entries
          .where((entry) => entry.value == PointerDeviceKind.touch)
          .map((entry) => entry.key)
          .toList();
      for (final pointer in touches) {
        _pointerKinds.remove(pointer);
        _pointerPositions.remove(pointer);
        _gesture.up(pointer);
        _ignoredPointers.add(pointer);
      }
      if (touches.isNotEmpty) {
        _gesture.endPinch();
        _gesture.endPan();
      }
    }
    _handleStylusButtons(event);
    final tool = _toolForPointer(editor, event).name;
    _pointerPositions[event.pointer] = event.localPosition;
    _pointerKinds[event.pointer] = event.kind;
    _gesture.down(event.pointer, event.kind);

    if (_pointerPositions.length == 1) {
      _touchStart = event.localPosition;
      _edgePull = Offset.zero;
      _multiTouchSequence = false;
    }

    final isPen = _isStylus(event);
    if (isPen) {
      _palm.notePen(
        at: DateTime.now(),
        x: event.localPosition.dx,
        y: event.localPosition.dy,
        down: true,
      );
    }

    if (_pointerPositions.length >= 2) {
      // A second pointer always means pinch/pan; cancel any in-flight stroke.
      if (_gesture.mode == CanvasMode.drawing ||
          _gesture.mode == CanvasMode.erasing) {
        _sampler = null;
        _live.setStroke(null);
      }
      _gesture.mode = CanvasMode.panning;
      _multiTouchSequence = true;
      _edgePull = Offset.zero;
      _gesture.endPinch();
      if (_pointerPositions.length >= 3) _enterOverview();
      if (!_overview || _pointerPositions.length >= 3) {
        _gesture.updatePinchPoints(
          _pointerPositions.values.toList(),
          _viewport,
        );
      }
      setState(() {});
      return;
    }

    if (_overview || isLegacyPage) {
      _gesture.beginPan(event.localPosition);
      return;
    }

    if (isPen &&
        !(Offset.zero & const Size(a4Width, a4Height)).contains(
          _toScene(event.localPosition),
        )) {
      _pointerPositions.remove(event.pointer);
      _pointerKinds.remove(event.pointer);
      _gesture.up(event.pointer);
      _ignoredPointers.add(event.pointer);
      return;
    }

    if (!isPen &&
        !_palm.allowsTouch(
          at: DateTime.now(),
          x: event.localPosition.dx,
          y: event.localPosition.dy,
          radiusMajor: event.radiusMajor,
          radiusMinor: event.radiusMinor,
        ) &&
        tool != 'hand' &&
        tool != 'eraser') {
      // Palm / finger while pen-only: pan instead of drawing.
      _gesture.beginPan(event.localPosition);
      return;
    }

    final mode = _gesture.modeForDown(
      kind: event.kind,
      tool: tool,
      touchCount: _pointerPositions.length,
    );

    switch (mode) {
      case CanvasMode.drawing:
        _startStroke(
          event,
          editor,
          toolOverride: _toolForPointer(editor, event),
        );
      case CanvasMode.erasing:
        _gesture.mode = CanvasMode.erasing;
        _eraserPoint = _toScene(event.localPosition);
        _live.setEraser(_eraserPoint);
        _eraseAt(_eraserPoint!, previous: null);
      case CanvasMode.lassoing:
        _gesture.mode = CanvasMode.lassoing;
        _lasso = [_toScene(event.localPosition)];
        _live.setLasso(_lasso);
      case CanvasMode.panning:
        _gesture.beginPan(event.localPosition);
      case CanvasMode.idle:
      case CanvasMode.transforming:
        break;
    }
  }

  void _startStroke(
    PointerEvent event,
    InkCanvasStateView editor, {
    EditorTool? toolOverride,
  }) {
    final tool = toolOverride == null
        ? editor.tool
        : editor.tool.copyWith(tool: toolOverride);
    final pressureKnown =
        event.pressureMax > 0 && event.kind != PointerDeviceKind.mouse;
    _sampler = StrokeSampler(
      style: tool.style,
      color: tool.activeColor,
      brush: tool.brush,
      pressureKnown: pressureKnown,
    );
    final scene = _toScene(event.localPosition);
    final pressure = pressureKnown
        ? ((event.pressure - event.pressureMin) /
                  math.max(1, event.pressureMax - event.pressureMin))
              .clamp(0.05, 1.0)
        : null;
    _sampler!.add(x: scene.dx, y: scene.dy, pressure: pressure);
    _gesture.mode = CanvasMode.drawing;
    _live.setStroke(_sampler);
  }

  void _onPointerMove(PointerMoveEvent event) {
    if (widget.menuOpen) return;
    if (_ignoredPointers.contains(event.pointer)) return;
    _handleStylusButtons(event);
    _pointerPositions[event.pointer] = event.localPosition;
    final editor = widget.controller.current;
    if (editor == null) return;

    // A barrel button can be pressed or released after the pen has already
    // touched down. Treat the button as a modifier for this pointer sequence.
    final temporaryTool = _toolForPointer(editor, event);
    if (temporaryTool == EditorTool.eraser &&
        _gesture.mode == CanvasMode.drawing) {
      _sampler = null;
      _live.setStroke(null);
      _gesture.mode = CanvasMode.erasing;
      _eraserPoint = _toScene(event.localPosition);
      _live.setEraser(_eraserPoint);
      _eraseAt(_eraserPoint!, previous: null);
    } else if (temporaryTool != EditorTool.eraser &&
        _gesture.mode == CanvasMode.erasing) {
      _eraserPoint = null;
      _live.setEraser(null);
      if (temporaryTool.drawsInk) {
        _startStroke(event, editor, toolOverride: temporaryTool);
      } else {
        _gesture.mode = CanvasMode.panning;
      }
    }

    if (_gesture.isStylus(event.kind)) {
      _palm.notePen(
        at: DateTime.now(),
        x: event.localPosition.dx,
        y: event.localPosition.dy,
        down: true,
      );
    }

    if (_pointerPositions.length >= 2) {
      final positions = _pointerPositions.values.toList();
      if (_overview && positions.length < 3) return;
      final next = _gesture.updatePinchPoints(positions, _viewport);
      if (next != null) setState(() => _viewport = _clampViewport(next));
      return;
    }

    // Contacts left over after a pinch cannot become a swipe-to-add gesture.
    if (_multiTouchSequence) return;

    switch (_gesture.mode) {
      case CanvasMode.drawing:
        final sampler = _sampler;
        if (sampler == null) return;
        final raw = _toScene(event.localPosition);
        final scene = Offset(
          raw.dx.clamp(0, a4Width),
          raw.dy.clamp(0, a4Height),
        );
        final pressureKnown =
            event.pressureMax > 0 && event.kind != PointerDeviceKind.mouse;
        final pressure = pressureKnown
            ? ((event.pressure - event.pressureMin) /
                      math.max(1, event.pressureMax - event.pressureMin))
                  .clamp(0.05, 1.0)
            : null;
        final changed = sampler.add(
          x: scene.dx,
          y: scene.dy,
          pressure: pressure,
          velocity:
              event.delta.distance /
              math.max(1, event.timeStamp.inMilliseconds == 0 ? 1 : 8),
        );
        if (changed) _live.sampleChanged();
      case CanvasMode.erasing:
        final point = _toScene(event.localPosition);
        _eraseAt(point, previous: _eraserPoint);
        _eraserPoint = point;
        _live.setEraser(point);
      case CanvasMode.lassoing:
        _lasso?.add(_toScene(event.localPosition));
        _live.setLasso(_lasso);
      case CanvasMode.panning:
        // Formula reading happens in the separate reader. A drag that starts
        // on a text block must still navigate the paper.
        final delta = _gesture.dragPan(event.localPosition);
        if (delta != null) {
          final next = _viewport.panBy(delta);
          final bounded = _clampViewport(next);
          setState(() {
            if (event.kind == PointerDeviceKind.touch && !_overview) {
              final excess = next.offset - bounded.offset;
              _edgePull = excess.distance > 0.1
                  ? _edgePull + excess
                  : Offset.zero;
            }
            _viewport = bounded;
          });
        }
      case CanvasMode.idle:
      case CanvasMode.transforming:
        break;
    }
  }

  void _onPointerUp(PointerUpEvent event) {
    if (widget.menuOpen) return;
    if (_ignoredPointers.remove(event.pointer)) return;
    _handleStylusButtons(event);
    _gesture.up(event.pointer);
    _clearTemporaryTool(event.pointer);
    _stylusButtons.clear(event.pointer);
    _pointerPositions.remove(event.pointer);
    _pointerKinds.remove(event.pointer);
    if (_gesture.isStylus(event.kind)) {
      _palm.notePen(
        at: DateTime.now(),
        x: event.localPosition.dx,
        y: event.localPosition.dy,
        down: false,
      );
    }
    if (_multiTouchSequence) {
      _gesture.endPinch();
      if (_pointerPositions.length >= 2 &&
          (!_overview || _pointerPositions.length >= 3)) {
        _gesture.updatePinchPoints(
          _pointerPositions.values.toList(),
          _viewport,
        );
      }
      if (_pointerPositions.isEmpty) {
        _multiTouchSequence = false;
        _gesture.endPan();
        _gesture.mode = CanvasMode.idle;
        _notifyViewport();
      }
      return;
    }

    switch (_gesture.mode) {
      case CanvasMode.drawing:
        final stroke = _sampler?.finish();
        _sampler = null;
        _live.setStroke(null);
        if (stroke != null) {
          final saved = widget.controller.addStroke(stroke);
          widget.onStrokeCompleted?.call(saved);
        }
      case CanvasMode.erasing:
        _eraserPoint = null;
        _live.setEraser(null);
      case CanvasMode.lassoing:
        _finishLasso();
      case CanvasMode.panning:
        _gesture.endPan();
        _gesture.endPinch();
        if (_overview &&
            !widget.pageNavigationLocked &&
            _touchStart != null &&
            (event.localPosition - _touchStart!).distance < 12) {
          final point = _viewport.toScene(event.localPosition);
          final pos = _overviewCell(point);
          final i = widget.controller.pageAt(pos.x, pos.y);
          if (i != null && _overviewRect(pos).contains(point)) {
            widget.controller.selectPage(i);
            fitPage();
          }
        } else {
          _finishPageSwipe();
        }
      case CanvasMode.idle:
      case CanvasMode.transforming:
        break;
    }
    _gesture.mode = _pointerPositions.isEmpty ? CanvasMode.idle : _gesture.mode;
    if (_edgePull != Offset.zero) setState(() => _edgePull = Offset.zero);
    _touchStart = null;
  }

  void _onPointerCancel(PointerCancelEvent event) {
    if (_ignoredPointers.remove(event.pointer)) return;
    if (widget.menuOpen) {
      _cancelForMenu();
      return;
    }
    _clearTemporaryTool(event.pointer);
    _stylusButtons.clear(event.pointer);
    _gesture.up(event.pointer);
    _pointerPositions.remove(event.pointer);
    _pointerKinds.remove(event.pointer);
    _sampler = null;
    _live.clear();
    _lasso = null;
    _temporaryEraser.reset();
    _stylusButtons.reset();
    _gesture.reset();
    _pointerPositions.clear();
    _pointerKinds.clear();
    _palm.reset();
    _edgePull = Offset.zero;
    _multiTouchSequence = false;
    _touchStart = null;
  }

  // ---- erasing -----------------------------------------------------------

  void _eraseAt(Offset scene, {Offset? previous}) {
    final editor = widget.controller.current;
    if (editor == null) return;
    final page = editor.page;
    final radius = editor.tool.eraserSize / 2;
    final from = previous ?? scene;
    _index.ensure(page.strokes); // multiple events may arrive before build
    final swept = Rect.fromPoints(from, scene).inflate(radius);
    final candidates = _index.strokesInRect(
      swept.left,
      swept.top,
      swept.right,
      swept.bottom,
    );
    final wholeStroke = editor.tool.eraserMode == 'stroke';
    final result = wholeStroke
        ? StrokeEraser.eraseWhole(
            candidates,
            x0: from.dx,
            y0: from.dy,
            x1: scene.dx,
            y1: scene.dy,
            radius: radius,
          )
        : StrokeEraser.eraseArea(
            candidates,
            x0: from.dx,
            y0: from.dy,
            x1: scene.dx,
            y1: scene.dy,
            radius: radius,
          );
    if (result.isEmpty) return;
    widget.controller.removeStrokes(
      result.removedIds.toSet(),
      add: result.added,
    );
  }

  // ---- lasso -------------------------------------------------------------

  Rect? _selectionScreenBounds(InkCanvasStateView editor) {
    final bounds = Lasso.boundsOf(_selectionOn(editor.page));
    if (bounds == null) return null;
    return Rect.fromLTRB(
      bounds[0] * _viewport.scale + _viewport.offset.dx,
      bounds[1] * _viewport.scale + _viewport.offset.dy,
      bounds[2] * _viewport.scale + _viewport.offset.dx,
      bounds[3] * _viewport.scale + _viewport.offset.dy,
    ).inflate(16);
  }

  void _finishLasso() {
    final points = _lasso;
    _lasso = null;
    _live.setLasso(null);
    if (points == null || points.length < 3) {
      widget.controller.clearSelection();
      widget.onSelectionChanged?.call(const {});
      setState(() {});
      return;
    }
    final editor = widget.controller.current;
    if (editor == null) return;
    final polygon = [for (final p in points) (p.dx, p.dy)];
    var bounds = Rect.fromPoints(points.first, points.first);
    for (final p in points) {
      bounds = bounds.expandToInclude(Rect.fromPoints(p, p));
    }
    _index.ensure(editor.page.strokes);
    final hits = Lasso.select(
      _index.strokesInRect(
        bounds.left,
        bounds.top,
        bounds.right,
        bounds.bottom,
      ),
      polygon,
    );
    final ids = {for (final s in hits) s.id};
    widget.controller.select(ids);
    widget.onSelectionChanged?.call(ids);
    setState(() {});
  }

  void _onSelectionDragStart(DragStartDetails details) {
    final editor = widget.controller.current;
    if (editor == null || _selected.isEmpty) return;
    _selectionDragStart = details.localPosition;
    _selectionDragCancelled = false;
    _selectionDragDelta = Offset.zero;
    _selectionDragOriginals = _selectionOn(editor.page);
  }

  void _onSelectionDragUpdate(DragUpdateDetails details) {
    final start = _selectionDragStart;
    final originals = _selectionDragOriginals;
    if (start == null || originals == null) return;
    setState(
      () => _selectionDragDelta =
          (details.localPosition - start) / _viewport.scale,
    );
  }

  void _onSelectionDragEnd(DragEndDetails details) {
    if (_selectionDragCancelled) {
      _onSelectionDragCancel();
      return;
    }
    final originals = _selectionDragOriginals;
    final editor = widget.controller.current;
    if (originals != null &&
        editor != null &&
        _selectionDragDelta != Offset.zero) {
      final moved = [
        for (final s in originals)
          s.translated(_selectionDragDelta.dx, _selectionDragDelta.dy),
      ];
      widget.controller.replaceStrokesInBounds([
        for (final s in editor.page.strokes)
          if (!_selected.contains(s.id)) s,
        ...moved,
      ], 'Move selection');
    }
    _selectionDragStart = null;
    _selectionDragOriginals = null;
    _selectionDragDelta = Offset.zero;
    setState(() {});
  }

  void _onSelectionDragCancel() {
    _selectionDragStart = null;
    _selectionDragOriginals = null;
    _selectionDragDelta = Offset.zero;
    setState(() {});
  }

  // ---- build -------------------------------------------------------------

  PageBlockLayout _layoutFor(InkCanvasStateView editor) {
    final size = Size(editor.page.width, editor.page.height);
    final cached = _blockLayout;
    if (cached != null &&
        identical(cached.source, editor.doc.blocks) &&
        cached.pageNumber == editor.pageNumber &&
        cached.pageSize == size) {
      return cached;
    }
    return _blockLayout = PageBlockLayout(
      editor.doc.blocks,
      editor.pageNumber,
      size,
    );
  }

  @override
  Widget build(BuildContext context) {
    InkCanvasStateView editor;
    try {
      final value = widget.controller.current;
      if (value == null) return const SizedBox.shrink();
      editor = value;
    } on StateError {
      // The host controller may still be initialising; show an empty canvas
      // for that frame instead of crashing.
      return const SizedBox.shrink();
    }
    // Keep palm rules in sync with the setting (the filter is created once).
    _palm.penOnly = editor.tool.penOnly;
    _gesture.penOnly = editor.tool.penOnly;
    final page = editor.page;
    if (_pageId != page.id) {
      _pageId = page.id;
      _blockCache.clear();
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted && _pageId == page.id && _viewportSize != Size.zero) {
          revealPage(page);
        }
      });
    }
    final isDark = Theme.of(context).brightness == Brightness.dark;
    final tone =
        widget.paperTone ??
        Palette.paperTones[isDark ? 'slate' : 'cream']!;
    final hairline =
        widget.paperGridColor ??
        Palette.paperGridColors[isDark ? 'slate' : 'cream']!;
    final layout = _overview ? null : _layoutFor(editor);
    if (!_overview) _index.ensure(page.strokes);

    return LayoutBuilder(
      builder: (context, constraints) {
        final size = Size(constraints.maxWidth, constraints.maxHeight);
        _viewportSize = size;

        final visible = Rect.fromPoints(
          _viewport.toScene(Offset.zero),
          _viewport.toScene(Offset(size.width, size.height)),
        ).inflate(120);
        final visibleBlocks = layout?.visible(visible) ?? const <NoteBlock>[];
        final ids = {for (final b in visibleBlocks) b.id};
        _blockCache.removeWhere((id, _) => !ids.contains(id));

        final canvas = Listener(
          behavior: HitTestBehavior.opaque,
          onPointerDown: _onPointerDown,
          onPointerHover: _onPointerHover,
          onPointerMove: _onPointerMove,
          onPointerUp: _onPointerUp,
          onPointerCancel: _onPointerCancel,
          onPointerSignal: (event) {
            if (event is PointerScrollEvent) {
              final factor = event.scrollDelta.dy > 0 ? 0.92 : 1.08;
              setState(
                () => _viewport = _clampViewport(
                  _viewport.zoomAt(event.localPosition, factor),
                ),
              );
            }
          },
          child: ClipRect(
            child: Stack(
              children: [
                Positioned.fill(
                  child: CustomPaint(painter: _DeskPainter(tone: tone)),
                ),
                if (_overview)
                  Positioned.fill(
                    child: IgnorePointer(
                      child: CustomPaint(
                        key: const ValueKey('notebook-overview'),
                        painter: _OverviewPainter(
                          grid: widget.controller.pageGrid,
                          active: editor.activePage,
                          viewport: _viewport,
                          tone: tone,
                          hairline: hairline,
                        ),
                      ),
                    ),
                  ),
                // Blocks retain logical layout sizes independent of zoom.
                // Outer layout and hit testing use the transformed size while
                // the inner page and blocks retain their logical dimensions.
                if (!_overview)
                  Positioned(
                    left: _viewport.offset.dx,
                    top: _viewport.offset.dy,
                    width: page.width * _viewport.scale,
                    height: page.height * _viewport.scale,
                    child: OverflowBox(
                      alignment: Alignment.topLeft,
                      minWidth: page.width,
                      maxWidth: page.width,
                      minHeight: page.height,
                      maxHeight: page.height,
                      child: Transform.scale(
                        scale: _viewport.scale,
                        alignment: Alignment.topLeft,
                        child: SizedBox(
                          width: page.width,
                          height: page.height,
                          child: ClipRect(
                            child: Stack(
                              clipBehavior: Clip.hardEdge,
                              children: [
                                Positioned.fill(
                                  child: IgnorePointer(
                                    child: PaperTiles(
                                      page: page,
                                      visible: visible,
                                      index: _index,
                                      tone: tone,
                                      hairline: hairline,
                                      darkInk: isDark,
                                      viewScale: _viewport.scale,
                                      omit: _selectionDragOriginals == null
                                          ? const {}
                                          : _selected,
                                    ),
                                  ),
                                ),
                                if (!isLegacyPage)
                                  Positioned.fill(
                                    child: IgnorePointer(
                                      child: RepaintBoundary(
                                        child: CustomPaint(
                                          willChange: true,
                                          painter: LiveInkPainter(
                                            live: _live,
                                            darkInk: isDark,
                                            selection: _selectionOn(page),
                                            eraserRadius:
                                                editor.tool.eraserSize / 2,
                                            dragOffset:
                                                _selectionDragOriginals == null
                                                ? null
                                                : _selectionDragDelta,
                                          ),
                                        ),
                                      ),
                                    ),
                                  ),
                                for (final block in visibleBlocks)
                                  Positioned(
                                    key: ValueKey('note-block-${block.id}'),
                                    left: block.rect.x,
                                    top: block.rect.y,
                                    width: block.rect.width,
                                    child: Stack(
                                      clipBehavior: Clip.none,
                                      children: [
                                        _cachedBlock(block, isDark, editor.doc.id),
                                        // Highlight the paragraph a graph jump landed on.
                                        // Painted *after* the card so it can never sit
                                        // behind it, and tinted as well as outlined so
                                        // it reads at a glance on a long page.
                                        if (block.id == widget.highlightBlockId)
                                          Positioned.fill(
                                            child: IgnorePointer(
                                              child: DecoratedBox(
                                                key: const ValueKey(
                                                  'studyjump-highlight',
                                                ),
                                                decoration: BoxDecoration(
                                                  borderRadius:
                                                      BorderRadius.circular(8),
                                                  color: Theme.of(context)
                                                      .colorScheme
                                                      .primary
                                                      .withValues(alpha: 0.10),
                                                  border: Border.all(
                                                    color: Theme.of(context)
                                                        .colorScheme
                                                        .primary,
                                                    width: 3,
                                                  ),
                                                ),
                                              ),
                                            ),
                                          ),
                                      ],
                                    ),
                                  ),
                                // The overlay supplies its own Positioned; wrapping
                                // it in Positioned.fill would make it a non-Stack
                                // parent and crash at layout time.
                                if (widget.pageOverlay != null)
                                  widget.pageOverlay!,
                              ],
                            ),
                          ),
                        ),
                      ),
                    ),
                  ),
                if (!_overview && !isLegacyPage)
                  if (_selectionScreenBounds(editor) case final bounds?)
                    Positioned.fromRect(
                      rect: bounds,
                      child: GestureDetector(
                        behavior: HitTestBehavior.translucent,
                        onPanStart: _onSelectionDragStart,
                        onPanUpdate: _onSelectionDragUpdate,
                        onPanEnd: _onSelectionDragEnd,
                        onPanCancel: _onSelectionDragCancel,
                        child: Listener(
                          behavior: HitTestBehavior.opaque,
                          onPointerCancel: (_) =>
                              _selectionDragCancelled = true,
                        ),
                      ),
                    ),
                Positioned(
                  left: 100,
                  right: 24,
                  bottom: 20,
                  child: Align(
                    alignment: Alignment.bottomRight,
                    child: Material(
                      color: Theme.of(context).colorScheme.surface
                          .withValues(alpha: .96),
                      borderRadius: BorderRadius.circular(14),
                      child: Padding(
                        padding: const EdgeInsets.symmetric(
                          horizontal: 12,
                          vertical: 6,
                        ),
                        child: Column(
                          mainAxisSize: MainAxisSize.min,
                          crossAxisAlignment: CrossAxisAlignment.end,
                          children: [
                            Text(
                              _overview
                                  ? '整本总览 · 三指缩放 · 点页面返回'
                                  : '第 ${editor.pageNumber}/${editor.doc.pages.length} 页 · ${(_viewport.scale * 100).round()}%',
                              style: const TextStyle(fontSize: 12),
                            ),
                            if (!_overview && _edgePull.distance > 24)
                              Text(
                                _edgePull.distance >= 96
                                    ? '松开：切换或添加一张 A4'
                                    : '继续拉动：切换或添加 A4',
                                key: const ValueKey('page-swipe-hint'),
                                style: TextStyle(
                                  color: Theme.of(context).colorScheme.primary,
                                ),
                              ),
                            if (!_overview && isLegacyPage)
                              const Text(
                                '旧版长页：保留内容 · 停止手写 · 边缘拉动添加 A4',
                                style: TextStyle(fontSize: 11),
                              ),
                            if (!_overview &&
                                !isLegacyPage &&
                                _edgePull == Offset.zero)
                              const Text(
                                '双指：页内缩放 · 三指：整本总览 · 边缘拉动加页',
                                style: TextStyle(fontSize: 11),
                              ),
                            if (widget.onReadPageAnswers != null &&
                                layout != null &&
                                layout.blocks.isNotEmpty)
                              TextButton.icon(
                                key: const ValueKey('read-page-content'),
                                onPressed: _readPageAnswers,
                                icon: const Icon(Icons.subject, size: 16),
                                label: Text(
                                  layout.hasOverflow
                                      ? '有页外内容 · 阅读完整回答'
                                      : '阅读本页回答',
                                ),
                              ),
                          ],
                        ),
                      ),
                    ),
                  ),
                ),
              ],
            ),
          ),
        );
        return Stack(
          children: [
            Positioned.fill(child: canvas),
            if (widget.screenOverlay != null)
              Positioned(
                right: 24,
                bottom: 130,
                width: math.min(460, math.max(160, size.width - 120)),
                child: ConstrainedBox(
                  constraints: BoxConstraints(maxHeight: size.height * .45),
                  child: widget.screenOverlay!,
                ),
              ),
          ],
        );
      },
    );
  }
}

GridPosition _overviewCell(Offset point) => (
  x: (point.dx / (a4Width + 40)).floor(),
  y: (point.dy / (a4Height + 40)).floor(),
);
Rect _overviewRect(GridPosition p) => Rect.fromLTWH(
  p.x * (a4Width + 40),
  p.y * (a4Height + 40),
  a4Width,
  a4Height,
);

/// Overview is deliberately cheap: page cards, never hundreds of live math
/// widgets or an infinite paper grid. Only explicitly created sheets exist.
class _OverviewPainter extends CustomPainter {
  const _OverviewPainter({
    required this.grid,
    required this.active,
    required this.viewport,
    required this.tone,
    required this.hairline,
  });
  final PageGrid grid;
  final int active;
  final ViewportTransform viewport;
  final Color tone;
  final Color hairline;
  @override
  void paint(Canvas canvas, Size size) {
    final visible = Rect.fromPoints(
      viewport.toScene(Offset.zero),
      viewport.toScene(Offset(size.width, size.height)),
    );
    canvas.save();
    canvas.translate(viewport.offset.dx, viewport.offset.dy);
    canvas.scale(viewport.scale);
    final start = _overviewCell(visible.topLeft),
        end = _overviewCell(visible.bottomRight);
    for (final entry in grid.visible(start.x, start.y, end.x, end.y)) {
      final rect = _overviewRect(entry.key);
      if (!visible.overlaps(rect)) continue;
      final selected = entry.value == active;
      canvas.drawRect(rect, Paint()..color = tone);
      canvas.drawRect(
        rect,
        Paint()
          ..color = selected ? Palette.vermilion : hairline
          ..style = PaintingStyle.stroke
          ..strokeWidth = (selected ? 3 : 1) / viewport.scale,
      );
      final label = TextPainter(
        text: TextSpan(
          text: '${entry.value + 1}',
          style: TextStyle(color: hairline, fontSize: 28),
        ),
        textDirection: TextDirection.ltr,
      )..layout();
      label.paint(canvas, rect.topLeft + const Offset(24, 24));
      label.dispose();
    }
    canvas.restore();
  }

  @override
  bool shouldRepaint(_OverviewPainter old) =>
      old.grid != grid ||
      old.active != active ||
      old.viewport != viewport ||
      old.hairline != hairline ||
      old.tone != tone;
}

/// Surround of the canvas: one flat colour slightly darker than the paper.
class _DeskPainter extends CustomPainter {
  _DeskPainter({required this.tone});

  final Color tone;

  @override
  void paint(Canvas canvas, Size size) {
    final luminance = tone.computeLuminance();
    final desk = luminance < 0.35
        ? Color.lerp(tone, const Color(0xFF000000), 0.35)!
        : Color.lerp(tone, const Color(0xFF8A7F6B), 0.16)!;
    canvas.drawRect(Offset.zero & size, Paint()..color = desk);
  }

  @override
  bool shouldRepaint(_DeskPainter old) => old.tone != tone;
}
