import 'dart:math';

import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/core/format/frontmatter.dart';
import 'package:sgline/core/format/ink_codec.dart';
import 'package:sgline/core/format/note_codec.dart';
import 'package:sgline/core/model/block.dart';
import 'package:sgline/core/model/note.dart';
import 'package:sgline/core/model/page.dart';
import 'package:sgline/core/model/stroke.dart';

NoteDoc _note({String title = 'Groups', String loose = ''}) {
  final now = DateTime.utc(2026, 10, 22, 9);
  return NoteDoc(
    id: '0192f3c17a2e7c3d9f102b6c4d8e1a55',
    title: title,
    created: now,
    updated: now,
    extra: const {
      'sgline': {
        'concepts': ['gd12', 'gp06'],
        'version': 1,
      },
      'customKey': ['a', 'b'],
    },
    pages: [
      NotePage(
        id: 'p1',
        paper: PaperKind.dot,
        inkPath: 'ink/page-001.ink.json',
        strokes: [
          InkStroke(
            id: 's1',
            brush: BrushKind.pen,
            color: '#1B1A17',
            style: const StrokeStyle(size: 3.2, thinning: 0.6),
            points: const [InkPoint(10, 20, 0.4), InkPoint(11, 22, 0.5)],
          ),
        ],
      ),
      NotePage(
        id: 'p2',
        strokes: const [],
        paper: PaperKind.grid,
        inkPath: 'ink/page-002.ink.json',
      ),
    ],
    blocks: [
      MathBlock(
        id: 'b1',
        page: 1,
        rect: const BlockRect(48, 60, 400, 80),
        latex: r'\frac{a}{b}',
        model: 'qwen3-vl-plus',
      ),
      TextBlock(
        id: 'b2',
        page: 1,
        rect: const BlockRect(48, 200, 400, 60),
        markdown: r'A **group** has $e$ and inverses.',
      ),
    ],
    looseMarkdown: loose,
  );
}

