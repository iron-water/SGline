import 'dart:io';
import 'dart:ui' as ui;

import 'package:flutter/rendering.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/l10n/app_localizations.dart';
import 'package:sgline/core/ai/pen_talk_interaction.dart';
import 'package:sgline/features/editor/pen_talk_interaction_view.dart';

void main() {
  for (final language in ['en', 'zh']) {
    testWidgets('interaction fits narrow paper in $language without overflow', (
      tester,
    ) async {
      tester.view.physicalSize = const Size(375, 812);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);
      await tester.pumpWidget(
        MaterialApp(
          localizationsDelegates: AppLocalizations.localizationsDelegates,
          supportedLocales: AppLocalizations.supportedLocales,
          locale: Locale(language),
          home: Scaffold(
            body: SingleChildScrollView(
              child: Padding(
                padding: const EdgeInsets.all(16),
                child: PenTalkInteractionView(
                  interaction: PenTalkInteraction(
                    question: language == 'zh'
                        ? '下面哪一个整数是偶数？'
                        : 'Which integer is even?',
                    choices: const ['3', '4'],
                    correctIndex: 1,
                    explanation: language == 'zh'
                        ? '4 可以被 2 整除。'
                        : '4 is divisible by 2.',
                  ),
                ),
              ),
            ),
          ),
        ),
      );
      await tester.pumpAndSettle();
      await tester.tap(find.byKey(const ValueKey('self-test-choice-0')));
      await tester.pump();
      await tester.tap(find.byKey(const ValueKey('self-test-check')));
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);
      expect(
        find.text(
          language == 'zh' ? '与参考答案不同' : 'Different from the suggested answer',
        ),
        findsOneWidget,
      );
    });
  }

  const data = PenTalkInteraction(
    question: 'Which value is even?',
    choices: ['3', '4'],
    correctIndex: 1,
    explanation: '4 is divisible by 2.',
  );
  testWidgets('restored state is note-scoped and resets when answer changes', (
    tester,
  ) async {
    final bucket = PageStorageBucket();
    Widget app({
      required String id,
      PenTalkInteraction value = data,
      bool visible = true,
    }) => MaterialApp(
      localizationsDelegates: AppLocalizations.localizationsDelegates,
      supportedLocales: AppLocalizations.supportedLocales,
      home: Scaffold(
        body: PageStorage(
          bucket: bucket,
          child: visible
              ? PenTalkInteractionView(storageId: id, interaction: value)
              : const SizedBox(),
        ),
      ),
    );
    await tester.pumpWidget(app(id: 'note-a:1:block'));
    await tester.tap(find.byKey(const ValueKey('self-test-choice-1')));
    await tester.pump();
    await tester.tap(find.byKey(const ValueKey('self-test-check')));
    await tester.pump();
    await tester.pumpWidget(app(id: 'note-a:1:block', visible: false));
    await tester.pumpWidget(app(id: 'note-b:1:block'));
    expect(find.byKey(const ValueKey('self-test-retry')), findsNothing);
    await tester.pumpWidget(app(id: 'note-a:1:block'));
    expect(find.byKey(const ValueKey('self-test-retry')), findsOneWidget);
    const changed = PenTalkInteraction(
      question: 'Which value is even?',
      choices: ['3', '4'],
      correctIndex: 0,
      explanation: 'Changed',
    );
    await tester.pumpWidget(app(id: 'note-a:1:block', value: changed));
    expect(find.byKey(const ValueKey('self-test-retry')), findsNothing);
    await tester.pumpWidget(
      app(id: 'note-a:1:block', value: changed, visible: false),
    );
    await tester.pumpWidget(app(id: 'note-a:1:block', value: changed));
    expect(find.byKey(const ValueKey('self-test-retry')), findsNothing);
    expect(tester.takeException(), isNull);
  });
  testWidgets('render actual interactive widget evidence', (tester) async {
    const target = String.fromEnvironment('SG_INTERACTION_EVIDENCE');
    if (target.isEmpty) return;
    final key = GlobalKey();
    await tester.pumpWidget(
      MaterialApp(
        localizationsDelegates: AppLocalizations.localizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        locale: const Locale('zh'),
        home: Scaffold(
          body: RepaintBoundary(
            key: key,
            child: ColoredBox(
              color: Colors.white,
              child: SizedBox(
                width: 420,
                child: Padding(
                  padding: const EdgeInsets.all(24),
                  child: PenTalkInteractionView(interaction: data),
                ),
              ),
            ),
          ),
        ),
      ),
    );
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const ValueKey('self-test-choice-1')));
    await tester.pump();
    await tester.tap(find.byKey(const ValueKey('self-test-check')));
    await tester.pumpAndSettle();
    final boundary =
        key.currentContext!.findRenderObject()! as RenderRepaintBoundary;
    await tester.runAsync(() async {
      final image = await boundary.toImage(pixelRatio: 1);
      final bytes = await image.toByteData(format: ui.ImageByteFormat.png);
      await File(target).writeAsBytes(bytes!.buffer.asUint8List());
      image.dispose();
    });
    expect(tester.takeException(), isNull);
  });
  test('strict inert interaction parser retains malformed output as ordinary text', () {
    final raw =
        'Explanation\n```sgline-interaction\n{"type":"self_test","question":"Q","choices":["A","B"],"correctIndex":1,"explanation":"E"}\n```';
    final reply = PenTalkInteractiveReply.parse(raw);
    expect(reply.body, 'Explanation');
    expect(reply.interaction!.correctIndex, 1);
    expect(
      PenTalkInteractiveReply.parse(
        raw.replaceFirst('```sgline-interaction', '```json'),
      ).interaction!.correctIndex,
      1,
    );
    expect(
      PenTalkInteractiveReply.parse('Text\n```json\n{"type":"unrelated"}\n```')
          .interaction,
      isNull,
    );
    expect(
      PenTalkInteractiveReply.parse('```sgline-interaction\ninvalid\n```')
          .interaction,
      isNull,
    );
    expect(
      PenTalkInteraction.fromJson({
        'type': 'self_test',
        'question': 'Q',
        'choices': ['A', 'B'],
        'correctIndex': 9,
        'explanation': 'E',
      }),
      isNull,
    );
    expect(PenTalkInteraction.fromJson(data.toJson())!.choices, ['3', '4']);
  });
  testWidgets('selection checks locally, reveals explanation and can retry', (
    tester,
  ) async {
    await tester.pumpWidget(
      const MaterialApp(
        localizationsDelegates: AppLocalizations.localizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        locale: Locale('en'),
        home: Scaffold(body: PenTalkInteractionView(interaction: data)),
      ),
    );
    expect(find.text('4 is divisible by 2.', findRichText: true), findsNothing);
    expect(
      tester
          .widget<TextButton>(find.byKey(const ValueKey('self-test-check')))
          .onPressed,
      isNull,
    );
    await tester.tap(find.byKey(const ValueKey('self-test-choice-1')));
    await tester.pump();
    await tester.tap(find.byKey(const ValueKey('self-test-check')));
    await tester.pump();
    expect(find.text('Matches the suggested answer'), findsOneWidget);
    expect(
      find.text('4 is divisible by 2.', findRichText: true),
      findsOneWidget,
    );
    await tester.tap(find.byKey(const ValueKey('self-test-retry')));
    await tester.pump();
    expect(find.text('4 is divisible by 2.', findRichText: true), findsNothing);
  });
}
