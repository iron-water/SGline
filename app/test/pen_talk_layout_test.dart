import 'dart:ui' show Rect;

import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/core/ai/pen_talk_interaction.dart';
import 'package:sgline/core/ai/pen_talk.dart';
import 'package:sgline/core/ai/transcript.dart';
import 'package:sgline/core/model/page.dart';
import 'package:sgline/features/editor/pen_talk_layout.dart';
import 'package:sgline/ink/render/transcribe_crop.dart';

void main() {
  test(
    'interaction is an ordinary serializable turn block below the explanation',
    () {
      final placement = PenTalkLayout.place(
        page: NotePage(id: 'interaction-page', strokes: const []),
        pageNumber: 1,
        anchor: const Rect.fromLTWH(0, 0, 595, 0),
        existing: const [],
        chunks: const [TranscriptChunk.text('Explanation')],
        turn: 4,
        mode: PenTalkMode.explain,
        model: 'fixture',
        interaction: const PenTalkInteraction(
          question: 'Question',
          choices: ['A', 'B'],
          correctIndex: 0,
          explanation: 'Reason',
        ),
      );
      expect(placement.blocks, hasLength(2));
      final card = placement.blocks.last;
      expect(
        card.rect.y,
        greaterThanOrEqualTo(placement.blocks.first.rect.bottom),
      );
      expect(card.anchorMeta()['interaction'], isA<Map>());
      expect(card.extra['turn'], 4);
      expect(card.source, contains('Question'));
      expect(placement.bounds.last, greaterThanOrEqualTo(card.rect.bottom));
    },
  );
  test('pen talk answers split text and display math chunks', () {
    final chunks = TranscriptNormalizer.split(
      r'The radius is $$r=\sqrt{x^2+y^2}$$.',
    );

    expect(chunks.map((chunk) => chunk.kind), [
      TranscriptChunkKind.text,
      TranscriptChunkKind.math,
      TranscriptChunkKind.text,
    ]);
    expect(chunks[1].content, r'r=\sqrt{x^2+y^2}');
  });

  test('blank page refuses a whole-page question crop', () {
    final page = NotePage(id: 'p1', strokes: const []);

    expect(TranscribeCrop.forPage(page, const {}), isNull);
  });
}
