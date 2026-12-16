import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:sgline/core/ai/ai_config.dart';
import 'package:sgline/core/ai/pen_talk.dart';
import 'package:sgline/core/ai/transcriber.dart';
import 'package:sgline/core/format/note_codec.dart';
import 'package:sgline/core/model/block.dart';
import 'package:sgline/core/model/note.dart';
import 'package:sgline/core/model/page.dart';
import 'package:sgline/core/vault/vault.dart';
import 'package:sgline/features/editor/editor_controller.dart';
import 'package:sgline/features/editor/editor_screen.dart';
import 'package:sgline/features/editor/pen_talk_providers.dart';
import 'package:sgline/features/settings/app_settings.dart';
import 'package:sgline/features/settings/secure_key_store.dart';
import 'package:sgline/features/settings/settings_controller.dart';
import 'package:sgline/l10n/app_localizations.dart';

const _config = AiConfig(
  providerId: 'ollama',
  baseUrl: 'http://fixture.invalid/v1',
  model: 'text-fixture',
  systemPrompt: 'You are a tutor.',
);
NoteDoc _fixture() => NoteDoc(
  id: 'note',
  title: 'Fixture',
  relativePath: 'fixture',
  created: DateTime.utc(2026),
  updated: DateTime.utc(2026),
  pages: [NotePage(id: 'page', strokes: const [])],
  blocks: [
    TextBlock(
      id: 'answer',
      page: 1,
      rect: const BlockRect(48, 80, 480, 80),
      markdown: 'Selected answer fixture',
      extra: {
        'source': 'pen-talk',
        'role': 'assistant',
        'turn': 1,
        'mode': 'explain',
        'turnStart': true,
      },
    ),
    TextBlock(
      id: 'private-page-fixture',
      page: 1,
      rect: const BlockRect(48, 600, 480, 80),
      markdown: 'Unselected page fixture',
    ),
  ],
);

class _Vault extends Vault {
  _Vault(this.doc)
    : super(
        Directory('C:/tmp/work/2026-11-05-graph-report/scratch/unused-vault'),
      );
  NoteDoc doc;
  @override
  Future<NoteDoc> read(String path) async => doc;
  @override
  Future<NoteDoc> write(NoteDoc note, {NoteDoc? previous}) async {
    doc = note;
    return note;
  }
}

class _Settings extends SettingsController {
  @override
  Future<AppSettings> build() async => const AppSettings(ai: _config);
}

class _Keys extends SecureKeyStore {
  @override
  Future<String?> read() async => null;
}

