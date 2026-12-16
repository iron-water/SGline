import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/features/editor/streaming_answer_body.dart';
import 'package:sgline/features/editor/math_block_view.dart';

void main() {
  testWidgets('completed chunks retain widget identity while tail updates', (
    tester,
  ) async {
    Widget app(String text) => MaterialApp(
      home: Scaffold(body: StreamingAnswerBody(text: text)),
    );
    await tester.pumpWidget(app('First paragraph\n\n\$\$x=1\$\$\n\nTail'));
    final first = tester
        .widgetList<RichNoteText>(find.byType(RichNoteText))
        .first;
    final math = tester.widget<MathRender>(find.byType(MathRender));
    await tester.pumpWidget(
      app('First paragraph\n\n\$\$x=1\$\$\n\nTail grows'),
    );
    expect(
      identical(
        tester.widgetList<RichNoteText>(find.byType(RichNoteText)).first,
        first,
      ),
      isTrue,
    );
    expect(
      identical(tester.widget<MathRender>(find.byType(MathRender)), math),
      isTrue,
    );
    await tester.pumpWidget(app('Replacement'));
    expect(find.byType(MathRender), findsNothing);
    expect(tester.takeException(), isNull);
  });
}
