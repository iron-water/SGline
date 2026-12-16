import 'package:flutter/gestures.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/ink/input/stylus_button_gesture.dart';

void main() {
  final start = DateTime(2026, 1, 1, 12);

  test('opens on two nearby barrel-button presses', () {
    final controller = StylusButtonGestureController();
    final first = controller.update(
      pointer: 1,
      stylus: true,
      buttons: kPrimaryStylusButton,
      position: const Offset(300, 400),
      now: start,
    );
    controller.update(
      pointer: 1,
      stylus: true,
      buttons: 0,
      position: const Offset(300, 400),
      now: start.add(const Duration(milliseconds: 40)),
    );
    final second = controller.update(
      pointer: 1,
      stylus: true,
      buttons: kPrimaryStylusButton,
      position: const Offset(312, 406),
      now: start.add(const Duration(milliseconds: 160)),
    );

    expect(first, isNull);
    expect(second, StylusButtonAction.doubleTap);
  });

  test('does not double tap when outside time or distance thresholds', () {
    final controller = StylusButtonGestureController();
    controller.update(
      pointer: 1,
      stylus: true,
      buttons: kSecondaryStylusButton,
      position: Offset.zero,
      now: start,
    );
    controller.update(
      pointer: 1,
      stylus: true,
      buttons: 0,
      position: Offset.zero,
      now: start,
    );
    expect(
      controller.update(
        pointer: 1,
        stylus: true,
        buttons: kSecondaryStylusButton,
        position: const Offset(100, 0),
        now: start.add(const Duration(milliseconds: 100)),
      ),
      isNull,
    );
    controller.update(
      pointer: 1,
      stylus: true,
      buttons: 0,
      position: const Offset(100, 0),
      now: start,
    );
    expect(
      controller.update(
        pointer: 1,
        stylus: true,
        buttons: kSecondaryStylusButton,
        position: const Offset(100, 0),
        now: start.add(const Duration(seconds: 1)),
      ),
      isNull,
    );
  });

  test(
    'recognizes a double tap when the pointer id changes between sources',
    () {
      final controller = StylusButtonGestureController();
      controller.update(
        pointer: 7,
        stylus: true,
        buttons: kPrimaryStylusButton,
        position: const Offset(40, 50),
        now: start,
      );
      controller.update(
        pointer: 7,
        stylus: true,
        buttons: 0,
        position: const Offset(40, 50),
        now: start.add(const Duration(milliseconds: 30)),
      );

      expect(
        controller.update(
          pointer: 0,
          stylus: true,
          buttons: kPrimaryStylusButton,
          position: const Offset(44, 52),
          now: start.add(const Duration(milliseconds: 160)),
        ),
        StylusButtonAction.doubleTap,
      );
    },
  );

  test('ignores non-stylus button events', () {
    final controller = StylusButtonGestureController();
    expect(
      controller.update(
        pointer: 2,
        stylus: false,
        buttons: kPrimaryStylusButton,
        position: Offset.zero,
        now: start,
      ),
      isNull,
    );
  });
}
