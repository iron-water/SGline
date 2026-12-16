import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/features/editor/math_block_view.dart';
import 'package:sgline/features/editor/note_markdown.dart';
import 'package:sgline/features/editor/streaming_answer_body.dart';

Widget app(Widget child) => MaterialApp(
  home: Scaffold(body: SizedBox(width: 500, child: child)),
);

/// All visible text, including inside RichText spans.
String visibleText(WidgetTester tester) => tester
    .widgetList<RichText>(find.byType(RichText))
    .map((r) => r.text.toPlainText())
    .join('\n');

void main() {
  testWidgets('renders GitHub Markdown with inline and display math', (
    tester,
  ) async {
    await tester.pumpWidget(
      app(
        const NoteMarkdown(
          source: '''
## 子群判别

**非空**、*封闭*、~~交换~~，以及 `H ≤ G`，且 \$a^{-1}\\in H\$。

1. 第一步
2. 第二步 \\(x_1\\)

- [x] 已证
- [ ] 待证

> 引理：\$\$|G| = [G:H]\\,|H|\$\$

| a | b |
|:-:|--:|
| 1 | 2 |

```py
print(1)
```
''',
        ),
      ),
    );
    expect(tester.takeException(), isNull);
    final text = visibleText(tester);
    for (final s in ['子群判别', '非空', '封闭', '交换', 'H ≤ G', '1.', '2.', '☑', '☐', '引理']) {
      expect(text, contains(s));
    }
    expect(find.text('print(1)'), findsOneWidget);
    expect(find.byType(Table), findsOneWidget);
    // a^{-1}\in H, x_1, the display formula.
    expect(find.byType(MathRender), findsNWidgets(3));
    expect(text, isNot(contains('**')));
    expect(text, isNot(contains('##')));
  });

  testWidgets('single newlines stay line breaks; HTML is only text', (
    tester,
  ) async {
    await tester.pumpWidget(
      app(const NoteMarkdown(source: '第一行\n第二行 <b onclick="x">hi</b>')),
    );
    final text = visibleText(tester);
    expect(text, contains('第一行\n第二行'));
    expect(text, contains('<b onclick="x">'));
  });

  testWidgets('escaped dollars are literal; unclosed \$ while streaming is muted source', (
    tester,
  ) async {
    await tester.pumpWidget(app(const NoteMarkdown(source: r'costs \$5 and \$6')));
    expect(find.byType(MathRender), findsNothing);
    expect(visibleText(tester), contains(r'costs $5 and $6'));

    await tester.pumpWidget(
      app(const NoteMarkdown(source: r'已知 $x$，求 $\frac{1', streaming: true)),
    );
    expect(tester.takeException(), isNull);
    expect(find.byType(MathRender), findsOneWidget);
    expect(visibleText(tester), contains(r'$\frac{1'));
  });

  testWidgets('streaming body keeps finished blocks and hides partial ones', (
    tester,
  ) async {
    Widget body(String text, {bool done = false}) =>
        app(StreamingAnswerBody(text: text, done: done));
    await tester.pumpWidget(body('# 解\n\n\$\$x^2\$\$\n\n```sgline-compute\nreturn [1'));
    expect(find.text('正在生成计算…'), findsOneWidget);
    expect(find.textContaining('return [1'), findsNothing);
    final math = tester.widget<MathRender>(find.byType(MathRender));

    await tester.pumpWidget(
      body('# 解\n\n\$\$x^2\$\$\n\n```sgline-compute\nreturn [1, 2];\n```\n\n结论 \$y'),
    );
    expect(identical(tester.widget<MathRender>(find.byType(MathRender)), math), isTrue);
    // A finished calculation becomes a live card (source behind a toggle).
    expect(find.textContaining('计算 c0'), findsOneWidget);
    expect(visibleText(tester), contains(r'结论 $y'));

    await tester.pumpWidget(body('\$\$\\frac{1', done: false));
    expect(find.byType(MathRender), findsNothing);
    expect(find.textContaining(r'\frac{1'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });
}
