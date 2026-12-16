import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/core/ai/answer_blocks.dart';
import 'package:sgline/core/ai/transcript.dart';

String describe(List<AnswerBlock> blocks) => [
  for (final b in blocks)
    '${b.kind.name}${b.lang.isEmpty ? '' : ':${b.lang}'}'
        '${b.closed ? '' : '*'}=${b.content}',
].join(' | ');

const answer = '''
设 \$a>0\$，抛物线随 \$a\$ 变窄：

\$\$
y = a x^2
\$\$

```sgline-compute
const pts = [];

for (let x = -3; x <= 3; x += 0.5) pts.push([x, a * x * x]);
return { points: pts, note: "\$\$ not math \$\$" };
```

```sgline-ui
{"type":"plot","source":"compute"}
```

- 顶点在原点
- 对称轴是 \$x=0\$

| a | 开口 |
|---|---|
| 1 | 标准 |
''';

void main() {
  test('splits prose, math and fences; fences are opaque', () {
    final blocks = AnswerBlockParser.parse(answer);
    expect(blocks.map((b) => b.kind.name).toList(), [
      'prose',
      'math',
      'code',
      'code',
      'prose',
      'prose',
    ]);
    expect(blocks[1].content, 'y = a x^2');
    expect(blocks[2].isCompute, isTrue);
    expect(blocks[2].content, contains('\n\nfor (let x'));
    expect(blocks[2].content, contains(r'"$$ not math $$"'));
    expect(blocks[3].isUi, isTrue);
    expect(blocks.every((b) => b.closed), isTrue);
  });

  test('streaming char by char settles into the one-shot parse', () {
    final expected = describe(AnswerBlockParser.parse(answer));
    final parser = AnswerBlockParser();
    var previousClosed = <AnswerBlock>[];
    for (var n = 1; n <= answer.length; n++) {
      final blocks = parser.update(answer.substring(0, n));
      final closed = blocks.takeWhile((b) => b.closed).toList();
      // Closed blocks never change and are the same objects next time.
      expect(closed.length, greaterThanOrEqualTo(previousClosed.length));
      for (var i = 0; i < previousClosed.length; i++) {
        expect(identical(closed[i], previousClosed[i]), isTrue, reason: 'n=$n');
      }
      // Only the last block may be open.
      expect(blocks.where((b) => !b.closed).length, lessThanOrEqualTo(1));
      previousClosed = closed;
    }
    expect(describe(parser.update(answer, done: true)), expected);
  });

  test('half-written structures stay open until complete', () {
    final p = AnswerBlockParser();
    expect(describe(p.update('Intro\n\n\$\$x = ')), 'prose=Intro | math*=x =');
    expect(describe(p.update('Intro\n\n\$\$x = 1\$\$\n')), 'prose=Intro | math=x = 1');
    // A closing fence line is not final until its newline arrives.
    final q = AnswerBlockParser();
    expect(q.update('```py\nx = 1\n```').last.closed, isFalse);
    expect(q.update('```py\nx = 1\n```\n').last.closed, isTrue);
    // The info string may still be growing.
    expect(AnswerBlockParser().update('```sgline-com').single.lang, 'sgline-com');
    // done closes everything as it stands.
    expect(AnswerBlockParser().update('```js\nlet a', done: true).single.closed, isTrue);
  });

  test('a replaced stream starts over', () {
    final p = AnswerBlockParser();
    p.update('Old answer\n\nmore');
    expect(describe(p.update('New\n\n')), 'prose=New');
  });

  test('LaTeX bracket delimiters become math blocks', () {
    expect(describe(AnswerBlockParser.parse('A\n\\[x^2\\]\nB')), 'prose=A | math=x^2 | prose=B');
  });

  test('saving keeps code fences intact', () {
    final cleaned = TranscriptNormalizer.clean(answer, preserveProse: true);
    expect(cleaned, startsWith('设'));
    final chunks = TranscriptNormalizer.split(cleaned);
    final math = chunks.where((c) => c.kind == TranscriptChunkKind.math);
    expect(math.map((c) => c.content), ['y = a x^2']);
    expect(chunks.any((c) => c.content.contains(r'"$$ not math $$"')), isTrue);
    // A whole answer that is one compute fence is not unwrapped.
    const only = '```sgline-compute\nreturn 1;\n```';
    expect(TranscriptNormalizer.clean(only, preserveProse: true), only);
    // Two fences are not mistaken for one wrapping fence.
    const two = '```js\na\n```\n\ntext\n\n```js\nb\n```';
    expect(TranscriptNormalizer.clean(two, preserveProse: true), two);
    // A plain wrapper is still removed, as before.
    expect(TranscriptNormalizer.clean('```\nhello\n```'), 'hello');
  });
}
