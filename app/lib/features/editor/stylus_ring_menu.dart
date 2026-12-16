import 'dart:math' as math;

import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';

import '../../ink/input/editor_tool.dart';
import '../../ink/input/stylus_button_bridge.dart';
import '../../ui/components/ink_icons.dart';

enum StylusRingPage { root, tools, colors, widths }

enum StylusRingStatus { closed, root, submenu }

/// Pure hit testing for the radial menu. The menu keeps the pointer in one
/// coordinate system: the canvas-local overlay, not the activity window.
class StylusRingSession {
  StylusRingSession({
    required this.anchor,
    this.deadZone = 48,
    this.maxRadius = 154,
  });

  final Offset anchor;
  final double deadZone;
  final double maxRadius;
  StylusRingPage page = StylusRingPage.root;
  StylusRingStatus status = StylusRingStatus.root;
  int? ownerPointer;
  int? hoveredIndex;
  double rootAngle = -math.pi / 2;

  bool owns(int pointer) => ownerPointer == null || ownerPointer == pointer;

  void claim(int pointer) => ownerPointer ??= pointer;

  void update(Offset position, {required int itemCount}) {
    final delta = position - anchor;
    final distance = delta.distance;
    if (distance < deadZone) {
      hoveredIndex = null;
      return;
    }
    if (distance > maxRadius) {
      hoveredIndex = null;
      return;
    }
    final angle = math.atan2(delta.dy, delta.dx);
    if (page == StylusRingPage.root) {
      final root = _nearest(angle, _rootAngles);
      rootAngle = _rootAngles[root];
      page = switch (root) {
        0 => StylusRingPage.tools,
        1 => StylusRingPage.colors,
        _ => StylusRingPage.widths,
      };
      status = StylusRingStatus.submenu;
    }
    hoveredIndex = _nearest(angle, _childAngles(itemCount, rootAngle));
  }

  bool inCenter(Offset position) => (position - anchor).distance < deadZone;

  void resetToRoot() {
    page = StylusRingPage.root;
    status = StylusRingStatus.root;
    hoveredIndex = null;
    ownerPointer = null;
    rootAngle = -math.pi / 2;
  }

  static const _rootAngles = <double>[
    -math.pi / 2,
    math.pi / 6,
    math.pi * 5 / 6,
  ];

  static int _nearest(double angle, List<double> angles) {
    var nearest = 0;
    var best = double.infinity;
    for (var i = 0; i < angles.length; i++) {
      var difference = (angle - angles[i]).abs();
      if (difference > math.pi) difference = math.pi * 2 - difference;
      if (difference < best) {
        best = difference;
        nearest = i;
      }
    }
    return nearest;
  }

  static List<double> _childAngles(int count, double center) {
    if (count == 1) return [center];
    const spread = math.pi * 0.82;
    final start = center - spread / 2;
    return [for (var i = 0; i < count; i++) start + spread * i / (count - 1)];
  }
}

/// Samsung-inspired frosted mother disc with Kando-style marking selection.
///
/// The root page answers "what do I want to change?". Moving out of its dead
/// zone opens one of the three child pages; keeping the pen down updates only
/// the highlighted wedge and releasing commits the highlighted value.
class StylusRingMenu extends StatefulWidget {
  const StylusRingMenu({
    super.key,
    required this.center,
    required this.tool,
    required this.onTool,
    required this.onColor,
    required this.onWidth,
    required this.onClose,
  });

  final Offset center;
  final ToolState tool;
  final ValueChanged<EditorTool> onTool;
  final ValueChanged<String> onColor;
  final ValueChanged<double> onWidth;
  final VoidCallback onClose;

  @override
  StylusRingMenuState createState() => StylusRingMenuState();
}

