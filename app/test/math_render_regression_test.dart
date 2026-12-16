import 'package:flutter/material.dart';
import 'package:flutter_math_fork/flutter_math.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/features/editor/math_block_view.dart';

void main() {
  testWidgets('unchanged formula retains parsed Math across parent rebuilds', (
    tester,
  ) async {
    Widget app(String latex, {Color color = Colors.black}) => MaterialApp(
      home: SizedBox(
        width: 200,
        child: MathRender(latex: latex, color: color),
      ),
    );
    await tester.pumpWidget(app(r'x^2+1'));
    final first = tester.widget<Math>(find.byType(Math));
    await tester.pumpWidget(app(r'x^2+1'));
    expect(identical(first, tester.widget<Math>(find.byType(Math))), isTrue);
    await tester.pumpWidget(app(r'x^2+2'));
    expect(identical(first, tester.widget<Math>(find.byType(Math))), isFalse);
    final second = tester.widget<Math>(find.byType(Math));
    await tester.pumpWidget(app(r'x^2+2', color: Colors.blue));
    expect(identical(second, tester.widget<Math>(find.byType(Math))), isFalse);
    expect(tester.takeException(), isNull);
  });

  testWidgets('long display formula is constrained and scrollable', (
    tester,
  ) async {
    await tester.pumpWidget(
      MaterialApp(
        home: Center(
          child: SizedBox(
            width: 150,
            child: MathRender(latex: List.filled(20, 'a+b+c').join('+')),
          ),
        ),
      ),
    );
    expect(tester.takeException(), isNull);
    final scroll = find.descendant(
      of: find.byType(MathRender),
      matching: find.byType(Scrollable),
    );
    expect(scroll, findsOneWidget);
    final position = tester.state<ScrollableState>(scroll).position;
    expect(position.maxScrollExtent, greaterThan(0));
    await tester.drag(scroll, const Offset(-100, 0));
    await tester.pumpAndSettle();
    expect(position.pixels, greaterThan(0));
    expect(tester.takeException(), isNull);
  });

  testWidgets('long inline formula and invalid formula do not overflow', (
    tester,
  ) async {
    await tester.pumpWidget(
      MaterialApp(
        home: Center(
          child: SizedBox(
            width: 150,
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                RichNoteText(
                  markdown:
                      'before \$${List.filled(20, 'a+b').join('+')}\$ after',
                ),
                const MathRender(latex: r'\notacommand{'),
              ],
            ),
          ),
        ),
      ),
    );
    expect(tester.takeException(), isNull);
    expect(find.byType(MathRender), findsNWidgets(2));
  });
}
