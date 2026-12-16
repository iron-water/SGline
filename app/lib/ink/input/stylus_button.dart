import 'package:flutter/gestures.dart';

/// Hardware stylus button semantics used by the ink input layer.
///
/// Android maps a stylus barrel button to Flutter's stylus button bits. S Pen
/// models normally use the primary stylus button, but accepting the secondary
/// bit also covers devices and system remappings with two barrel buttons.
abstract final class StylusButton {
  const StylusButton._();

  static bool isBarrelPressed(int buttons) {
    return buttons & kPrimaryStylusButton != 0 ||
        buttons & kSecondaryStylusButton != 0;
  }
}
