import 'dart:ui';

import 'stylus_button.dart';

enum StylusButtonAction { doubleTap }

/// Detects barrel-button press edges without coupling them to the canvas.
///
/// A Samsung S Pen can report its side button while hovering. The first press
/// is kept as a candidate and the second press opens the ring when it arrives
/// within the double-tap window and close to the first pen position.
class StylusButtonGestureController {
  StylusButtonGestureController({
    this.doubleTapWindow = const Duration(milliseconds: 320),
    this.doubleTapDistance = 48,
  });

  final Duration doubleTapWindow;
  final double doubleTapDistance;

  final Map<int, _PointerState> _pointers = {};
  _Press? _lastPress;
  _Press? _lastEdge;

  static const _duplicateWindow = Duration(milliseconds: 48);
  static const _duplicateDistance = 10.0;

  StylusButtonAction? update({
    required int pointer,
    required bool stylus,
    required int buttons,
    required Offset position,
    DateTime? now,
  }) {
    if (!stylus) return null;
    final time = now ?? DateTime.now();
    final state = _pointers.putIfAbsent(pointer, _PointerState.new);
    final pressed = StylusButton.isBarrelPressed(buttons);
    if (!pressed) {
      state.pressed = false;
      return null;
    }
    if (state.pressed) return null;
    state.pressed = true;

    final duplicate =
        _lastEdge != null &&
        time.difference(_lastEdge!.time).abs() <= _duplicateWindow &&
        (position - _lastEdge!.position).distance <= _duplicateDistance;
    if (duplicate) return null;
    _lastEdge = _Press(time, position);

    final last = _lastPress;
    final closeEnough =
        last != null &&
        time.difference(last.time) <= doubleTapWindow &&
        (position - last.position).distance <= doubleTapDistance;
    if (closeEnough) {
      _lastPress = null;
      return StylusButtonAction.doubleTap;
    }
    _lastPress = _Press(time, position);
    return null;
  }

  void clear(int pointer) => _pointers.remove(pointer);

  void reset() {
    _pointers.clear();
    _lastPress = null;
    _lastEdge = null;
  }
}

class _PointerState {
  bool pressed = false;
}

class _Press {
  const _Press(this.time, this.position);

  final DateTime time;
  final Offset position;
}
