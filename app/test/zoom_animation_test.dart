import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/core/model/block.dart';
import 'package:sgline/core/model/ids.dart';
import 'package:sgline/core/model/note.dart';
import 'package:sgline/core/model/page.dart';
import 'package:sgline/core/vault/vault.dart';
import 'package:sgline/features/editor/editor_controller.dart';
import 'package:sgline/ink/render/ink_canvas.dart';
import 'package:sgline/l10n/app_localizations.dart';

/// Reproduces the "canvas collapsed to a single dot" regression: the zoom
/// animation used to write a stale target back into the viewport on every
/// rebuild, even while idle.
void main() {
  testWidgets('the canvas keeps a sane viewport across rebuilds', (
    tester,
  ) async {
    await tester.binding.setSurfaceSize(const Size(1200, 900));
    addTearDown(() => tester.binding.setSurfaceSize(null));

    final page = NotePage(id: Ids.next(), strokes: const []);
    final doc = NoteDoc(
      id: 'n',
      title: 't',
      created: DateTime.utc(2026),
      updated: DateTime.utc(2026),
      pages: [page],
      blocks: const <NoteBlock>[],
    );

    final temp = Directory.systemTemp.createTempSync('sgline_zoom_');
    addTearDown(() => temp.deleteSync(recursive: true));
    final controller = _StubEditor(doc, Vault(temp));
    final key = GlobalKey<InkCanvasState>();

    await tester.pumpWidget(
      ProviderScope(
        // A real provider instance keeps Riverpod's notifier state initialised;
        // overriding the factory avoids touching the vault on disk.
        overrides: [
          // ignore: deprecated_member_use
          editorProvider.overrideWith(() => controller),
        ],
        child: MaterialApp(
          localizationsDelegates: const [AppLocalizations.delegate],
          supportedLocales: AppLocalizations.supportedLocales,
          home: Scaffold(
            body: InkCanvas(
              key: key,
              controller: controller,
              onRequestBlock: (_) {},
              onEditBlock: (_) {},
              onSelectionChanged: (_) {},
              onStylusRingRequested: (_) {},
              onStylusRingDismissed: () {},
              menuOpen: false,
            ),
          ),
        ),
      ),
    );
    await tester.pumpAndSettle();

    final fitted = key.currentState!.viewport.scale;
    expect(
      fitted,
      greaterThan(0.2),
      reason: 'opening a note must fit the sheet',
    );

    // Several rebuilds with no gesture must not drift the zoom.
    for (var i = 0; i < 5; i++) {
      await tester.pump(const Duration(milliseconds: 100));
      await tester.pumpAndSettle();
    }
    expect(
      key.currentState!.viewport.scale,
      closeTo(fitted, 0.001),
      reason: 'an idle canvas must not rescale itself',
    );
  });
}

class _StubEditor extends EditorController {
  _StubEditor(this.doc, this.vault) : super('note');

  final NoteDoc doc;
  final Vault vault;

  @override
  Future<EditorState> build() async => EditorState(doc: doc, vault: vault);
}
