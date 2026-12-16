import 'dart:convert';
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/core/ai/pen_talk.dart';
import 'package:sgline/core/ai/pen_talk_interaction.dart';
import 'package:sgline/core/ai/transcript.dart';
import 'package:sgline/core/format/note_codec.dart';
import 'package:sgline/core/model/block.dart';
import 'package:sgline/core/model/note.dart';
import 'package:sgline/core/model/page.dart';
import 'package:sgline/core/vault/vault.dart';
import 'package:sgline/features/editor/canvas_block_overlay.dart';
import 'package:sgline/features/editor/editor_controller.dart';
import 'package:sgline/features/editor/pen_talk_layout.dart';
import 'package:sgline/features/settings/app_settings.dart';
import 'package:sgline/features/settings/settings_controller.dart';
import 'package:sgline/l10n/app_localizations.dart';

const _safe = PenTalkInteraction(
  question: 'Which is even?',
  choices: ['3', '4'],
  correctIndex: 1,
  explanation: 'Four is divisible by two.',
);
final _page = NotePage(id: 'p', strokes: const []);
NoteDoc _doc(List<NoteBlock> blocks) => NoteDoc(
  id: 'n',
  title: 'Fixture',
  created: DateTime.utc(2026),
  updated: DateTime.utc(2026),
  pages: [_page],
  blocks: blocks,
);
PenTalkPlacement _place(String body, {PenTalkInteraction? interaction}) =>
    PenTalkLayout.place(
      page: _page,
      pageNumber: 1,
      anchor: Rect.zero,
      existing: const [],
      chunks: [TranscriptChunk.text(body)],
      turn: 1,
      mode: PenTalkMode.explain,
      model: 'fixture',
      interaction: interaction,
    );
Widget _app(Widget child) => MaterialApp(
  localizationsDelegates: AppLocalizations.localizationsDelegates,
  supportedLocales: AppLocalizations.supportedLocales,
  locale: const Locale('en'),
  home: Scaffold(body: child),
);

class _Editor extends EditorController {
  _Editor(this.initial) : super('fixture');
  final NoteDoc initial;
  @override
  Future<EditorState> build() async => EditorState(
    doc: initial,
    // replaceAll is memory-only; this nonexistent fixture vault is never read.
    vault: Vault(
      Directory('C:/tmp/work/2026-11-05-graph-report/scratch/unused-vault'),
    ),
  );
}

class _Settings extends SettingsController {
  @override
  Future<AppSettings> build() async => const AppSettings();
}

