import 'package:flutter/widgets.dart';

/// Lets a control on the paper take a pointer away from the ink canvas.
///
/// The canvas listens to raw pointers for its whole area, so without this a
/// pen tap on a button inside an answer would also leave a dot, and dragging
/// a slider would draw a line. Child listeners receive a pointer-down before
/// their ancestors, so a control marks the pointer here first and the canvas
/// ignores the rest of that sequence.
class InkPointerClaims {
  InkPointerClaims._();

  static final _claimed = <int>{};

  static void claim(int pointer) => _claimed.add(pointer);

  /// True (once) if a control claimed [pointer].
  static bool take(int pointer) => _claimed.remove(pointer);

  static void release(int pointer) => _claimed.remove(pointer);
}

/// Wraps an interactive control so pen and finger operate it instead of
/// writing on the page underneath.
class ClaimsInkPointers extends StatelessWidget {
  const ClaimsInkPointers({super.key, required this.child});

  final Widget child;

  @override
  Widget build(BuildContext context) => Listener(
    // Claims its whole area, even gaps between a control's hit-testable parts.
    behavior: HitTestBehavior.translucent,
    onPointerDown: (event) => InkPointerClaims.claim(event.pointer),
    onPointerUp: (event) => InkPointerClaims.release(event.pointer),
    onPointerCancel: (event) => InkPointerClaims.release(event.pointer),
    child: child,
  );
}
