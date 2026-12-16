import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/features/editor/stylus_ring_menu.dart';

void main() {
  test('root direction enters the matching child page', () {
    final session = StylusRingSession(anchor: const Offset(200, 200));

    session.update(const Offset(200, 120), itemCount: 3);

    expect(session.page, StylusRingPage.tools);
    expect(session.status, StylusRingStatus.submenu);
    expect(session.hoveredIndex, isNotNull);
  });

  test('returning to root releases the old pointer for a new selection', () {
    final session = StylusRingSession(anchor: const Offset(200, 200));
    session.claim(7);
    session.update(const Offset(200, 120), itemCount: 3);

    session.resetToRoot();
    session.claim(8);
    session.update(const Offset(280, 200), itemCount: 3);

    expect(session.page, StylusRingPage.colors);
    expect(session.ownerPointer, 8);
  });

  test('center dead zone clears hover without selecting a child', () {
    final session = StylusRingSession(anchor: const Offset(200, 200));
    session.update(const Offset(200, 120), itemCount: 3);

    session.update(const Offset(205, 204), itemCount: 3);

    expect(session.hoveredIndex, isNull);
    expect(session.inCenter(const Offset(205, 204)), isTrue);
  });
}
