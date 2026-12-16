/// Pen/touch arbitration rules. Pure and unit-testable so palm behavior can be
/// tuned without a device.
class PalmFilter {
  PalmFilter({
    this.penOnly = true,
    this.touchGrace = const Duration(milliseconds: 250),
    this.touchGraceDistance = 40,
    this.penMemory = const Duration(seconds: 2),
    this.maxPalmRadius = 24,
  });

  /// When true, only stylus input draws (finger pans and zooms instead).
  bool penOnly;

  /// A touch this soon after (and near) a pen sample is a palm.
  final Duration touchGrace;
  final double touchGraceDistance;

  /// After the last pen contact, touches are ignored for this long.
  final Duration penMemory;

  /// A touch contact whose major radius exceeds this is a palm.
  final double maxPalmRadius;

  DateTime? _lastPenAt;
  double _lastPenX = 0;
  double _lastPenY = 0;
  bool _penDown = false;

  bool get penIsDown => _penDown;

  /// Called for every pen sample (down/move/up).
  void notePen({
    required DateTime at,
    required double x,
    required double y,
    required bool down,
  }) {
    _lastPenAt = at;
    _lastPenX = x;
    _lastPenY = y;
    _penDown = down;
  }

  /// Whether a touch event may draw.
  bool allowsTouch({
    required DateTime at,
    required double x,
    required double y,
    double radiusMajor = 0,
    double radiusMinor = 0,
  }) {
    if (penOnly) return false;
    if (_penDown) return false;
    if (radiusMajor > maxPalmRadius || radiusMinor > maxPalmRadius) {
      return false;
    }
    final last = _lastPenAt;
    if (last == null) return true;
    final delta = at.difference(last);
    if (delta < Duration.zero) return true;
    if (delta < touchGrace) {
      final dx = x - _lastPenX;
      final dy = y - _lastPenY;
      if (dx * dx + dy * dy <= touchGraceDistance * touchGraceDistance) {
        return false;
      }
    }
    if (delta < penMemory) return false;
    return true;
  }

  /// One-finger touch is used for panning when the pen is the drawing tool.
  bool get touchPans => penOnly || _penDown;

  void reset() {
    _lastPenAt = null;
    _penDown = false;
  }
}
