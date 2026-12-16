import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/core/ai/transcriber.dart';
import 'package:sgline/core/ai/transcript.dart';
import 'package:sgline/core/model/block.dart';
import 'package:sgline/core/model/note.dart';
import 'package:sgline/core/model/page.dart';
import 'package:sgline/features/editor/note_transcriber.dart';

PageTranscript _ok(int page, String markdown) => PageTranscript(
  pageNumber: page,
  result: TranscriptionResult(
    raw: markdown,
    cleaned: markdown,
    chunks: TranscriptNormalizer.split(markdown),
    issues: const [],
    repaired: false,
    model: 'mock',
  ),
);

NoteDoc _doc({int pages = 2, List<NoteBlock> blocks = const []}) => NoteDoc(
  id: 'n',
  title: 'Group theory',
  created: DateTime.utc(2026),
  updated: DateTime.utc(2026),
  pages: [
    for (var i = 0; i < pages; i++) NotePage(id: 'p$i', strokes: const []),
  ],
  blocks: blocks,
);

void main() {
  group('mergeNoteMarkdown', () {
    test('one heading per page, in page order', () {
      final md = mergeNoteMarkdown(
        doc: _doc(),
        pages: [
          _ok(1, r'$$\varphi(g_1g_2)=\varphi(g_1)\varphi(g_2)$$'),
          _ok(2, r'$$x^2 + y^2 = r^2$$'),
        ],
      );
      expect(md, startsWith('# Group theory'));
      expect(md.indexOf('## Page 1'), lessThan(md.indexOf('## Page 2')));
      expect(md, contains(r'\varphi(g_1g_2)'));
      expect(md, contains(r'x^2 + y^2 = r^2'));
    });

    test('a failed page leaves a visible comment, not silence', () {
      final md = mergeNoteMarkdown(
        doc: _doc(),
        pages: [
          _ok(1, 'first'),
          const PageTranscript(
            pageNumber: 2,
            result: null,
            error: 'rate limited',
          ),
        ],
      );
      expect(
        md,
        contains('<!-- page 2: transcription failed — rate limited -->'),
      );
      expect(md, contains('first'));
    });

    test('pages never reached are marked, so nothing is silently dropped', () {
      final md = mergeNoteMarkdown(
        doc: _doc(pages: 3),
        pages: [_ok(1, 'only page one')],
      );
      expect(md, contains('<!-- page 2: not transcribed -->'));
      expect(md, contains('<!-- page 3: not transcribed -->'));
    });

    test('blank pages are noted once, without duplicating typed blocks', () {
      final md = mergeNoteMarkdown(
        doc: _doc(
          pages: 1,
          blocks: [
            MathBlock(
              id: 'm',
              page: 1,
              rect: const BlockRect(0, 0, 10, 10),
              latex: r'e^{i\pi}+1=0',
            ),
          ],
        ),
        pages: [
          const PageTranscript(pageNumber: 1, result: null, skipped: true),
        ],
      );
      expect(md, contains(r'e^{i\pi}+1=0'));
      expect(md, isNot(contains('<!-- page 1: blank -->')));
    });

    test('single-page notes omit the per-page heading', () {
      final md = mergeNoteMarkdown(
        doc: _doc(pages: 1),
        pages: [_ok(1, 'body')],
      );
      expect(md, isNot(contains('## Page')));
      expect(md, contains('body'));
    });
  });
}
