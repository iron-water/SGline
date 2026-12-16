import 'dart:io';

import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/core/model/note.dart';
import 'package:sgline/core/model/block.dart';
import 'package:sgline/core/model/page.dart';
import 'package:sgline/core/model/stroke.dart';
import 'package:sgline/core/vault/vault.dart';
import 'package:sgline/features/editor/canvas_block_overlay.dart';
import 'package:sgline/features/editor/editor_controller.dart';
import 'package:sgline/features/settings/app_settings.dart';
import 'package:sgline/features/settings/settings_controller.dart';
import 'package:sgline/ink/render/ink_canvas.dart';
import 'package:sgline/ink/input/editor_tool.dart';

class _Editor extends EditorController {
  _Editor(this.doc, this.vault) : super('test');
  final NoteDoc doc;
  final Vault vault;
  @override
  Future<EditorState> build() async => EditorState(doc: doc, vault: vault);
}

class _Settings extends SettingsController {
  @override
  Future<AppSettings> build() async => const AppSettings();
}

// Each color read in the paint pass represents one saved stroke being drawn.
// Instrument the fixture, not the production pointer/paint loop.
class _CountedStroke extends InkStroke {
  _CountedStroke(int i)
    : super(
        id: 'saved-$i',
        brush: BrushKind.pen,
        color: '#222222',
        style: const StrokeStyle(),
        points: [
          for (var j = 0; j < 16; j++)
            InkPoint(40.0 + (i % 24) * 21 + j, 80.0 + (i ~/ 24) * 28 + j % 3),
        ],
      );

  static int draws = 0;
  @override
  String get color {
    draws++;
    return super.color;
  }
}

class _CountedPage extends NotePage {
  _CountedPage(int i, this.onRead) : super(id: 'p$i', strokes: const []);
  final VoidCallback onRead;
  @override
  String get id {
    onRead();
    return super.id;
  }
}