class StylusRingMenuState extends State<StylusRingMenu>
    with TickerProviderStateMixin {
  static const _diameter = 316.0;
  static const _radius = _diameter / 2;

  late final AnimationController _intro = AnimationController(
    vsync: this,
    duration: const Duration(milliseconds: 180),
  )..forward();
  late final AnimationController _pageTransition = AnimationController(
    vsync: this,
    duration: const Duration(milliseconds: 190),
  );

  StylusRingSession? _session;
  Offset _menuCenter = Offset.zero;
  bool _closing = false;
  bool _ignoreOpeningRelease = true;

  StylusRingSession get session => _session!;

  @override
  void initState() {
    super.initState();
    _session = StylusRingSession(anchor: widget.center);
  }

  @override
  void didUpdateWidget(covariant StylusRingMenu oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.center != widget.center && _session?.ownerPointer == null) {
      _session = StylusRingSession(anchor: widget.center);
    }
  }

  @override
  void dispose() {
    _intro.dispose();
    _pageTransition.dispose();
    super.dispose();
  }

  List<Object> get _values => switch (session.page) {
    StylusRingPage.tools => <Object>[
      EditorTool.pen,
      EditorTool.highlighter,
      EditorTool.eraser,
    ],
    StylusRingPage.colors => <Object>[...ToolState.palette],
    StylusRingPage.widths => <Object>[...ToolState.widths],
    StylusRingPage.root => const <Object>[],
  };

  void _claimAndMove(PointerEvent event) {
    if (_closing || !_isStylus(event.kind)) return;
    session.claim(event.pointer);
    if (!session.owns(event.pointer)) return;
    final before = session.page;
    session.update(event.localPosition, itemCount: _values.length);
    if (before != session.page) _pageTransition.forward(from: 0);
    setState(() {});
  }

  void _onDown(PointerDownEvent event) => _claimAndMove(event);

  void _onMove(PointerMoveEvent event) {
    if (!_isStylus(event.kind) || !session.owns(event.pointer)) {
      return;
    }
    _claimAndMove(event);
  }

  void _onHover(PointerHoverEvent event) {
    if (_closing || !_isStylus(event.kind) || session.ownerPointer != null) {
      return;
    }
    final before = session.page;
    session.update(event.localPosition, itemCount: _values.length);
    if (before != session.page) _pageTransition.forward(from: 0);
    setState(() {});
  }

  void _onUp(PointerUpEvent event) {
    if (_closing || !_isStylus(event.kind) || !session.owns(event.pointer)) {
      return;
    }
    _finishAt(event.localPosition);
  }

  /// Native S Pen button edges continue to arrive after the overlay opens.
  /// The release paired with the second tap only arms the menu; later release
  /// edges commit the currently highlighted item for a hover-only device path.
  void handleNativeButton(OffsetEvent event) {
    if (_closing) return;
    if (event.type == 'press') {
      final before = session.page;
      session.update(event.position, itemCount: _values.length);
      if (before != session.page) _pageTransition.forward(from: 0);
      setState(() {});
      return;
    }
    if (event.type == 'release') {
      if (_ignoreOpeningRelease) {
        _ignoreOpeningRelease = false;
        return;
      }
      _finishAt(event.position);
    }
  }

  void _finishAt(Offset position) {
    final atCenter = session.inCenter(position);
    final index = session.hoveredIndex;
    final values = _values;
    if (atCenter) {
      if (session.page == StylusRingPage.root) {
        _close();
      } else {
        session.resetToRoot();
        _pageTransition.reverse(from: _pageTransition.value);
        setState(() {});
      }
      return;
    }
    if (index != null && index < values.length) {
      _commit(values[index]);
    } else {
      _close();
    }
  }

  void _onCancel(PointerCancelEvent event) {
    if (session.owns(event.pointer)) _close();
  }

  void _commit(Object value) {
    switch (session.page) {
      case StylusRingPage.tools:
        widget.onTool(value as EditorTool);
      case StylusRingPage.colors:
        widget.onColor(value as String);
      case StylusRingPage.widths:
        widget.onWidth(value as double);
      case StylusRingPage.root:
        break;
    }
    _close();
  }

  void _close() {
    if (_closing) return;
    _closing = true;
    _intro.reverse().whenComplete(() {
      if (mounted) widget.onClose();
    });
  }

  bool _isStylus(PointerDeviceKind kind) =>
      kind == PointerDeviceKind.stylus ||
      kind == PointerDeviceKind.invertedStylus;

  @override
  Widget build(BuildContext context) {
    return LayoutBuilder(
      builder: (context, constraints) {
        final width = constraints.maxWidth;
        final height = constraints.maxHeight;
        final minX = math.min(_radius + 16, width / 2);
        final maxX = math.max(minX, width - _radius - 16);
        final minY = math.min(_radius + 16, height / 2);
        final maxY = math.max(minY, height - _radius - 16);
        _menuCenter = Offset(
          widget.center.dx.clamp(minX, maxX),
          widget.center.dy.clamp(minY, maxY),
        );
        if (_session!.anchor != _menuCenter && _session!.ownerPointer == null) {
          _session = StylusRingSession(anchor: _menuCenter);
        }
        return Stack(
          fit: StackFit.expand,
          children: [
            Listener(
              behavior: HitTestBehavior.opaque,
              onPointerDown: _onDown,
              onPointerMove: _onMove,
              onPointerHover: _onHover,
              onPointerUp: _onUp,
              onPointerCancel: _onCancel,
              child: const SizedBox.expand(),
            ),
            Positioned.fill(
              child: IgnorePointer(
                child: AnimatedBuilder(
                  animation: Listenable.merge([_intro, _pageTransition]),
                  builder: (context, _) {
                    return Opacity(
                      opacity: _intro.value.clamp(0.0, 1.0),
                      child: CustomPaint(
                        painter: _RingPainter(
                          center: _menuCenter,
                          page: session.page,
                          rootAngle: session.rootAngle,
                          hoveredIndex: session.hoveredIndex,
                          itemCount: _values.length,
                          progress: Curves.easeOutCubic.transform(
                            _pageTransition.value,
                          ),
                          scheme: Theme.of(context).colorScheme,
                        ),
                        child: _RingLabels(
                          center: _menuCenter,
                          page: session.page,
                          rootAngle: session.rootAngle,
                          hoveredIndex: session.hoveredIndex,
                          values: _values,
                          tool: widget.tool,
                          progress: Curves.easeOutCubic.transform(
                            _pageTransition.value,
                          ),
                        ),
                      ),
                    );
                  },
                ),
              ),
            ),
          ],
        );
      },
    );
  }
}