void main() {
  test('empty PNG is a string-only request and preserves bounded real question history', () async {
    Map<String, dynamic>? request;
    final session = PenTalkSession(
      transcriber: Transcriber(
        client: MockClient((r) async {
          request = jsonDecode(r.body) as Map<String, dynamic>;
          return http.Response(
            jsonEncode({
              'choices': [
                {
                  'message': {'content': 'Text answer'},
                },
              ],
            }),
            200,
            headers: {'content-type': 'application/json'},
          );
        }),
      ),
    );
    addTearDown(session.dispose);
    final blocks = [
      ..._fixture().blocks,
      TextBlock(
        id: 'q',
        page: 1,
        rect: const BlockRect(48, 200, 400, 80),
        markdown: 'Why is that?',
        extra: {'source': 'pen-talk', 'role': 'user', 'turn': 2},
      ),
    ];
    final turns = PenTalkHistory.turnsFromBlocks(blocks, page: 1);
    expect(turns.last.answer, contains('Text question: Why is that?'));
    expect(turns.last.answer, contains('No assistant answer'));
    expect(PenTalkHistory.nextTurn(blocks, page: 1), 3);
    final history = PenTalkHistory.messages(turns, maxChars: 80);
    final result = await session.run(
      config: _config,
      apiKey: '',
      png: Uint8List(0),
      prompt: 'Tutor',
      instruction: PenTalkPrompt.textFollowUp(
        'Please explain',
        language: PenTalkLanguage.en,
        detail: PenTalkDetail.concise,
      ),
      history: history,
    );
    expect(result.cleaned, 'Text answer');
    expect(result.failed, isFalse);
    expect(jsonEncode(request), isNot(contains('image_url')));
    expect((request!['messages'] as List).last['content'], isA<String>());
    expect(jsonEncode(request), contains('TEXT-ONLY'));
    expect(history.first.content, contains('Why is that?'));
  });

  test(
    'text transport cancellation and failure preserve streamed prefix',
    () async {
      final source = StreamController<List<int>>();
      final session = PenTalkSession(
        transcriber: Transcriber(
          client: MockClient.streaming(
            (r, body) async => http.StreamedResponse(
              source.stream,
              200,
              headers: {'content-type': 'text/event-stream'},
            ),
          ),
        ),
      );
      final received = Completer<void>();
      final done = session.run(
        config: _config,
        apiKey: '',
        png: Uint8List(0),
        prompt: 'Tutor',
        instruction: 'Text question',
        onDelta: (_) {
          if (!received.isCompleted) received.complete();
        },
      );
      source.add(
        utf8.encode('data: {"choices":[{"delta":{"content":"Partial"}}]}\n\n'),
      );
      await received.future;
      session.cancel();
      final stopped = await done;
      expect(stopped.stopped, isTrue);
      expect(stopped.cleaned, 'Partial');
      session.dispose();
      await source.close();
      final failure = PenTalkSession(
        transcriber: Transcriber(
          client: MockClient((_) async => http.Response('unavailable', 503)),
        ),
      );
      final failed = await failure.run(
        config: _config,
        apiKey: '',
        png: Uint8List(0),
        prompt: 'Tutor',
        instruction: 'Question',
      );
      expect(failed.failed, isTrue);
      expect(failed.cleaned, isEmpty);
      failure.dispose();
    },
  );

  for (final outcome in ['complete', 'fail', 'stop']) {
    final fail = outcome == 'fail';
    final stop = outcome == 'stop';
    testWidgets(
      'paper text follow-up $outcome without images or page contents',
      (tester) async {
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
            .setMockMethodCallHandler(
              const MethodChannel('sgline/stylus_buttons'),
              (_) async => null,
            );
        addTearDown(
          () => TestDefaultBinaryMessengerBinding
              .instance
              .defaultBinaryMessenger
              .setMockMethodCallHandler(
                const MethodChannel('sgline/stylus_buttons'),
                null,
              ),
        );
        await tester.binding.setSurfaceSize(const Size(1200, 1000));
        addTearDown(() => tester.binding.setSurfaceSize(null));
        Map<String, dynamic>? request;
        final pending = StreamController<List<int>>();
        final http.Client client = stop
            ? MockClient.streaming((r, body) async {
                request = jsonDecode(
                  await body.bytesToString(),
                ) as Map<String, dynamic>;
                return http.StreamedResponse(
                  pending.stream,
                  200,
                  headers: {'content-type': 'text/event-stream'},
                );
              })
            : MockClient((r) async {
                request = jsonDecode(r.body) as Map<String, dynamic>;
                return fail
                    ? http.Response('unavailable', 503)
                    : http.Response(
                        jsonEncode({
                          'choices': [
                            {
                              'message': {
                                'content': 'Follow-up answer fixture',
                              },
                            },
                          ],
                        }),
                        200,
                        headers: {'content-type': 'application/json'},
                      );
              });
        final session = PenTalkSession(
          transcriber: Transcriber(client: client),
        );
        final vault = _Vault(_fixture());
        final container = ProviderContainer(
          overrides: [
            vaultProvider.overrideWith((ref) async => vault),
            settingsProvider.overrideWith(() => _Settings()),
            secureKeyStoreProvider.overrideWith((ref) => _Keys()),
            penTalkSessionProvider.overrideWith((ref) => session),
          ],
        );
        addTearDown(container.dispose);
        await tester.pumpWidget(
          UncontrolledProviderScope(
            container: container,
            child: MaterialApp(
              locale: const Locale('en'),
              localizationsDelegates: AppLocalizations.localizationsDelegates,
              supportedLocales: AppLocalizations.supportedLocales,
              home: const Scaffold(body: EditorScreen(relativePath: 'fixture')),
            ),
          ),
        );
        await tester.pumpAndSettle();
        await tester.longPress(
          find.text('Selected answer fixture', findRichText: true),
        );
        await tester.pumpAndSettle();
        await tester.tap(find.byKey(const ValueKey('pen-talk-text-follow-up')));
        await tester.pumpAndSettle();
        expect(find.textContaining('Handwriting images'), findsOneWidget);
        expect(
          tester
              .widget<FilledButton>(
                find.byKey(const ValueKey('pen-talk-text-send')),
              )
              .onPressed,
          isNull,
        );
        await tester.enterText(
          find.byKey(const ValueKey('pen-talk-text-question')),
          'Why is that?',
        );
        await tester.pump();
        await tester.tap(find.byKey(const ValueKey('pen-talk-text-send')));
        await tester.pumpAndSettle();
        if (stop) {
          pending.add(
            utf8.encode(
              'data: {"choices":[{"delta":{"content":"Follow-up answer fixture"}}]}\n\n',
            ),
          );
          await tester.pump();
          await tester.pump(const Duration(milliseconds: 100));
          await tester.tap(find.byTooltip('Stop'));
          await tester.pumpAndSettle();
        }
        if (stop) await pending.close();
        expect(request, isNotNull);
        expect(jsonEncode(request), isNot(contains('image_url')));
        expect(jsonEncode(request), isNot(contains('Unselected page fixture')));
        expect(jsonEncode(request), contains('Selected answer fixture'));
        expect(jsonEncode(request), contains('Why is that?'));
        final doc = container
            .read(editorProvider('fixture').notifier)
            .current!
            .doc;
        final question = doc.blocks.singleWhere(
          (b) => b.extra['role'] == 'user',
        );
        expect(question.source, 'Why is that?');
        expect(question.extra['inputPath'], 'text');
        final newAnswers = doc.blocks.where(
          (b) => b.extra['turn'] == 2 && b.extra['role'] == 'assistant',
        );
        expect(newAnswers, hasLength(fail ? 0 : 1));
        if (stop) expect(newAnswers.single.extra['stopped'], isTrue);
        final restored = NoteCodec.decode(NoteCodec.encode(doc));
        final turn = PenTalkHistory.turnsFromBlocks(
          restored.blocks,
          page: 1,
        ).last;
        expect(turn.blockIds, contains(question.id));
        expect(turn.answer, contains('Why is that?'));
        expect(
          turn.answer,
          fail
              ? contains('No assistant answer')
              : contains('Follow-up answer fixture'),
        );
        expect(turn.blockIds, isNot(contains('private-page-fixture')));
        await tester.pump(const Duration(seconds: 2));
        await tester.pumpWidget(const SizedBox());
      },
    );
  }
}