void main() {
  late ProviderContainer container;
  late Directory temp;
  late _Editor editor;
  late GlobalKey<InkCanvasState> canvasKey;
  late ProviderSubscription<AsyncValue<EditorState>> subscription;
  var editedBlocks = 0;

  Future<void> setup(
    WidgetTester tester, {
    Size size = const Size(1200, 900),
    List<InkStroke> strokes = const [],
    List<NoteBlock> blocks = const [],
    List<NotePage>? pages,
  }) async {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(
          const MethodChannel('sgline/stylus_buttons'),
          (_) async => null,
        );
    await tester.binding.setSurfaceSize(size);
    temp = Directory.systemTemp.createTempSync('canvas_regression_');
    final now = DateTime.utc(2026);
    editor = _Editor(
      NoteDoc(
        id: 'n',
        title: 'test',
        created: now,
        updated: now,
        relativePath: 'test',
        pages: pages ?? [NotePage(id: 'p', strokes: strokes)],
        blocks: blocks,
      ),
      Vault(temp),
    );
    container = ProviderContainer(
      overrides: [
        // ignore: deprecated_member_use
        editorProvider.overrideWith(() => editor),
        settingsProvider.overrideWith(() => _Settings()),
      ],
    );
    subscription = container.listen(editorProvider('test'), (_, _) {});
    await container.read(editorProvider('test').future);
    canvasKey = GlobalKey<InkCanvasState>();
    await tester.pumpWidget(
      UncontrolledProviderScope(
        container: container,
        child: MaterialApp(
          home: Scaffold(
            body: Consumer(
              builder: (context, ref, _) {
                ref.watch(editorProvider('test'));
                return RepaintBoundary(
                  key: const ValueKey('canvas-pixels'),
                  child: EditorCanvas(
                    canvasKey: canvasKey,
                    controller: editor,
                    onRequestBlock: (_) {},
                    onEditBlock: (_) => editedBlocks++,
                    onSelectionChanged: (_) {},
                    onStylusRingRequested: (_) {},
                    onStylusRingDismissed: () {},
                    menuOpen: false,
                  ),
                );
              },
            ),
          ),
        ),
      ),
    );
    await tester.pumpAndSettle();
  }

  Future<void> cleanup(WidgetTester tester) async {
    await tester.pump(const Duration(seconds: 2));
    await tester.pumpWidget(const SizedBox());
    subscription.close();
    container.dispose();
    await tester.binding.setSurfaceSize(null);
    if (temp.existsSync()) temp.deleteSync(recursive: true);
  }

  testWidgets('overview zoom does not rescan the notebook grid', (
    tester,
  ) async {
    var pageReads = 0;
    final pages = List.generate(128, (i) => _CountedPage(i, () => pageReads++));
    await setup(tester, pages: pages);
    final fingers = <TestGesture>[];
    for (var i = 0; i < 3; i++) {
      fingers.add(await tester.startGesture(Offset(400.0 + i * 80, 450)));
    }
    for (final finger in fingers) {
      await finger.up();
    }
    await tester.pumpAndSettle();
    expect(canvasKey.currentState!.inOverview, isTrue);
    pageReads = 0;
    for (var i = 0; i < 12; i++) {
      canvasKey.currentState!.zoomBy(1.01);
      await tester.pump();
    }
    final reads = pageReads;
    debugPrint('128-page overview / page id reads over 12 zoom frames: $reads');
    await cleanup(tester);
    expect(reads, lessThan(128));
  });

  testWidgets('dense sheet retains saved ink during writing and zoom', (
    tester,
  ) async {
    await setup(tester, strokes: List.generate(512, _CountedStroke.new));
    expect(_CountedStroke.draws, greaterThanOrEqualTo(512));
    final canvas = canvasKey.currentState!;
    _CountedStroke.draws = 0;
    final pen = await tester.startGesture(
      canvas.viewport.toScreen(const Offset(100, 140)),
      kind: PointerDeviceKind.stylus,
    );
    for (var i = 0; i < 96; i++) {
      await pen.moveBy(const Offset(2, 1));
      if (i % 4 == 3) await tester.pump();
    }
    final writing = _CountedStroke.draws;
    _CountedStroke.draws = 0;
    await pen.up();
    await tester.pump();
    final commit = _CountedStroke.draws;
    expect(editor.current!.page.strokes, hasLength(513));
    _CountedStroke.draws = 0;
    for (var i = 0; i < 12; i++) {
      canvas.zoomBy(1.01);
      await tester.pump();
    }
    final zooming = _CountedStroke.draws;
    debugPrint(
      'dense sheet / saved stroke draws: writing=$writing commit=$commit zoom=$zooming',
    );
    await cleanup(tester);
    expect(writing, 0);
    expect(commit, lessThan(512));
    expect(zooming, 0);
  });

  testWidgets('touch while stylus is down does not cancel stroke', (
    tester,
  ) async {
    await setup(tester);
    final pen = await tester.startGesture(
      const Offset(400, 300),
      kind: PointerDeviceKind.stylus,
      pointer: 1,
    );
    await pen.moveBy(const Offset(30, 10));
    final palm = await tester.startGesture(
      const Offset(500, 400),
      kind: PointerDeviceKind.touch,
      pointer: 2,
    );
    await palm.moveBy(const Offset(20, 0));
    await palm.up();
    await pen.moveBy(const Offset(30, 10));
    await pen.up();
    expect(editor.current!.page.strokes, hasLength(1));
    expect(
      editor.current!.page.strokes.single.points.length,
      greaterThanOrEqualTo(3),
    );
    await cleanup(tester);
  });

  testWidgets('small drag or cancelled edge pull never adds a page', (
    tester,
  ) async {
    await setup(tester);
    final small = await tester.startGesture(
      const Offset(600, 450),
      kind: PointerDeviceKind.touch,
    );
    await small.moveBy(const Offset(35, 0));
    await small.up();
    await tester.pump();
    expect(editor.current!.doc.pages, hasLength(1));
    final cancelled = await tester.startGesture(
      const Offset(600, 450),
      kind: PointerDeviceKind.touch,
    );
    await cancelled.moveBy(const Offset(150, 0));
    await cancelled.cancel();
    await tester.pump();
    expect(editor.current!.doc.pages, hasLength(1));
    await cleanup(tester);
  });

  testWidgets('zoomed block hit testing follows its painted screen bounds', (
    tester,
  ) async {
    editedBlocks = 0;
    await setup(
      tester,
      blocks: [
        TextBlock(
          id: 'right',
          page: 1,
          rect: const BlockRect(420, 70, 100, 50),
          markdown: 'Tap here',
        ),
      ],
    );
    canvasKey.currentState!.zoomBy(1.5);
    canvasKey.currentState!.revealRect(const Rect.fromLTWH(420, 70, 100, 50));
    await tester.pumpAndSettle();
    final point = canvasKey.currentState!.viewport.toScreen(
      const Offset(460, 80),
    );
    expect(
      point.dx,
      greaterThan(a4Width + canvasKey.currentState!.viewport.offset.dx),
    );
    await tester.tapAt(point);
    await tester.pump();
    expect(editedBlocks, 1);
    expect(editor.current!.doc.pages, hasLength(1));
    await cleanup(tester);
  });

  for (final direction in [
    const Offset(-160, 0),
    const Offset(160, 0),
    const Offset(0, -160),
    const Offset(0, 160),
  ]) {
    testWidgets(
      'explicit edge pull $direction adds exactly one sheet on release',
      (tester) async {
        await setup(tester);
        final finger = await tester.startGesture(
          const Offset(600, 450),
          kind: PointerDeviceKind.touch,
        );
        await finger.moveBy(direction / 2);
        await finger.moveBy(direction / 2);
        await tester.pump();
        expect(editor.current!.doc.pages, hasLength(1));
        await finger.up();
        await tester.pumpAndSettle();
        expect(editor.current!.doc.pages, hasLength(2));
        expect(
          editor.pagePosition(editor.current!.page),
          direction.dx != 0
              ? (x: direction.dx < 0 ? 1 : -1, y: 0)
              : (x: 0, y: direction.dy < 0 ? 1 : -1),
        );
        expect(editor.current!.page.width, a4Width);
        expect(editor.current!.page.height, a4Height);
        await cleanup(tester);
      },
    );
  }

  testWidgets(
    'two-finger zoom remains continuous after release and adds no page',
    (tester) async {
      await setup(tester);
      final initial = canvasKey.currentState!.viewport.scale;
      final a = await tester.startGesture(
        const Offset(500, 450),
        pointer: 11,
        kind: PointerDeviceKind.touch,
      );
      final b = await tester.startGesture(
        const Offset(700, 450),
        pointer: 12,
        kind: PointerDeviceKind.touch,
      );
      await a.moveBy(const Offset(-37, 0));
      await b.moveBy(const Offset(37, 0));
      await tester.pump();
      final during = canvasKey.currentState!.viewport.scale;
      expect(during, greaterThan(initial));
      await a.up();
      await b.up();
      await tester.pumpAndSettle();
      expect(canvasKey.currentState!.viewport.scale, closeTo(during, .00001));
      expect(editor.current!.doc.pages, hasLength(1));
      await cleanup(tester);
    },
  );

  testWidgets(
    'three-finger overview zoom is continuous, read-only, and tap returns',
    (tester) async {
      await setup(tester);
      final a = await tester.startGesture(
        const Offset(500, 400),
        pointer: 21,
        kind: PointerDeviceKind.touch,
      );
      final b = await tester.startGesture(
        const Offset(700, 400),
        pointer: 22,
        kind: PointerDeviceKind.touch,
      );
      final c = await tester.startGesture(
        const Offset(600, 550),
        pointer: 23,
        kind: PointerDeviceKind.touch,
      );
      await a.moveBy(const Offset(20, 15));
      await b.moveBy(const Offset(-20, 15));
      await c.moveBy(const Offset(0, -30));
      await tester.pump();
      expect(canvasKey.currentState!.inOverview, isTrue);
      final scale = canvasKey.currentState!.viewport.scale;
      expect(scale, lessThan(1));
      await a.up();
      await b.up();
      await c.up();
      await tester.pumpAndSettle();
      expect(canvasKey.currentState!.viewport.scale, closeTo(scale, .00001));
      expect(editor.current!.doc.pages, hasLength(1));
      final pageCenter = canvasKey.currentState!.viewport.toScreen(
        const Offset(a4Width / 2, a4Height / 2),
      );
      final pen = await tester.startGesture(
        pageCenter,
        kind: PointerDeviceKind.stylus,
      );
      await pen.moveBy(const Offset(20, 10));
      await pen.up();
      await tester.pump();
      expect(editor.current!.page.strokes, isEmpty);
      await tester.tapAt(pageCenter);
      await tester.pumpAndSettle();
      expect(canvasKey.currentState!.inOverview, isFalse);
      expect(editor.current!.doc.pages, hasLength(1));
      await cleanup(tester);
    },
  );

  testWidgets(
    'pen cannot start outside A4 or expand it when leaving the edge',
    (tester) async {
      await setup(tester);
      final view = canvasKey.currentState!.viewport;
      final outside = await tester.startGesture(
        view.toScreen(const Offset(-30, 100)),
        kind: PointerDeviceKind.stylus,
      );
      await outside.moveBy(const Offset(25, 0));
      await outside.up();
      await tester.pump();
      expect(editor.current!.page.strokes, isEmpty);
      final inside = await tester.startGesture(
        view.toScreen(const Offset(a4Width - 20, 100)),
        kind: PointerDeviceKind.stylus,
      );
      await inside.moveBy(Offset(70 * view.scale, 0));
      await inside.up();
      await tester.pump();
      expect(editor.current!.page.strokes, hasLength(1));
      expect(
        editor.current!.page.strokes.single.points.every(
          (p) => p.x >= 0 && p.x <= a4Width && p.y >= 0 && p.y <= a4Height,
        ),
        isTrue,
      );
      expect(editor.current!.page.width, a4Width);
      expect(editor.current!.page.height, a4Height);
      await cleanup(tester);
    },
  );

  testWidgets('lasso can select another region after a selection', (
    tester,
  ) async {
    final strokes = [
      for (final p in [const Offset(100, 100), const Offset(300, 300)])
        InkStroke(
          id: '${p.dx}',
          brush: BrushKind.pen,
          color: '#000000',
          style: const StrokeStyle(),
          points: [InkPoint(p.dx, p.dy), InkPoint(p.dx + 20, p.dy + 20)],
        ),
    ];
    await setup(tester, strokes: strokes);
    editor.setTool(EditorTool.lasso);
    await tester.pump();
    Future<void> select(Offset p) async {
      final view = canvasKey.currentState!.viewport;
      final g = await tester.startGesture(
        view.toScreen(p + const Offset(-15, -15)),
        kind: PointerDeviceKind.stylus,
      );
      for (final d in [
        const Offset(50, 0),
        const Offset(0, 50),
        const Offset(-50, 0),
        const Offset(0, -50),
      ]) {
        await g.moveBy(d * view.scale);
      }
      await g.up();
      await tester.pump();
    }

    await select(const Offset(100, 100));
    expect(editor.current!.selectedStrokeIds, {'100.0'});
    await select(const Offset(300, 300));
    expect(editor.current!.selectedStrokeIds, {'300.0'});
    await cleanup(tester);
  });

  for (final delta in [const Offset(-500, 0), const Offset(100, 0)]) {
    testWidgets('lasso move $delta is bounded and undo preserves sheet', (
      tester,
    ) async {
      final stroke = InkStroke(
        id: 's',
        brush: BrushKind.pen,
        color: '#000000',
        style: const StrokeStyle(),
        points: const [InkPoint(250, 250), InkPoint(270, 270)],
      );
      await setup(tester, strokes: [stroke]);
      editor.setTool(EditorTool.lasso);
      await tester.pump();
      final view = canvasKey.currentState!.viewport;
      final lasso = await tester.startGesture(
        view.toScreen(const Offset(230, 230)),
        kind: PointerDeviceKind.stylus,
      );
      for (final d in [
        const Offset(60, 0),
        const Offset(0, 60),
        const Offset(-60, 0),
        const Offset(0, -60),
      ]) {
        await lasso.moveBy(d * view.scale);
      }
      await lasso.up();
      await tester.pump();
      expect(editor.current!.selectedStrokeIds, {'s'});
      final original = editor.current!.page;
      final drag = await tester.startGesture(
        view.toScreen(const Offset(260, 260)),
        kind: PointerDeviceKind.stylus,
      );
      for (var i = 0; i < 4; i++) {
        await drag.moveBy(delta * view.scale / 4);
        await tester.pump();
      }
      await drag.up();
      await tester.pump();
      final moved = editor.current!.page;
      expect(moved.width, a4Width);
      expect(moved.height, a4Height);
      if (delta.dx > 0) {
        expect(moved.strokes.single.points, isNot(stroke.points));
        editor.undo();
      } else {
        expect(moved.strokes.single.points, stroke.points);
      }
      expect(editor.current!.page.width, original.width);
      expect(editor.current!.page.height, original.height);
      expect(editor.current!.page.strokes.single.points, stroke.points);
      expect(editor.canUndo, isFalse);
      await cleanup(tester);
    });
  }

  testWidgets('cancelling a lasso drag leaves original document unchanged', (
    tester,
  ) async {
    final stroke = InkStroke(
      id: 's',
      brush: BrushKind.pen,
      color: '#000000',
      style: const StrokeStyle(),
      points: const [InkPoint(250, 250), InkPoint(270, 270)],
    );
    await setup(tester, strokes: [stroke]);
    editor.setTool(EditorTool.lasso);
    await tester.pump();
    final view = canvasKey.currentState!.viewport;
    final lasso = await tester.startGesture(
      view.toScreen(const Offset(230, 230)),
      kind: PointerDeviceKind.stylus,
    );
    for (final d in [
      const Offset(60, 0),
      const Offset(0, 60),
      const Offset(-60, 0),
      const Offset(0, -60),
    ]) {
      await lasso.moveBy(d * view.scale);
    }
    await lasso.up();
    await tester.pump();
    final drag = await tester.startGesture(
      view.toScreen(const Offset(260, 260)),
      kind: PointerDeviceKind.stylus,
    );
    await drag.moveBy(const Offset(100, 100));
    await tester.pump();
    await drag.cancel();
    await tester.pump();
    expect(editor.current!.page.strokes.single.points, stroke.points);
    expect(editor.canUndo, isFalse);
    await cleanup(tester);
  });
}