class _RingLabels extends StatelessWidget {
  const _RingLabels({
    required this.center,
    required this.page,
    required this.rootAngle,
    required this.hoveredIndex,
    required this.values,
    required this.tool,
    required this.progress,
  });

  final Offset center;
  final StylusRingPage page;
  final double rootAngle;
  final int? hoveredIndex;
  final List<Object> values;
  final ToolState tool;
  final double progress;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final children = <Widget>[
      Positioned(
        left: center.dx - (page == StylusRingPage.root ? 30 : 38),
        top: center.dy - (page == StylusRingPage.root ? 30 : 38),
        width: page == StylusRingPage.root ? 60 : 76,
        height: page == StylusRingPage.root ? 60 : 76,
        child: _CenterChip(page: page, tool: tool),
      ),
    ];
    if (page == StylusRingPage.root) {
      const roots = [
        (angle: -math.pi / 2, icon: InkIcons.pen, label: 'Pen'),
        (angle: math.pi / 6, icon: Icons.palette_outlined, label: 'Color'),
        (
          angle: math.pi * 5 / 6,
          icon: Icons.line_weight_rounded,
          label: 'Width',
        ),
      ];
      for (var i = 0; i < roots.length; i++) {
        final item = roots[i];
        final point =
            center + Offset(math.cos(item.angle), math.sin(item.angle)) * 62;
        children.add(
          _Node(
            center: point,
            selected: false,
            color: scheme.primary,
            icon: item.icon,
          ),
        );
      }
    } else {
      final angles = StylusRingSession._childAngles(values.length, rootAngle);
      final orbit = 62 + 50 * progress;
      for (var i = 0; i < values.length; i++) {
        final point =
            center + Offset(math.cos(angles[i]), math.sin(angles[i])) * orbit;
        final value = values[i];
        children.add(
          _Node(
            center: point,
            selected: hoveredIndex == i,
            color: _nodeColor(value, page, tool, scheme),
            icon: page == StylusRingPage.tools
                ? _toolIcon(value as EditorTool)
                : null,
            swatch: page == StylusRingPage.colors
                ? _parseColor(value as String)
                : null,
            width: page == StylusRingPage.widths ? value as double : null,
          ),
        );
      }
    }
    return Stack(children: children);
  }
}