void main() {
  group('frontmatter', () {
    test('parses and preserves body bytes', () {
      const source = '---\na: 1\nb: two\n---\n# Title\nbody';
      final doc = FrontmatterDoc.parse(source);
      expect(doc.hadFrontmatter, isTrue);
      expect(doc.map['a'], 1);
      expect(doc.map['b'], 'two');
      expect(doc.body, '# Title\nbody');
    });

    test('does not treat a leading horizontal rule as frontmatter', () {
      const source = '---\n\njust text';
      final doc = FrontmatterDoc.parse(source);
      expect(doc.hadFrontmatter, isFalse);
      expect(doc.body, source);
    });

    test('round-trips maps, lists and quoting', () {
      final yaml = YamlWriter.write({
        'title': 'A: tricky "title"',
        'tags': ['algebra', 'groups'],
        'pages': [
          {'id': 'p1', 'paper': 'dot', 'w': 595.0, 'h': 842.0},
        ],
        'flag': true,
      });
      final parsed = FrontmatterDoc.parse('---\n$yaml---\nx').map;
      expect(parsed['title'], 'A: tricky "title"');
      expect(parsed['tags'], ['algebra', 'groups']);
      expect((parsed['pages'] as List).first['w'], 595.0);
      expect(parsed['flag'], true);
    });
  });

  group('note codec', () {
    test(
      'encode/decode round-trips blocks, pages, sgline and unknown keys',
      () {
        final note = _note();
        final text = NoteCodec.encode(note);
        final decoded = NoteCodec.decode(text);

        expect(decoded.id, note.id);
        expect(decoded.title, 'Groups');
        expect(decoded.pages.length, 2);
        expect(decoded.pages[1].paper, PaperKind.grid);
        expect(decoded.blocks.length, 2);
        final math = decoded.blocks.whereType<MathBlock>().single;
        expect(math.latex, r'\frac{a}{b}');
        expect(math.model, 'qwen3-vl-plus');
        expect(math.rect, const BlockRect(48, 60, 400, 80));
        final textBlock = decoded.blocks.whereType<TextBlock>().single;
        expect(textBlock.markdown, contains(r'$e$'));
        expect((decoded.extra['sgline'] as Map)['concepts'], ['gd12', 'gp06']);
        expect(decoded.extra['customKey'], ['a', 'b']);
      },
    );

    test('is byte-stable across a second encode', () {
      final first = NoteCodec.encode(_note());
      final second = NoteCodec.encode(NoteCodec.decode(first));
      expect(second, first);
    });

    test('keeps markdown outside anchors', () {
      final note = _note(loose: 'Written in Obsidian.');
      final decoded = NoteCodec.decode(NoteCodec.encode(note));
      expect(decoded.looseMarkdown, 'Written in Obsidian.');
      expect(NoteCodec.encode(decoded), NoteCodec.encode(note));
    });

    test(
      'writes math with Markdown delimiters so external editors render it',
      () {
        final text = NoteCodec.encode(_note());
        expect(text, contains(r'$$'));
        expect(text, contains(r'\frac{a}{b}'));
        // The anchor still carries the page position.
        expect(text, contains('"rect":[48.0,60.0,400.0,80.0]'));
      },
    );

    test('decodes math wrapped in dollar delimiters', () {
      const source = """
---
sgline_note: 1
id: x
title: t
pages:
  - { id: p1, w: 595.0, h: 842.0 }
---
<!-- wt:m1 math {"page":1,"rect":[1,2,3,4]} -->
\$\$
x^2 + y^2 = r^2
\$\$

<!-- wt:m2 math {"page":1,"rect":[1,5,3,4]} -->
\$a + b\$
""";
      final doc = NoteCodec.decode(source);
      final display = doc.blocks.whereType<MathBlock>().first;
      final inline = doc.blocks.whereType<MathBlock>().last;
      expect(display.latex, 'x^2 + y^2 = r^2');
      expect(display.display, isTrue);
      expect(inline.latex, 'a + b');
      expect(inline.display, isFalse);
    });

    test('still reads legacy notes whose math body has no delimiters', () {
      // Built without backslash escapes: the point is a bare-LaTeX body.
      final source = [
        '---',
        'sgline_note: 1',
        'id: x',
        'title: t',
        'pages:',
        '  - { id: p1, w: 595.0, h: 842.0 }',
        '---',
        '<!-- wt:m1 math {"page":1,"rect":[1,2,3,4]} -->',
        'x^2 + y^2 = r^2',
        '',
      ].join('\n');
      final doc = NoteCodec.decode(source);
      final math = doc.blocks.whereType<MathBlock>().single;
      expect(math.latex, 'x^2 + y^2 = r^2');
      expect(math.display, isTrue);
    });

    test('writes the SGline version key', () {
      final text = NoteCodec.encode(_note());
      expect(text, contains('sgline_note: 1'));
      expect(text, isNot(contains('writetexx:')));
    });

    test('rejects a note without the current version key', () {
      const source =
          '---\n'
          'writetexx: 1\n'
          'id: x\n'
          '---\n';
      expect(
        () => NoteCodec.decode(source),
        throwsA(isA<NoteFormatException>()),
      );
    });

    test('rejects a future version instead of dropping fields', () {
      const source = '---\nsgline_note: 99\nid: x\n---\n';
      expect(
        () => NoteCodec.decode(source),
        throwsA(isA<NoteFormatException>()),
      );
    });

    test('rejects a non-note markdown file', () {
      expect(
        () => NoteCodec.decode('# hello'),
        throwsA(isA<NoteFormatException>()),
      );
    });

    test('fuzz: random block text round-trips', () {
      final random = Random(7);
      const alphabet =
          r'abc \&*#{}[]'
          '\n-_^~%中文∑\$';
      String randomText(int max) => [
        for (var i = 0; i < random.nextInt(max); i++)
          alphabet[random.nextInt(alphabet.length)],
      ].join();

      for (var i = 0; i < 40; i++) {
        final rawTitle = randomText(30);
        final note = NoteDoc(
          id: 'id$i',
          title: rawTitle.trim().isEmpty ? 't' : rawTitle.trim(),
          created: DateTime.utc(2026),
          updated: DateTime.utc(2026),
          pages: [NotePage(id: 'p', strokes: const [])],
          blocks: [
            MathBlock(
              id: 'm',
              page: 1,
              rect: const BlockRect(1, 2, 3, 4),
              latex: randomText(80),
            ),
            TextBlock(
              id: 't',
              page: 1,
              rect: const BlockRect(5, 6, 7, 8),
              markdown: randomText(120),
            ),
          ],
        );
        final encoded = NoteCodec.encode(note);
        final decoded = NoteCodec.decode(encoded);
        expect(decoded.blocks.length, 2, reason: 'iteration $i');
        expect(NoteCodec.encode(decoded), encoded, reason: 'iteration $i');
      }
    });
  });

  group('ink codec', () {
    test('round-trips strokes with pressure, tilt and highlighter flags', () {
      final page = NotePage(
        id: 'p1',
        strokes: [
          InkStroke(
            id: 'a',
            brush: BrushKind.highlighter,
            color: '#F2C14E',
            style: const StrokeStyle(size: 12, thinning: 0.12),
            points: const [
              InkPoint(1.234, 5.678, 0.5, 0.2),
              InkPoint(9.876, 5.432, -1),
            ],
          ),
        ],
      );
      final encoded = InkCodec.encode(page);
      final decoded = InkCodec.decode(
        encoded,
        pageId: 'p1',
        width: a4Width,
        height: a4Height,
      );
      final stroke = decoded.strokes.single;
      expect(stroke.brush, BrushKind.highlighter);
      expect(stroke.style.size, 12);
      expect(stroke.points.first.x, 1.23);
      expect(stroke.points.first.tilt, 0.2);
      expect(stroke.points.last.pressure, -1);
    });

    test('drops empty strokes and rejects a newer version', () {
      const source =
          '{"v":1,"page":"p","strokes":[{"id":"x","pts":[]},{"id":"y","pts":[[1,2,0.5]]}]}';
      final page = InkCodec.decode(source, pageId: 'p', width: 10, height: 10);
      expect(page.strokes.length, 1);
      expect(page.strokes.single.id, 'y');
      expect(
        () => InkCodec.decode(
          '{"v":9,"strokes":[]}',
          pageId: 'p',
          width: 1,
          height: 1,
        ),
        throwsA(isA<InkFormatException>()),
      );
    });

    test('fuzz: random points survive with 2-decimal precision', () {
      final random = Random(11);
      for (var i = 0; i < 20; i++) {
        final page = NotePage(
          id: 'p',
          strokes: [
            InkStroke(
              id: 's$i',
              brush: BrushKind.pen,
              color: '#000000',
              style: StrokeStyle(size: 1 + random.nextDouble() * 8),
              points: [
                for (var j = 0; j < 30; j++)
                  InkPoint(
                    random.nextDouble() * 595,
                    random.nextDouble() * 842,
                    random.nextDouble(),
                  ),
              ],
            ),
          ],
        );
        final decoded = InkCodec.decode(
          InkCodec.encode(page),
          pageId: 'p',
          width: a4Width,
          height: a4Height,
        );
        expect(decoded.strokes.single.points.length, 30);
        expect(inkOf(decoded), inkOf(page));
      }
    });
  });
}

/// Canonical ink text, used to compare a decoded page with its source.
String inkOf(NotePage page) => InkCodec.encode(page);