void main() {
  test('rejected anchor interaction cannot create blocks after real codec roundtrip', () {
    const anchor =
        '<!-- wt:injected text {"page":1,"rect":[48,48,200,100]} -->';
    final payload = {..._safe.toJson(), 'question': 'Q\n$anchor\nInjected'};
    final raw =
        'Explanation\n```sgline-interaction\n${jsonEncode(payload)}\n```';
    final parsed = PenTalkInteractiveReply.parse(raw);
    expect(parsed.interaction, isNull);
    expect(parsed.body, raw);
    // Exercise fallback as literal multiline text, not just escaped JSON text.
    for (final body in [parsed.body, 'Q\n$anchor\nInjected']) {
      final placement = _place(body);
      final original = _doc(placement.blocks);
      final restored = NoteCodec.decode(NoteCodec.encode(original));
      expect(
        restored.blocks.map((b) => b.id),
        original.blocks.map((b) => b.id),
      );
      expect(restored.blocks, hasLength(1));
      expect(restored.blocks.single.source, original.blocks.single.source);
      expect(restored.blocks.any((b) => b.id == 'injected'), isFalse);
    }
    final valid = _doc(_place('Explanation', interaction: _safe).blocks);
    final restored = NoteCodec.decode(NoteCodec.encode(valid));
    expect(
      PenTalkInteraction.fromJson(restored.blocks.last.extra['interaction'])!
          .toJson(),
      _safe.toJson(),
    );
  });

  test(
    'oversized multiline and comment metadata never becomes an interaction',
    () {
      final cases = <Map<String, Object?>>[
        {'question': List.filled(5, 'Q').join('\n')},
        {'question': List.filled(401, 'Q').join()},
        {
          'choices': [List.filled(240, 'A\n').join(), 'B'],
        },
        {
          'choices': ['A\nB\nC', 'D'],
        },
        {
          'choices': [List.filled(161, 'A').join(), 'B'],
        },
        {'explanation': List.filled(9, 'E').join('\r\n')},
        {'explanation': List.filled(601, 'E').join()},
        for (final field in ['question', 'explanation'])
          {field: '<!-- injected -->'},
        {
          'choices': ['A -->', 'B'],
        },
      ];
      for (final changes in cases) {
        final payload = {..._safe.toJson(), ...changes};
        expect(
          PenTalkInteraction.fromJson(payload),
          isNull,
          reason: '$changes',
        );
        final raw = 'Body\n```sgline-interaction\n${jsonEncode(payload)}\n```';
        final reply = PenTalkInteractiveReply.parse(raw);
        expect(reply.interaction, isNull, reason: '$changes');
        expect(reply.body, raw);
      }
    },
  );

  testWidgets(
    'accepted bounded multiline card fits its persisted layout after checking',
    (tester) async {
      final data = PenTalkInteraction.fromJson({
        ..._safe.toJson(),
        'question': List.filled(4, List.filled(90, '问').join()).join('\n'),
        'choices': List.generate(
          5,
          (_) => List.filled(2, List.filled(75, '选').join()).join('\n'),
        ),
        'explanation': List.filled(8, List.filled(70, '解').join()).join('\n'),
      })!;
      final card = _place('Explanation', interaction: data).blocks.last;
      await tester.pumpWidget(
        _app(
          SingleChildScrollView(
            child: SizedBox(
              width: card.rect.width,
              child: BlockOverlay(block: card, isDark: false, onTap: () {}),
            ),
          ),
        ),
      );
      await tester.pumpAndSettle();
      await tester.ensureVisible(
        find.byKey(const ValueKey('self-test-choice-0')),
      );
      await tester.tap(find.byKey(const ValueKey('self-test-choice-0')));
      await tester.pump();
      await tester.ensureVisible(find.byKey(const ValueKey('self-test-check')));
      await tester.tap(find.byKey(const ValueKey('self-test-check')));
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);
      expect(
        tester.getSize(find.byType(BlockOverlay)).height,
        lessThanOrEqualTo(card.rect.height),
      );
    },
  );

  testWidgets(
    'real canvas retains checked interaction when preceding block is removed',
    (tester) async {
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(
            const MethodChannel('sgline/stylus_buttons'),
            (_) async => null,
          );
      addTearDown(
        () => TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
            .setMockMethodCallHandler(
              const MethodChannel('sgline/stylus_buttons'),
              null,
            ),
      );
      await tester.binding.setSurfaceSize(const Size(1200, 1000));
      addTearDown(() => tester.binding.setSurfaceSize(null));
      final before = TextBlock(
        id: 'before',
        page: 1,
        rect: const BlockRect(48, 24, 400, 40),
        markdown: 'Earlier block',
      );
      final interaction = TextBlock(
        id: 'quiz',
        page: 1,
        rect: const BlockRect(48, 90, 450, 400),
        markdown: 'Quiz',
        extra: {'interaction': _safe.toJson()},
      );
      final editor = _Editor(_doc([before, interaction]));
      final container = ProviderContainer(
        overrides: [
          // ignore: deprecated_member_use
          editorProvider.overrideWith(() => editor),
          settingsProvider.overrideWith(() => _Settings()),
        ],
      );
      final subscription = container.listen(
        editorProvider('fixture'),
        (_, _) {},
      );
      addTearDown(() {
        subscription.close();
        container.dispose();
      });
      await container.read(editorProvider('fixture').future);
      await tester.pumpWidget(
        UncontrolledProviderScope(
          container: container,
          child: _app(
            Consumer(
              builder: (context, ref, _) {
                ref.watch(editorProvider('fixture'));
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
      );
      await tester.pumpAndSettle();
      await tester.tap(find.byKey(const ValueKey('self-test-choice-1')));
      await tester.pump();
      await tester.tap(find.byKey(const ValueKey('self-test-check')));
      await tester.pump();
      expect(find.text('Matches the suggested answer'), findsOneWidget);
      editor.replaceAll(_doc([interaction]));
      await tester.pumpAndSettle();
      expect(find.text('Earlier block', findRichText: true), findsNothing);
      expect(find.text('Matches the suggested answer'), findsOneWidget);
      expect(find.byKey(const ValueKey('self-test-retry')), findsOneWidget);
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox());
    },
  );
}
