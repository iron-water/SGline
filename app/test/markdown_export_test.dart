import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/core/model/block.dart';
import 'package:sgline/core/model/note.dart';
import 'package:sgline/core/model/page.dart';
import 'package:sgline/features/editor/export_service.dart';

NoteDoc _doc() => NoteDoc(
  id: 'n1',
  title: 'Group theory',
  created: DateTime.utc(2026),
  updated: DateTime.utc(2026),
  pages: [
    NotePage(id: 'p1', strokes: const []),
    NotePage(id: 'p2', strokes: const []),
  ],
  blocks: [
    MathBlock(
      id: 'm1',
      page: 1,
      rect: const BlockRect(10, 10, 100, 40),
      latex: r'\varphi(g_1g_2)=\varphi(g_1)\varphi(g_2)',
    ),
    TextBlock(
      id: 't1',
      page: 1,
      rect: const BlockRect(10, 60, 100, 40),
      markdown: r'A **homomorphism** keeps $e$ fixed.',
    ),
    MathBlock(
      id: 'm2',
      page: 2,
      rect: const BlockRect(10, 10, 100, 40),
      latex: r'x^2 + y^2 = r^2',
    ),
  ],
);

void main() {
  test('markdown export wraps display math in fences and keeps text', () {
    final md = ExportService.toMarkdown(_doc());
    expect(md, startsWith('# Group theory'));
    expect(md, contains(r'$$'));
    expect(md, contains(r'\varphi(g_1g_2)=\varphi(g_1)\varphi(g_2)'));
    expect(md, contains(r'A **homomorphism** keeps $e$ fixed.'));
    expect(md, contains('## Page 2'));
    expect(md, contains(r'x^2 + y^2 = r^2'));
  });

  test('display math delimiters are balanced', () {
    final md = ExportService.toMarkdown(_doc());
    final fences = RegExp(r'\$\$').allMatches(md).length;
    expect(fences.isEven, isTrue, reason: 'every fence must close');
    expect(fences, 4, reason: 'two display blocks');
  });

  group('html export', () {
    test('contains pages in order, escaped math and KaTeX shell', () async {
      final html = await ExportService.toHtml(_doc());
      expect(html, startsWith('<!DOCTYPE html>'));
      expect(html, contains('<title>Group theory</title>'));
      expect(html, contains('katex.min.js'));
      // Both pages present, in order.
      final p1 = html.indexOf('<h2>Page 1</h2>');
      final p2 = html.indexOf('<h2>Page 2</h2>');
      expect(p1, greaterThanOrEqualTo(0));
      expect(p2, greaterThan(p1));
      // Display math wrapped in $$ for auto-render.
      expect(html, contains(r'\$\$'.replaceAll(r'\', '') + r'\varphi(g_1g_2)'));
      // Text blocks go through the lite Markdown renderer.
      expect(html, contains('<strong>homomorphism</strong>'));
      // Inline $...$ survives as plain text (auto-render handles it).
      expect(html, contains('keeps \$e\$ fixed.'));
    });

    test('escapes HTML-significant characters in content', () async {
      final doc = NoteDoc(
        id: 'n2',
        title: 'Bad <script>alert(1)</script>',
        created: DateTime.utc(2026),
        updated: DateTime.utc(2026),
        pages: [NotePage(id: 'p1', strokes: const [])],
        blocks: [
          TextBlock(
            id: 't1',
            page: 1,
            rect: const BlockRect(0, 0, 100, 40),
            markdown: 'Use <b>carefully</b> & "quoted"',
          ),
        ],
      );
      final html = await ExportService.toHtml(doc);
      expect(html, isNot(contains('<script>alert')));
      expect(html, contains('&lt;script&gt;'));
      expect(html, contains('&amp;'));
      expect(html, contains('&quot;quoted&quot;'));
    });

    test('blocks are sorted top-to-bottom within a page', () async {
      final doc = NoteDoc(
        id: 'n3',
        title: 'Order',
        created: DateTime.utc(2026),
        updated: DateTime.utc(2026),
        pages: [NotePage(id: 'p1', strokes: const [])],
        blocks: [
          TextBlock(
            id: 'lower',
            page: 1,
            rect: const BlockRect(0, 500, 100, 40),
            markdown: 'lower',
          ),
          TextBlock(
            id: 'upper',
            page: 1,
            rect: const BlockRect(0, 100, 100, 40),
            markdown: 'upper',
          ),
        ],
      );
      final html = await ExportService.toHtml(doc);
      expect(html.indexOf('upper'), lessThan(html.indexOf('lower')));
    });
  });
}
