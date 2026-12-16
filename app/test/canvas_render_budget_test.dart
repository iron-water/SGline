import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/core/model/block.dart';
import 'package:sgline/core/model/note.dart';
import 'package:sgline/core/model/page.dart';
import 'package:sgline/core/vault/vault.dart';
import 'package:sgline/features/editor/canvas_block_overlay.dart';
import 'package:sgline/features/editor/editor_controller.dart';
import 'package:sgline/features/editor/math_block_view.dart';
import 'package:sgline/features/editor/pen_talk_interaction_view.dart';
import 'package:sgline/features/settings/app_settings.dart';
import 'package:sgline/features/settings/settings_controller.dart';
import 'package:sgline/ink/render/ink_canvas.dart';
import 'package:sgline/l10n/app_localizations.dart';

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

void main() {
  testWidgets('culled interaction restores checked state on return', (
    tester,
  ) async {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(
          const MethodChannel('sgline/stylus_buttons'),
          (_) async => null,
        );
    await tester.binding.setSurfaceSize(const Size(1000, 900));
    final temp = Directory.systemTemp.createTempSync(
      'canvas_interaction_budget_',
    );
    final now = DateTime.utc(2026);
    final editor = _Editor(
      NoteDoc(
        id: 'unique-note',
        title: 'test',
        created: now,
        updated: now,
        relativePath: 'test',
        pages: [NotePage(id: 'p1', strokes: [])],
        blocks: [
          TextBlock(
            id: 'q',
            page: 1,
            rect: const BlockRect(50, 50, 300, 220),
            markdown: 'question',
            extra: {
              'interaction': {
                'type': 'self_test',
                'question': 'Choose',
                'choices': ['A', 'B'],
                'correctIndex': 1,
                'explanation': 'Because',
              },
            },
          ),
        ],
      ),
      Vault(temp),
    );
    final container = ProviderContainer(
      overrides: [
        // ignore: deprecated_member_use
        editorProvider.overrideWith(() => editor),
        settingsProvider.overrideWith(() => _Settings()),
      ],
    );
    final sub = container.listen(editorProvider('test'), (_, _) {});
    await container.read(editorProvider('test').future);
    final canvasKey = GlobalKey<InkCanvasState>();
    await tester.pumpWidget(
      UncontrolledProviderScope(
        container: container,
        child: MaterialApp(
          localizationsDelegates: AppLocalizations.localizationsDelegates,
          supportedLocales: AppLocalizations.supportedLocales,
          home: Scaffold(
            body: Consumer(
              builder: (context, ref, _) {
                ref.watch(editorProvider('test'));
                return EditorCanvas(
                  canvasKey: canvasKey,
                  controller: editor,
                  onRequestBlock: (_) {},
                  onEditBlock: (_) {},
                  onSelectionChanged: (_) {},
                  onStylusRingRequested: (_) {},
                  onStylusRingDismissed: () {},
                  menuOpen: false,
                );
              },
            ),
          ),
        ),
      ),
    );
    await tester.pumpAndSettle();
    canvasKey.currentState!.zoomBy(3);
    canvasKey.currentState!.revealRect(const Rect.fromLTWH(50, 50, 300, 220));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const ValueKey('self-test-choice-1')));
    await tester.pump();
    await tester.tap(find.byKey(const ValueKey('self-test-check')));
    await tester.pump();
    expect(find.byKey(const ValueKey('self-test-retry')), findsOneWidget);
    canvasKey.currentState!.revealRect(const Rect.fromLTWH(100, 800, 50, 20));
    await tester.pumpAndSettle();
    expect(find.byType(PenTalkInteractionView), findsNothing);
    canvasKey.currentState!.revealRect(const Rect.fromLTWH(50, 50, 300, 220));
    await tester.pumpAndSettle();
    expect(find.byType(PenTalkInteractionView), findsOneWidget);
    expect(find.byKey(const ValueKey('self-test-retry')), findsOneWidget);
    expect(find.text('Because', findRichText: true), findsOneWidget);
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const SizedBox());
    sub.close();
    container.dispose();
    await tester.binding.setSurfaceSize(null);
    temp.deleteSync(recursive: true);
  });

  testWidgets('canvas creates only visible current-page math widgets', (
    tester,
  ) async {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(
          const MethodChannel('sgline/stylus_buttons'),
          (_) async => null,
        );
    await tester.binding.setSurfaceSize(const Size(1000, 900));
    final temp = Directory.systemTemp.createTempSync('canvas_budget_');
    final now = DateTime.utc(2026);
    final blocks = <NoteBlock>[
      MathBlock(
        id: 'visible',
        page: 1,
        rect: const BlockRect(50, 50, 300, 50),
        latex: 'x=1',
      ),
      for (var i = 0; i < 250; i++)
        MathBlock(
          id: 'off-$i',
          page: 1,
          rect: BlockRect(50, 5000 + i * 60, 300, 40),
          latex: 'x=$i',
        ),
      for (var i = 0; i < 250; i++)
        MathBlock(
          id: 'other-$i',
          page: 2,
          rect: const BlockRect(50, 50, 300, 40),
          latex: 'y=$i',
        ),
    ];
    final editor = _Editor(
      NoteDoc(
        id: 'n',
        title: 'budget',
        created: now,
        updated: now,
        relativePath: 'test',
        pages: [
          NotePage(id: 'p1', strokes: []),
          NotePage(id: 'p2', strokes: []),
        ],
        blocks: blocks,
      ),
      Vault(temp),
    );
    final container = ProviderContainer(
      overrides: [
        // ignore: deprecated_member_use
        editorProvider.overrideWith(() => editor),
        settingsProvider.overrideWith(() => _Settings()),
      ],
    );
    final sub = container.listen(editorProvider('test'), (_, _) {});
    await container.read(editorProvider('test').future);
    await tester.pumpWidget(
      UncontrolledProviderScope(
        container: container,
        child: MaterialApp(
          home: Scaffold(
            body: Consumer(
              builder: (context, ref, _) {
                ref.watch(editorProvider('test'));
                return EditorCanvas(
                  controller: editor,
                  onRequestBlock: (_) {},
                  onEditBlock: (_) {},
                  onSelectionChanged: (_) {},
                  onStylusRingRequested: (_) {},
                  onStylusRingDismissed: () {},
                  menuOpen: false,
                );
              },
            ),
          ),
        ),
      ),
    );
    await tester.pumpAndSettle();
    expect(find.byType(MathRender), findsOneWidget);
    expect(tester.widget<MathRender>(find.byType(MathRender)).latex, 'x=1');
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const SizedBox());
    sub.close();
    container.dispose();
    await tester.binding.setSurfaceSize(null);
    temp.deleteSync(recursive: true);
  });
}
