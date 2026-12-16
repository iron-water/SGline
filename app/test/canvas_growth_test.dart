import 'dart:io';

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/core/model/block.dart';
import 'package:sgline/core/model/note.dart';
import 'package:sgline/core/model/page.dart';
import 'package:sgline/core/model/stroke.dart';
import 'package:sgline/core/vault/vault.dart';
import 'package:sgline/features/editor/editor_controller.dart';

/// Regression coverage for explicit finite sheets and legacy data safety.
void main() {
  late Directory temp;
  late ProviderContainer container;
  late NoteDoc doc;

  setUp(() async {
    temp = Directory.systemTemp.createTempSync('sgline_grow_');
    doc = NoteDoc(
      id: 'n',
      title: 't',
      pages: [
        NotePage(
          id: 'p',
          strokes: [
            InkStroke(
              id: 's1',
              brush: BrushKind.pen,
              color: '#1B1A17',
              style: const StrokeStyle(),
              points: const [InkPoint(10, 10), InkPoint(20, 20)],
            ),
          ],
        ),
      ],
      blocks: [
        TextBlock(
          id: 'b',
          page: 1,
          rect: const BlockRect(100, 100, 200, 80),
          markdown: 'x',
        ),
      ],
      created: DateTime.utc(2026),
      updated: DateTime.utc(2026),
    );
    final vault = Vault(temp);
    final stub = _StubEditor(doc, vault);
    container = ProviderContainer(
      overrides: [
        // ignore: deprecated_member_use
        editorProvider.overrideWith(() => stub),
      ],
    );
    await container.read(editorProvider('note').future);
  });

  tearDown(() {
    container.dispose();
    try {
      temp.deleteSync(recursive: true);
    } on FileSystemException {
      // Best effort on Windows.
    }
  });

  EditorController controller() =>
      container.read(editorProvider('note').notifier);

  test('out-of-bounds ink is clipped and never implicitly expands a sheet', () {
    final stroke = InkStroke(
      id: 'far',
      brush: BrushKind.pen,
      color: '#000000',
      style: const StrokeStyle(),
      points: const [InkPoint(0, 0), InkPoint(a4Width + 10, 100)],
    );
    final saved = controller().addStroke(stroke);
    expect(saved.points.last.x, a4Width);
    final page = controller().current!.page;
    expect(page.width, a4Width);
    expect(page.height, a4Height);
    expect(controller().current!.doc.pages, hasLength(1));
  });

  test('explicit cardinal navigation adds only the requested A4 sheet', () {
    final editor = controller();
    expect(editor.navigatePage(1, 0), isTrue);
    expect(editor.current!.doc.pages, hasLength(2));
    expect(editor.current!.page.width, a4Width);
    expect(editor.current!.page.height, a4Height);
    expect(editor.pagePosition(editor.current!.page), (x: 1, y: 0));
    expect(editor.navigatePage(-1, 0), isTrue);
    expect(editor.current!.page.id, 'p');
    expect(editor.navigatePage(0, -1, create: false), isFalse);
    expect(editor.navigatePage(1, 1), isFalse);
    expect(editor.current!.doc.pages, hasLength(2));
    editor.undo();
    expect(editor.current!.doc.pages, hasLength(1));
    expect(editor.current!.page.id, 'p');
    editor.redo();
    expect(editor.current!.doc.pages, hasLength(2));
  });

  test('new ink is bounded and rejected lasso does not damage old ink', () {
    final editor = controller();
    final stroke = InkStroke(
      id: 'outside',
      brush: BrushKind.pen,
      color: '#000000',
      style: const StrokeStyle(),
      points: const [InkPoint(-4, 10), InkPoint(a4Width + 20, a4Height + 2)],
    );
    final inserted = editor.addStroke(stroke);
    expect(inserted.points.first.x, 0);
    expect(inserted.points.last.x, a4Width);
    expect(inserted.points.last.y, a4Height);
    final page = editor.current!.page;
    final original = page.strokes.first;
    final moved = editor.replaceStrokesInBounds([
      original.translated(-50, 0),
      ...page.strokes.skip(1),
    ], 'Move selection');
    expect(moved, isFalse);
    expect(editor.current!.page.strokes.first.points, original.points);
    expect(editor.current!.page.width, a4Width);
    expect(editor.current!.doc.blocks.single.rect.x, 100);
  });

  test('answer overflow remains intact without adding or growing sheets', () {
    final editor = controller();
    final answer = TextBlock(
      id: 'answer',
      page: 1,
      rect: const BlockRect(48, 800, 400, 500),
      markdown: 'full answer',
    );
    editor.insertBlocks([answer]);
    expect(editor.current!.doc.pages, hasLength(1));
    expect(editor.current!.page.height, a4Height);
    expect(editor.current!.doc.blocks.last, same(answer));
  });

  test(
    'page grid and ink persist without merging pages on vault reopen',
    () async {
      final editor = controller();
      editor.navigatePage(1, 0);
      editor.addStroke(
        InkStroke(
          id: 's2',
          brush: BrushKind.pen,
          color: '#000000',
          style: const StrokeStyle(),
          points: const [InkPoint(30, 30)],
        ),
      );
      final vault = Vault(temp);
      final persisted = editor.current!.doc.copyWith(relativePath: 'note');
      await vault.write(persisted);
      final reopened = await vault.read('note');
      expect(reopened.pages, hasLength(2));
      expect(reopened.pages.first.strokes.single.id, 's1');
      expect(reopened.pages.last.strokes.single.id, 's2');
      expect(reopened.blocks.single.page, 1);
      expect(reopened.extra['page_grid'], isA<Map>());
      final grid = reopened.extra['page_grid'] as Map;
      expect((grid[reopened.pages.last.id] as Map)['x'], 1);
    },
  );

  test('legacy large page survives save and reopen without clipping', () async {
    final vault = Vault(temp);
    final legacy = doc.copyWith(
      relativePath: 'old',
      pages: [doc.pages.single.copyWith(width: 1800, height: 3000)],
    );
    await vault.write(legacy);
    final reopened = await vault.read('old');
    expect(reopened.pages.single.width, 1800);
    expect(reopened.pages.single.height, 3000);
    expect(
      reopened.pages.single.strokes.single.points,
      legacy.pages.single.strokes.single.points,
    );
    expect(reopened.blocks.single.rect, legacy.blocks.single.rect);
  });
}

class _StubEditor extends EditorController {
  _StubEditor(this.doc, this.vault) : super('note');

  final NoteDoc doc;
  final Vault vault;

  @override
  Future<EditorState> build() async => EditorState(doc: doc, vault: vault);
}