class _Node extends StatelessWidget {
  const _Node({
    required this.center,
    required this.selected,
    required this.color,
    this.icon,
    this.swatch,
    this.width,
  });

  final Offset center;
  final bool selected;
  final Color color;
  final IconData? icon;
  final Color? swatch;
  final double? width;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Positioned(
      left: center.dx - 31,
      top: center.dy - 31,
      width: 62,
      height: 62,
      child: AnimatedContainer(
        duration: const Duration(milliseconds: 120),
        curve: Curves.easeOutCubic,
        decoration: BoxDecoration(
          color: selected
              ? scheme.primaryContainer
              : scheme.surfaceContainerHighest,
          shape: BoxShape.circle,
          border: Border.all(
            color: selected ? scheme.primary : scheme.outlineVariant,
            width: selected ? 2 : 1,
          ),
          boxShadow: selected
              ? [
                  BoxShadow(
                    color: scheme.primary.withValues(alpha: 0.24),
                    blurRadius: 12,
                  ),
                ]
              : null,
        ),
        child: Center(
          child: swatch != null
              ? DecoratedBox(
                  decoration: BoxDecoration(
                    color: swatch,
                    shape: BoxShape.circle,
                  ),
                  child: const SizedBox(width: 28, height: 28),
                )
              : width != null
              ? DecoratedBox(
                  decoration: BoxDecoration(
                    color: color,
                    shape: BoxShape.circle,
                  ),
                  child: SizedBox(
                    width: width!.clamp(6, 24),
                    height: width!.clamp(6, 24),
                  ),
                )
              : Icon(icon, size: 25, color: color),
        ),
      ),
    );
  }
}

class _CenterChip extends StatelessWidget {
  const _CenterChip({required this.page, required this.tool});

  final StylusRingPage page;
  final ToolState tool;

  @override
  Widget build(BuildContext context) {
    final color = _activeColor(tool);
    return DecoratedBox(
      decoration: BoxDecoration(
        color: color.withValues(alpha: 0.13),
        shape: BoxShape.circle,
        border: Border.all(color: color.withValues(alpha: 0.85), width: 2),
      ),
      child: Center(
        child: page == StylusRingPage.root
            ? Icon(_toolIcon(tool.tool), size: 27, color: color)
            : Text(
                switch (page) {
                  StylusRingPage.tools => 'TOOLS',
                  StylusRingPage.colors => 'COLOR',
                  StylusRingPage.widths => 'WIDTH',
                  StylusRingPage.root => '',
                },
                style: TextStyle(
                  color: color,
                  fontSize: 9,
                  fontWeight: FontWeight.w700,
                  letterSpacing: 0.8,
                ),
              ),
      ),
    );
  }
}

class _RingPainter extends CustomPainter {
  const _RingPainter({
    required this.center,
    required this.page,
    required this.rootAngle,
    required this.hoveredIndex,
    required this.itemCount,
    required this.progress,
    required this.scheme,
  });

  final Offset center;
  final StylusRingPage page;
  final double rootAngle;
  final int? hoveredIndex;
  final int itemCount;
  final double progress;
  final ColorScheme scheme;

