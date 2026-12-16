import 'dart:io';
import 'dart:typed_data';

import 'package:archive/archive.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:path/path.dart' as p;
import 'package:sgline/core/ai/answer_blocks.dart';
import 'package:sgline/core/ai/pen_talk.dart';
import 'package:sgline/core/ai/transcript.dart';
import 'package:sgline/core/compute/answer_ui.dart';
import 'package:sgline/core/compute/js_sandbox.dart';
import 'package:sgline/core/format/note_codec.dart';
import 'package:sgline/core/history/note_history.dart';
import 'package:sgline/core/model/block.dart';
import 'package:sgline/core/model/note.dart';
import 'package:sgline/core/model/page.dart';
import 'package:sgline/core/model/stroke.dart';
import 'package:sgline/core/vault/vault.dart';
import 'package:sgline/features/editor/answer_components.dart';
import 'package:sgline/features/editor/compute_scope.dart';
import 'package:sgline/features/editor/pen_talk_layout.dart';

InkStroke _stroke(String id, double x) => InkStroke(
  id: id,
  brush: BrushKind.pen,
  color: '#1B1A17',
  style: const StrokeStyle(),
  points: [InkPoint(x, 20), InkPoint(x + 20, 40)],
);

void main() {
  test('Vault.write skips untouched pages and cleans removed page sidecars', () async {
    final dir = await Directory.systemTemp.createTemp('sgline_dirty_vault_');
    addTearDown(() => dir.delete(recursive: true));
    final vault = await Vault.create(dir);
    final p1 = NotePage(
      id: 'p1',
      inkPath: 'ink/page-p1.ink.json',
      strokes: [_stroke('s1', 10)],
    );
    final p2 = NotePage(
      id: 'p2',
      inkPath: 'ink/page-p2.ink.json',
      strokes: [_stroke('s2', 50)],
    );
    final initial = NoteDoc(
      id: 'n1',
      title: 'Dirty test',
      relativePath: 'Dirty',
      pages: [p1, p2],
      blocks: const [],
      created: DateTime.utc(2026),
      updated: DateTime.utc(2026),
    );
    final saved1 = await vault.write(initial);
    final f1 = File(p.join(dir.path, 'Dirty', 'ink', 'page-p1.ink.json'));
    final f2 = File(p.join(dir.path, 'Dirty', 'ink', 'page-p2.ink.json'));
    // Stamp page 2 with a distinct older modification time to prove it is not
    // rewritten when only page 1 changes.
    final sentinelTime = DateTime.utc(2020, 1, 2, 3, 4, 5);
    await f2.setLastModified(sentinelTime);

    final edited = saved1.replacePage(
      saved1.pages[0].copyWith(
        strokes: [...saved1.pages[0].strokes, _stroke('s3', 90)],
      ),
    );
    final saved2 = await vault.write(edited, previous: saved1);
    expect((await f2.lastModified()).toUtc(), sentinelTime);
    expect(await f1.exists(), isTrue);

    // Removing page 2 cleans up its orphaned sidecar after note.md updates.
    final removed = saved2.removePage('p2');
    await vault.write(removed, previous: saved2);
    expect(await f2.exists(), isFalse);
    final reopened = await vault.read('Dirty');
    expect(reopened.pages.map((p) => p.id), ['p1']);
    expect(reopened.pages.single.strokes, hasLength(2));
  });

  test('SnapshotBackend.restore removes newer files and rejects Zip Slip', () async {
    final root = await Directory.systemTemp.createTemp('sgline_snap_');
    addTearDown(() => root.delete(recursive: true));
    final noteDir = Directory(p.join(root.path, 'note'));
    await Directory(p.join(noteDir.path, 'ink')).create(recursive: true);
    final noteMd = File(p.join(noteDir.path, 'note.md'));
    final oldInk = File(p.join(noteDir.path, 'ink', 'p1.ink.json'));
    await noteMd.writeAsString('v1');
    await oldInk.writeAsString('{"v":1}');

    final backend = SnapshotBackend(noteDir.path);
    await backend.commit('first');
    await backend.commit('second');
    final versions = await backend.list();
    expect(versions, hasLength(2));
    final firstId = versions.firstWhere((v) => v.message == 'first').id;

    // Add a file after the first snapshot.
    final newerInk = File(p.join(noteDir.path, 'ink', 'p2.ink.json'));
    await newerInk.writeAsString('{"v":2}');
    await noteMd.writeAsString('v2');

    await backend.restore(firstId);
    expect(await noteMd.readAsString(), 'v1');
    expect(await oldInk.exists(), isTrue);
    expect(await newerInk.exists(), isFalse);

    // Craft a malicious Zip Slip archive inside .sgline-history.
    final badArchive = Archive()
      ..addFile(
        ArchiveFile(
          '../escaped.txt',
          4,
          Uint8List.fromList('evil'.codeUnits),
        ),
      );
    final badZip = File(
      p.join(noteDir.path, '.sgline', 'history', 'evil.zip'),
    );
    await badZip.writeAsBytes(ZipEncoder().encode(badArchive));
    await expectLater(
      backend.restore('evil'),
      throwsA(isA<NoteHistoryException>()),
    );
    expect(await File(p.join(root.path, 'escaped.txt')).exists(), isFalse);
  });

  testWidgets(
    'standalone slider shares variable with sibling plot in either order',
    (tester) async {
      const markdown = '''
```sgline-ui
{"type":"plot","expr":"k*x^2","x":[-2,2]}
```

```sgline-ui
{"type":"slider","var":"k","min":1,"max":5,"step":1,"value":2,"label":"k"}
```
''';
      final blocks = AnswerBlockParser.parse(markdown);
      final calls = <Map<String, Object?>>[];
      final scope = ComputeScope(
        runner: (body, inputs) async {
          calls.add(inputs);
          return const JsResult.ok({
            'series': [
              {
                'label': 'k*x**2',
                'points': [
                  [-2, 8],
                  [0, 0],
                  [2, 8],
                ],
              },
            ],
          });
        },
      );
      addTearDown(scope.dispose);
      scope.sync(blocks);
      expect(scope.variableNames, contains('k'));

      await tester.pumpWidget(
        MaterialApp(
          home: Scaffold(
            body: AnswerHost(
              scope: scope,
              child: Column(
                children: [
                  AnswerFence(lang: 'sgline-ui', content: blocks[0].content),
                  AnswerFence(lang: 'sgline-ui', content: blocks[1].content),
                ],
              ),
            ),
          ),
        ),
      );
      await tester.pumpAndSettle();
      expect(find.textContaining('sgline-ui ·'), findsNothing);
      expect(find.byType(Slider), findsOneWidget);
      expect(calls, isNotEmpty);
      expect(calls.last['k'], 2.0);

      // Direct UiSpec validation rejects unknown variables unless shared.
      final (rejected, err) = UiSpec.parse(blocks[0].content);
      expect(rejected, isNull);
      expect(err, isNotNull);
      final (accepted, err2) = UiSpec.parse(
        blocks[0].content,
        sharedVariables: const {'k'},
      );
      expect(accepted, isA<PlotSpec>());
      expect(err2, isNull);
    },
  );

  test(
    'code fences preserve JS --> syntax and ignore embedded pseudo-anchors',
    () {
      const raw = '''
Prose <!-- comment --> end.

```sgline-compute
let n = 3, sum = 0;
while (n --> 0) sum += n;
const tag = "<!-- wt:fake text {} -->";
return { sum, tag };
```''';
      final placement = PenTalkLayout.place(
        page: NotePage(id: 'p1', strokes: const []),
        pageNumber: 1,
        anchor: const Rect.fromLTWH(0, 60, 200, 20),
        existing: const [],
        chunks: [TranscriptChunk.text(raw)],
        turn: 1,
        mode: PenTalkMode.solve,
        model: 'test',
      );
      expect(placement.overflowsPage, isFalse);
      final block = placement.blocks.single as TextBlock;
      expect(block.markdown, contains('&lt;!-- comment --&gt;'));
      expect(block.markdown, contains('while (n --> 0)'));
      expect(block.markdown, contains('<!-- wt:fake text {} -->'));

      // Round-trip through NoteCodec without splitting on the fenced line.
      final doc = NoteDoc(
        id: 'n1',
        title: 'Fence roundtrip',
        pages: [NotePage(id: 'p1', strokes: const [])],
        blocks: [block],
        created: DateTime.utc(2026),
        updated: DateTime.utc(2026),
      );
      final decoded = NoteCodec.decode(NoteCodec.encode(doc));
      expect(decoded.blocks, hasLength(1));
      expect((decoded.blocks.single as TextBlock).markdown, block.markdown);
    },
  );

  test('PenTalkLayout flags overflowsPage when placement exceeds A4 height', () {
    final placement = PenTalkLayout.place(
      page: NotePage(id: 'p1', strokes: const []),
      pageNumber: 1,
      anchor: const Rect.fromLTWH(0, a4Height - 20, 200, 10),
      existing: const [],
      chunks: [TranscriptChunk.text('A reply near the bottom of an A4 sheet.')],
      turn: 1,
      mode: PenTalkMode.solve,
      model: 'test',
    );
    expect(placement.overflowsPage, isTrue);
  });

  test(
    'QuickJS error truncation stays valid UTF-8 on long Chinese messages',
    skip: !JsSandbox.isAvailable ? 'sg_js.dll not built on host' : false,
    () {
      final result = JsSandbox.runSync('throw new Error("错".repeat(260));');
      expect(result.ok, isFalse);
      expect(result.error, JsErrorKind.error);
      expect(result.message, isNotNull);
      expect(result.message!.contains('\uFFFD'), isFalse);
    },
  );
}
