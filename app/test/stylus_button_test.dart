import 'package:flutter/gestures.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/ink/input/stylus_button.dart';

void main() {
  test('detects primary and secondary barrel buttons', () {
    expect(StylusButton.isBarrelPressed(kPrimaryStylusButton), isTrue);
    expect(StylusButton.isBarrelPressed(kSecondaryStylusButton), isTrue);
    expect(
      StylusButton.isBarrelPressed(
        kPrimaryStylusButton | kSecondaryStylusButton,
      ),
      isTrue,
    );
  });

  test('tip-only contact and touch buttons are not barrel presses', () {
    expect(StylusButton.isBarrelPressed(0), isFalse);
    expect(StylusButton.isBarrelPressed(kTouchContact), isFalse);
  });
}
