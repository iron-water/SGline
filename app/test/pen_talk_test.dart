import 'dart:async';
import 'dart:typed_data';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/core/ai/ai_config.dart';
import 'package:sgline/core/ai/pen_talk.dart';
import 'package:sgline/core/ai/transcriber.dart';
import 'package:sgline/core/ai/transcript.dart';
import 'package:sgline/core/model/block.dart';
import 'package:sgline/core/model/page.dart';
import 'package:sgline/core/model/stroke.dart';
import 'package:sgline/features/editor/pen_talk_flow.dart';
import 'package:sgline/features/editor/pen_talk_layout.dart';
import 'package:sgline/features/editor/pen_talk_sheet.dart';
import 'package:sgline/ink/render/ink_painter.dart';
import 'package:sgline/l10n/app_localizations.dart';

void main() {
  group('pen-talk prompt', () {
    test('carries mode, language and image layout', () {
      final text = PenTalkPrompt.instruction(
        mode: PenTalkMode.hint,
        detail: PenTalkDetail.concise,
        language: PenTalkLanguage.zh,
        hasPageContext: true,
      );

      expect(text.toLowerCase(), contains('hint'));
      expect(text, contains('Simplified Chinese'));
      expect(text, contains('first image is the newest handwriting'));
      expect(text, contains('second image is the whole page'));
      expect(text, contains(r'$$'));
      expect(text, isNot(contains('```')));
      expect(text.toLowerCase(), contains('compact'));
    });

    test('whole-page asks do not claim a context image', () {
      final text = PenTalkPrompt.instruction(
        mode: PenTalkMode.solve,
        detail: PenTalkDetail.detailed,
        language: PenTalkLanguage.auto,
        isWholePage: true,
      );

      expect(text, contains('whole page'));
      expect(text, isNot(contains('first image')));
      expect(text.toLowerCase(), contains('complete explanation'));
    });
  });

  test('LaTeX bracket delimiters are normalised to dollar delimiters', () {
    final cleaned = TranscriptNormalizer.clean(r'Use \(x^2\) here: \[y=1\]');

    expect(cleaned, contains(r'$x^2$'));
    expect(cleaned, contains(r'$$y=1$$'));
  });

  test('pen talk keeps substantive answer on a conversational first line', () {
    final controller = StreamController<String>(sync: true);
    final session = PenTalkSession(transcriber: _FakeTranscriber(controller));
    final result = session.run(
      config: const AiConfig(providerId: 'ollama'),
      apiKey: '',
      png: Uint8List(0),
      prompt: '',
      instruction: '',
    );
    controller.add('Sure, the answer is 42.');
    controller.close();
    return result.then((value) {
      expect(value.cleaned, 'Sure, the answer is 42.');
      session.dispose();
    });
  });

  group('pen-talk history', () {
    final blocks = <NoteBlock>[
      TextBlock(
        id: 'b1',
        page: 1,
        rect: const BlockRect(48, 100, 499, 60),
        markdown: 'First answer',
        extra: const {
          'role': 'assistant',
          'source': 'pen-talk',
          'turn': 1,
          'turnStart': true,
          'mode': 'solve',
        },
      ),
      MathBlock(
        id: 'b2',
        page: 1,
        rect: const BlockRect(48, 170, 499, 80),
        latex: r'x^2+y^2',
        extra: const {
          'role': 'assistant',
          'source': 'pen-talk',
          'turn': 1,
          'mode': 'solve',
        },
      ),
      TextBlock(
        id: 'b3',
        page: 2,
        rect: const BlockRect(48, 100, 499, 60),
        markdown: 'Other page',
        extra: const {
          'role': 'assistant',
          'source': 'pen-talk',
          'turn': 2,
          'mode': 'hint',
        },
      ),
      TextBlock(
        id: 'b4',
        page: 1,
        rect: const BlockRect(48, 260, 499, 60),
        markdown: 'A normal note block',
      ),
    ];

    test('groups text and math blocks into one turn', () {
      final turns = PenTalkHistory.turnsFromBlocks(blocks, page: 1);

      expect(turns, hasLength(1));
      expect(turns.single.index, 1);
      expect(turns.single.answer, contains('First answer'));
      expect(turns.single.answer, contains(r'$$'));
      expect(turns.single.answer, contains('x^2+y^2'));
      expect(turns.single.blockIds, {'b1', 'b2'});
      expect(turns.single.mode, PenTalkMode.solve);
    });

    test('next turn ignores other pages and plain blocks', () {
      expect(PenTalkHistory.nextTurn(blocks, page: 1), 2);
      expect(PenTalkHistory.nextTurn(blocks, page: 3), 1);
    });

    test('context is capped by turn count', () {
      final many = [
        for (var i = 1; i <= 10; i++)
          PenTalkTurn(index: i, answer: 'Answer $i', mode: PenTalkMode.solve),
      ];
      final messages = PenTalkHistory.messages(many, maxTurns: 3);

      expect(messages, hasLength(2));
      final context = messages.first.content;
      expect(context, contains('Answer 10'));
      expect(context, contains('Answer 8'));
      expect(context, isNot(contains('Answer 7')));
      expect(messages.last.role, 'assistant');
    });

    test('context is capped by characters', () {
      final many = [
        for (var i = 1; i <= 5; i++)
          PenTalkTurn(index: i, answer: 'x' * 100, mode: PenTalkMode.solve),
      ];
      final messages = PenTalkHistory.messages(
        many,
        maxTurns: 6,
        maxChars: 250,
      );

      // The newest turn always fits; older ones are dropped once the budget
      // would be exceeded.
      expect(messages.first.content, contains('Turn 5'));
      expect(messages.first.content, isNot(contains('Turn 1')));
    });

    test('one oversized turn is clipped on Unicode boundaries', () {
      final messages = PenTalkHistory.messages([
        PenTalkTurn(
          index: 1,
          answer: 'x' * 30 + '😀end',
          mode: PenTalkMode.solve,
        ),
      ], maxChars: 5);
      expect(messages.first.content, contains('😀end'));
      expect(messages.first.content, isNot(contains('xxxxxxxx')));
    });
  });

  group('pen-talk layout', () {
    final page = NotePage(id: 'p1', strokes: const [], width: 595, height: 842);

    test('pushes the answer below an existing block', () {
      final existing = [
        TextBlock(
          id: 'old',
          page: 1,
          rect: const BlockRect(48, 380, 499, 100),
          markdown: 'old answer',
        ),
      ];
      final placement = PenTalkLayout.place(
        page: page,
        pageNumber: 1,
        anchor: const Rect.fromLTRB(0, 300, 595, 360),
        existing: existing,
        chunks: const [
          TranscriptChunk.text('A short answer'),
          TranscriptChunk.math(r'x=1'),
        ],
        turn: 3,
        mode: PenTalkMode.check,
        model: 'test-model',
      );

      expect(placement.blocks, hasLength(2));
      expect(placement.blocks.first.rect.y, greaterThanOrEqualTo(492));
      expect(
        placement.blocks[1].rect.y,
        greaterThan(placement.blocks.first.rect.bottom),
      );
      expect(placement.blocks.first.extra['role'], 'assistant');
      expect(placement.blocks.first.extra['source'], 'pen-talk');
      expect(placement.blocks.first.extra['turn'], 3);
      expect(placement.blocks.first.extra['turnStart'], true);
      expect(placement.blocks.first.extra['mode'], 'check');
      expect(placement.blocks[1].extra['turnStart'], isNull);
      expect((placement.blocks[1] as MathBlock).model, 'test-model');
      expect(placement.rect.top, placement.blocks.first.rect.y);
      expect(placement.rect.bottom, placement.blocks.last.rect.bottom);
    });

    test('later chunks dodge a block that starts below the anchor', () {
      final existing = [
        TextBlock(
          id: 'low',
          page: 1,
          rect: const BlockRect(48, 520, 499, 60),
          markdown: 'existing',
        ),
      ];
      final placement = PenTalkLayout.place(
        page: page,
        pageNumber: 1,
        anchor: const Rect.fromLTRB(0, 300, 595, 360),
        existing: existing,
        chunks: const [
          TranscriptChunk.text('one'),
          TranscriptChunk.text('two'),
          TranscriptChunk.text('three'),
          TranscriptChunk.text('four'),
        ],
        turn: 1,
        mode: PenTalkMode.solve,
        model: 'm',
      );

      final third = placement.blocks[2].rect;
      expect(third.y, greaterThanOrEqualTo(520 + 60));
      for (final block in placement.blocks) {
        expect(
          block.rect.intersects(const BlockRect(48, 520, 499, 60)),
          isFalse,
          reason: 'answer blocks must not cover an existing block',
        );
      }
    });

    test('unrelated ink lower on the page does not drag the answer down', () {
      final placement = PenTalkLayout.place(
        page: page,
        pageNumber: 1,
        anchor: const Rect.fromLTRB(0, 300, 595, 360),
        existing: const [],
        ink: const [Rect.fromLTRB(0, 700, 595, 760)],
        chunks: const [
          TranscriptChunk.text('one'),
          TranscriptChunk.text('two'),
        ],
        turn: 1,
        mode: PenTalkMode.solve,
        model: 'm',
      );

      expect(placement.blocks.first.rect.y, lessThan(500));
    });

    test('ink inside the answer band pushes the answer below it', () {
      final placement = PenTalkLayout.place(
        page: page,
        pageNumber: 1,
        anchor: const Rect.fromLTRB(0, 300, 595, 360),
        existing: const [],
        ink: const [Rect.fromLTRB(0, 380, 595, 420)],
        chunks: const [TranscriptChunk.text('one')],
        turn: 1,
        mode: PenTalkMode.solve,
        model: 'm',
      );

      expect(placement.blocks.first.rect.y, greaterThanOrEqualTo(432));
    });

    test('blank anchors start at the top margin', () {
      final top = PenTalkLayout.answerTop(
        page,
        const Rect.fromLTRB(0, 0, 595, 0),
        const [],
      );
      expect(top, PenTalkLayout.minTop);
    });

    test('text height grows with line count', () {
      final one = PenTalkLayout.estimateHeight(
        const TranscriptChunk.text('one line'),
        499,
      );
      final many = PenTalkLayout.estimateHeight(
        TranscriptChunk.text(List.filled(12, 'word').join(' ')),
        499,
      );
      expect(one, greaterThan(0));
      expect(many, greaterThan(one));
    });
  });

  group('pen-talk ink scope', () {
    InkStroke stroke(String id, double x, double y, double x2, double y2) =>
        InkStroke(
          id: id,
          brush: BrushKind.pen,
          color: '#000000',
          style: const StrokeStyle(),
          points: [InkPoint(x, y), InkPoint(x2, y2)],
        );

    test('a dot is not a question', () {
      final page = NotePage(id: 'p1', strokes: [stroke('s1', 10, 10, 12, 12)]);
      expect(penTalkHasEnoughInk(page, {'s1'}), isFalse);
    });

    test('two strokes count as writing', () {
      final page = NotePage(
        id: 'p1',
        strokes: [stroke('s1', 10, 10, 20, 20), stroke('s2', 30, 10, 40, 20)],
      );
      expect(penTalkHasEnoughInk(page, {'s1', 's2'}), isTrue);
    });

    test('a crop filter keeps only selected strokes', () {
      final page = NotePage(
        id: 'p1',
        strokes: [stroke('s1', 10, 10, 20, 20), stroke('s2', 30, 10, 40, 20)],
      );
      const wholePage = Rect.fromLTWH(0, 0, 595, 842);

      expect(
        InkRasterizer.strokesFor(
          page,
          wholePage,
          onlyIds: {'s1'},
        ).map((s) => s.id),
        ['s1'],
      );
      expect(InkRasterizer.strokesFor(page, wholePage), hasLength(2));
    });

    test('anchor sits under the last stroke for a whole-page ask', () {
      final page = NotePage(
        id: 'p1',
        strokes: [stroke('s1', 10, 10, 100, 120)],
      );
      final anchor = penTalkAnchor(page, const {});
      expect(anchor.bottom, closeTo(126, 8));
    });

    test('anchor uses the selection bounds when there is one', () {
      final page = NotePage(
        id: 'p1',
        strokes: [
          stroke('s1', 10, 10, 100, 120),
          stroke('s2', 300, 400, 380, 460),
        ],
      );
      final anchor = penTalkAnchor(page, {'s2'});
      expect(anchor.left, lessThan(300));
      expect(anchor.right, greaterThan(380));
      expect(anchor.bottom, greaterThan(460));
    });
  });

  testWidgets('mode sheet names the scope and returns the chosen mode', (
    tester,
  ) async {
    PenTalkMode? picked;
    await tester.pumpWidget(
      MaterialApp(
        locale: const Locale('zh'),
        localizationsDelegates: AppLocalizations.localizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        home: Scaffold(
          body: Builder(
            builder: (context) => Center(
              child: TextButton(
                onPressed: () async {
                  picked = await showPenTalkModeSheet(
                    context,
                    hasSelection: true,
                    selectionCount: 3,
                  );
                },
                child: const Text('open'),
              ),
            ),
          ),
        ),
      ),
    );

    await tester.tap(find.text('open'));
    await tester.pumpAndSettle();
    expect(find.text('AI 该怎么回答？'), findsOneWidget);
    expect(find.text('AI 只读取选中的 3 笔。'), findsOneWidget);

    await tester.tap(find.text('只给提示'));
    await tester.pumpAndSettle();
    expect(picked, PenTalkMode.hint);
  });

  group('pen-talk session', () {
    test('cancel keeps the streamed prefix', () async {
      final controller = StreamController<String>(sync: true);
      final session = PenTalkSession(transcriber: _FakeTranscriber(controller));
      final future = session.run(
        config: const AiConfig(providerId: 'ollama'),
        apiKey: '',
        png: Uint8List(0),
        prompt: 'system',
        instruction: 'answer',
      );

      controller.add('Partial ');
      controller.add(r'$$x^2$$');
      expect(session.busy, isTrue);
      session.cancel();
      final result = await future;

      expect(result.stopped, isTrue);
      expect(result.cleaned, contains('Partial'));
      expect(
        result.chunks.any((chunk) => chunk.kind == TranscriptChunkKind.math),
        isTrue,
      );
      await controller.close();
      session.dispose();
    });

    test('done returns the cleaned answer', () async {
      final controller = StreamController<String>(sync: true);
      final session = PenTalkSession(transcriber: _FakeTranscriber(controller));
      final future = session.run(
        config: const AiConfig(providerId: 'ollama'),
        apiKey: '',
        png: Uint8List(0),
        prompt: 'system',
        instruction: 'answer',
      );

      controller.add('The answer is ');
      controller.add(r'$$42$$');
      await controller.close();
      final result = await future;

      expect(result.stopped, isFalse);
      expect(result.error, isNull);
      expect(result.cleaned, contains('The answer is'));
      expect(result.chunks.last.kind, TranscriptChunkKind.math);
      session.dispose();
    });

    test('provider errors become a failed result', () async {
      final controller = StreamController<String>(sync: true);
      final session = PenTalkSession(transcriber: _FakeTranscriber(controller));
      final future = session.run(
        config: const AiConfig(providerId: 'ollama'),
        apiKey: '',
        png: Uint8List(0),
        prompt: 'system',
        instruction: 'answer',
      );

      controller.addError(AiFailure('network down'));
      final result = await future;

      expect(result.failed, isTrue);
      expect(result.error, contains('network down'));
      await controller.close();
      session.dispose();
    });
  });
}

class _FakeTranscriber extends Transcriber {
  _FakeTranscriber(this.controller);

  final StreamController<String> controller;

  @override
  Stream<String> stream({
    required AiConfig config,
    required String apiKey,
    required Uint8List png,
    required String prompt,
    String instruction = 'Transcribe the handwriting in this image.',
    bool repairPass = false,
    List<AiChatMessage> history = const [],
    Uint8List? contextPng,
  }) => controller.stream;
}