  @override
  void paint(Canvas canvas, Size size) {
    final radius = 88.0 + 54.0 * progress;
    final surface = Paint()
      ..color = const Color(0xE8171921)
      ..maskFilter = MaskFilter.blur(BlurStyle.normal, 9 + 4 * progress);
    canvas.drawCircle(center + const Offset(0, 5), radius, surface);
    final fill = Paint()..color = const Color(0xF2171921);
    canvas.drawCircle(center, radius, fill);
    final outline = Paint()
      ..style = PaintingStyle.stroke
      ..strokeWidth = 1
      ..color = scheme.outlineVariant.withValues(alpha: 0.9);
    canvas.drawCircle(center, radius, outline);

    if (page == StylusRingPage.root) {
      _drawRootWedges(canvas);
    } else {
      _drawSubmenuWedge(canvas);
    }
    canvas.drawCircle(
      center,
      48,
      Paint()..color = scheme.surface.withValues(alpha: 0.96),
    );
    canvas.drawCircle(center, 48, outline);
  }

  void _drawRootWedges(Canvas canvas) {
    final angles = StylusRingSession._rootAngles;
    for (var i = 0; i < angles.length; i++) {
      final path = Path()
        ..moveTo(center.dx, center.dy)
        ..arcTo(
          Rect.fromCircle(center: center, radius: 78),
          angles[i] - 0.42,
          0.84,
          false,
        )
        ..close();
      canvas.drawPath(
        path,
        Paint()..color = scheme.primary.withValues(alpha: 0.035),
      );
    }
  }

  void _drawSubmenuWedge(Canvas canvas) {
    final index = hoveredIndex;
    if (index == null || itemCount == 0) return;
    final angles = StylusRingSession._childAngles(itemCount, rootAngle);
    final angle = angles[index];
    final start = angle - (itemCount == 1 ? 0.4 : 0.26);
    final sweep = itemCount == 1 ? 0.8 : 0.52;
    final path = Path()
      ..moveTo(center.dx, center.dy)
      ..arcTo(Rect.fromCircle(center: center, radius: 136), start, sweep, false)
      ..close();
    canvas.drawPath(
      path,
      Paint()..color = scheme.primary.withValues(alpha: 0.14),
    );
    canvas.drawLine(
      center,
      center + Offset(math.cos(angle), math.sin(angle)) * 128,
      Paint()
        ..color = scheme.primary.withValues(alpha: 0.4)
        ..strokeWidth = 2,
    );
  }

  @override
  bool shouldRepaint(_RingPainter oldDelegate) =>
      oldDelegate.page != page ||
      oldDelegate.rootAngle != rootAngle ||
      oldDelegate.hoveredIndex != hoveredIndex ||
      oldDelegate.progress != progress;
}

String _activeColorString(ToolState tool) =>
    tool.tool == EditorTool.highlighter ? tool.highlighterColor : tool.color;

Color _activeColor(ToolState tool) => _parseColor(_activeColorString(tool));

Color _nodeColor(
  Object value,
  StylusRingPage page,
  ToolState tool,
  ColorScheme scheme,
) {
  if (page == StylusRingPage.colors) return _parseColor(value as String);
  if (page == StylusRingPage.widths) return _activeColor(tool);
  return _toolColor(value as EditorTool, scheme);
}

Color _toolColor(EditorTool tool, ColorScheme scheme) => switch (tool) {
  EditorTool.eraser => scheme.onSurfaceVariant,
  EditorTool.highlighter => scheme.tertiary,
  _ => scheme.primary,
};

IconData _toolIcon(EditorTool tool) => switch (tool) {
  EditorTool.pen => InkIcons.pen,
  EditorTool.highlighter => InkIcons.highlighter,
  EditorTool.eraser => InkIcons.eraser,
  _ => InkIcons.pen,
};

Color _parseColor(String hex) {
  final value = int.tryParse(hex.replaceFirst('#', ''), radix: 16) ?? 0x1B1A17;
  return Color(0xFF000000 | value);
}
