import 'dart:async';
import 'dart:io';

import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/core/ai/ai_config.dart';
import 'package:sgline/core/ai/pen_talk.dart';
import 'package:sgline/core/ai/transcriber.dart';
import 'package:sgline/core/ai/transcript.dart';
import 'package:sgline/core/model/ids.dart';
import 'package:sgline/core/model/block.dart';
import 'package:sgline/core/model/note.dart';
import 'package:sgline/core/model/page.dart';
import 'package:sgline/core/model/stroke.dart';
import 'package:sgline/core/vault/vault.dart';
import 'package:sgline/features/editor/editor_controller.dart';
import 'package:sgline/features/editor/editor_screen.dart';
import 'package:sgline/features/editor/pen_talk_providers.dart';
import 'package:sgline/features/settings/app_settings.dart';
import 'package:sgline/features/settings/secure_key_store.dart';
import 'package:sgline/features/settings/settings_controller.dart';
import 'package:sgline/ink/render/ink_canvas.dart';
import 'package:sgline/l10n/app_localizations.dart';
import 'package:sgline/ui/components/ink_icons.dart';

/// End-to-end widget test of the interaction shell: open a note, ask about the
/// page, stream a scripted answer and find it in the document as a pen-talk
/// block. The network session is replaced, so this is deterministic.
void main() {
  late Vault vault;
  late String folder;

  setUp(() {
    // The S Pen bridge is a platform EventChannel; without a host it raises
    // MissingPluginException on the first canvas frame.
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(
          const MethodChannel('sgline/stylus_buttons'),
          (call) async => null,
        );
    folder = 'Pen talk';
    final now = DateTime.utc(2026);
    final doc = NoteDoc(
      id: Ids.next(),
      title: 'Pen talk',
      pages: [NotePage(id: Ids.next(), strokes: const [])],
      blocks: const [],
      created: now,
      updated: now,
      relativePath: folder,
    );
    // An in-memory vault keeps the widget test on microtasks; real file I/O
    // would run on the test zone's clock and never finish under pump().
    vault = _MemoryVault(doc);
  });

  tearDown(() {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(
          const MethodChannel('sgline/stylus_buttons'),
          null,
        );
  });

  testWidgets('asking about the page writes a pen-talk block', (tester) async {
    final memory = vault as _MemoryVault;
    memory.doc = memory.doc.copyWith(
      extra: const {
        'sgline': {
          'concepts': ['existing-concept'],
          'version': 1,
        },
      },
      blocks: [
        TextBlock(
          id: 'existing',
          page: 1,
          rect: const BlockRect(48, 20, 400, 30),
          markdown: 'Existing material',
          extra: const {
            'concepts': ['existing-concept'],
          },
        ),
      ],
    );
    final container = ProviderContainer(
      overrides: [
        vaultProvider.overrideWith((ref) async => vault),
        settingsProvider.overrideWith(
          () => _TestSettings(
            AppSettings(
              vaultPath: 'memory',
              ai: const AiConfig(
                providerId: 'ollama',
                baseUrl: 'http://127.0.0.1:9/v1',
                model: 'mock',
                systemPrompt: 'You are a tutor.',
              ),
            ),
          ),
        ),
        secureKeyStoreProvider.overrideWith((ref) => _FakeKeyStore()),
        penTalkSessionProvider.overrideWith(
          (ref) => _ScriptedSession('The derivative is 2x.'),
        ),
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
          home: Scaffold(body: EditorScreen(relativePath: folder)),
        ),
      ),
    );
    await tester.pump();
    await tester.pump();
    expect(find.byType(CircularProgressIndicator), findsNothing);

    final notifier = container.read(editorProvider(folder).notifier);
    notifier.addStroke(
      InkStroke(
        id: 's1',
        brush: BrushKind.pen,
        color: '#000000',
        style: const StrokeStyle(),
        points: const [InkPoint(100, 100), InkPoint(300, 140)],
      ),
    );
    await tester.pump();

    // Header overflow -> Ask about this page -> Solve.
    await tester.tap(find.byIcon(InkIcons.more));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Ask about this page'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Solve'));
    await tester.pump();
    // Image rasterization and the scripted session are real async work.
    await tester.runAsync(
      () => Future<void>.delayed(const Duration(milliseconds: 500)),
    );
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 300));

    final blocks = notifier.current!.doc.blocks
        .where((block) => block.extra['source'] == 'pen-talk')
        .toList();
    expect(blocks, hasLength(1));
    expect(blocks.single.extra['role'], 'assistant');
    expect(blocks.single.extra['turn'], 1);
    expect(blocks.single.source, contains('The derivative is 2x.'));
    expect(blocks.single.extra.containsKey('concepts'), isFalse);
    expect(
      (notifier.current!.doc.extra['sgline'] as Map)['concepts'],
      ['existing-concept'],
    );
    expect(notifier.current!.doc.blocks.first.extra['concepts'], [
      'existing-concept',
    ]);
    expect(
      find.textContaining('The derivative is 2x.', findRichText: true),
      findsOneWidget,
    );

    // Flush the reveal debounce and the 800 ms autosave timer so the test
    // binding does not report pending timers.
    await tester.pump(const Duration(seconds: 2));
    await tester.pump();
    expect(
      (memory.doc.extra['sgline'] as Map)['concepts'],
      ['existing-concept'],
    );
    expect(memory.doc.blocks.first.extra['concepts'], ['existing-concept']);
  });

  testWidgets('live pen talk answers a stylus stroke without a dialog', (
    tester,
  ) async {
    // The dock toggle enables automatic questions after a stylus pause.
    final session = _ScriptedSession('Live answer.');
    final container = ProviderContainer(
      overrides: [
        vaultProvider.overrideWith((ref) async => vault),
        settingsProvider.overrideWith(
          () => _TestSettings(
            AppSettings(
              vaultPath: 'memory',
              ai: const AiConfig(
                providerId: 'ollama',
                baseUrl: 'http://127.0.0.1:9/v1',
                model: 'mock',
                systemPrompt: 'You are a tutor.',
              ),
            ),
          ),
        ),
        secureKeyStoreProvider.overrideWith((ref) => _FakeKeyStore()),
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
          home: Scaffold(body: EditorScreen(relativePath: folder)),
        ),
      ),
    );
    await tester.pump();
    await tester.pump();

    final notifier = container.read(editorProvider(folder).notifier);
    notifier.upsertBlock(
      TextBlock(
        id: 'secret',
        page: 1,
        rect: const BlockRect(48, 1600, 300, 60),
        markdown: 'OLD SECRET TEXT',
      ),
    );
    await tester.pump();

    // Turn live pen talk on from the tool rail.
    await tester.tap(find.byIcon(InkIcons.sparkle).first);
    await tester.pump();
    await tester.pump();
    expect(find.text('Pen talk is on'), findsOneWidget);

    // Draw a sufficiently long stylus mark on the canvas.
    final canvas = find.byType(InkCanvas);
    final gesture = await tester.startGesture(
      tester.getCenter(canvas),
      kind: PointerDeviceKind.stylus,
    );
    await gesture.moveBy(const Offset(60, 0));
    await gesture.moveBy(const Offset(40, 12));
    await gesture.up();
    await tester.pump();

    // Let the 1.2 s pen-up debounce, the image rasterization and the scripted
    // session finish.
    await tester.pump(const Duration(milliseconds: 1300));
    await tester.runAsync(
      () => Future<void>.delayed(const Duration(milliseconds: 500)),
    );
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 300));

    final blocks = notifier.current!.doc.blocks
        .where((block) => block.extra['source'] == 'pen-talk')
        .toList();
    expect(blocks, hasLength(1));
    expect(blocks.single.source, 'Live answer.');
    expect(blocks.single.extra['turn'], 1);
    expect(session.instruction, isNot(contains('OLD SECRET TEXT')));
    expect(blocks.single.rect.y, lessThan(1600));

    // The live turn did not open a modal barrier: no dialog is present.
    expect(find.byType(AlertDialog), findsNothing);

    await tester.pump(const Duration(seconds: 4));
    await tester.pump();
  });

  testWidgets('stopping a stream keeps a stopped turn and offers retry', (
    tester,
  ) async {
    final session = _ManualSession();
    final container = ProviderContainer(
      overrides: [
        vaultProvider.overrideWith((ref) async => vault),
        settingsProvider.overrideWith(
          () => _TestSettings(
            AppSettings(
              vaultPath: 'memory',
              ai: const AiConfig(
                providerId: 'ollama',
                baseUrl: 'http://127.0.0.1:9/v1',
                model: 'mock',
                systemPrompt: 'You are a tutor.',
              ),
            ),
          ),
        ),
        secureKeyStoreProvider.overrideWith((ref) => _FakeKeyStore()),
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
          home: Scaffold(body: EditorScreen(relativePath: folder)),
        ),
      ),
    );
    await tester.pump();
    await tester.pump();

    await tester.tap(find.byIcon(InkIcons.sparkle).first);
    await tester.pump();
    await tester.pump();

    final canvas = find.byType(InkCanvas);
    final gesture = await tester.startGesture(
      tester.getCenter(canvas),
      kind: PointerDeviceKind.stylus,
    );
    await gesture.moveBy(const Offset(60, 0));
    await gesture.moveBy(const Offset(40, 12));
    await gesture.up();
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 1300));
    await tester.runAsync(
      () => Future<void>.delayed(const Duration(milliseconds: 500)),
    );
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 100));

    // The stream is intentionally still open; the bar offers Stop.
    expect(find.byIcon(InkIcons.stop), findsOneWidget);
    expect(tester.widget<InkCanvas>(canvas).pageNavigationLocked, isTrue);
    final preview = find.byKey(const ValueKey('pen-talk-preview-scroll'));
    expect(preview, findsOneWidget);
    expect(
      tester.getRect(preview).bottom,
      lessThanOrEqualTo(tester.getRect(canvas).bottom),
    );
    await tester.tap(find.byIcon(InkIcons.stop));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 100));

    final notifier = container.read(editorProvider(folder).notifier);
    final blocks = notifier.current!.doc.blocks
        .where((block) => block.extra['source'] == 'pen-talk')
        .toList();
    expect(blocks, hasLength(1));
    expect(blocks.single.extra['stopped'], isTrue);
    expect(blocks.single.source, 'Partial answer');
    expect(tester.widget<InkCanvas>(canvas).pageNavigationLocked, isFalse);
    expect(find.text('Last reply stopped'), findsWidgets);

    // The status bar offers a retry for the stopped turn.
    expect(find.text('Retry last reply'), findsOneWidget);

    await tester.pump(const Duration(seconds: 4));
    await tester.pump();
  });

  testWidgets('long streamed preview scrolls without navigating the page', (
    tester,
  ) async {
    final session = _ManualSession(
      answer: List.generate(
        50,
        (i) => 'Paragraph $i with content.',
      ).join('\n\n'),
    );
    final container = _container(vault, session);
    addTearDown(container.dispose);
    await _openEditor(tester, container, folder);
    await tester.tap(find.byTooltip('Turn on live pen talk'));
    await tester.pump();
    await _writeQuestion(tester, Offset.zero);
    await _waitForRaster(tester);
    final canvas = find.byType(InkCanvas);
    final preview = find.byKey(const ValueKey('pen-talk-preview-scroll'));
    expect(preview, findsOneWidget);
    expect(tester.widget<InkCanvas>(canvas).pageNavigationLocked, isTrue);
    final scrollable = find.descendant(
      of: preview,
      matching: find.byType(Scrollable),
    );
    final state = tester.state<ScrollableState>(scrollable);
    expect(state.position.maxScrollExtent, greaterThan(0));
    final oldPage = container.read(editorProvider(folder)).value!.page.id;
    await tester.drag(preview, const Offset(0, -140));
    await tester.pump();
    expect(state.position.pixels, greaterThan(0));
    expect(container.read(editorProvider(folder)).value!.page.id, oldPage);
    expect(
      container.read(editorProvider(folder)).value!.doc.pages,
      hasLength(1),
    );
    await tester.tap(find.byIcon(InkIcons.stop));
    await tester.pump();
    await tester.pump(const Duration(seconds: 3));
  });

  testWidgets('busy writing queues exactly one next turn, then retry once', (
    tester,
  ) async {
    final session = _ControlledSession();
    final container = _container(vault, session);
    addTearDown(container.dispose);
    await _openEditor(tester, container, folder);
    await tester.tap(find.byTooltip('Turn on live pen talk'));
    await tester.pump();
    await _writeQuestion(tester, const Offset(0, -80));
    await _waitForRaster(tester);
    expect(session.calls, 1);
    await _writeQuestion(tester, const Offset(0, 40));
    expect(
      container.read(editorProvider(folder)).value!.page.strokes.length,
      2,
    );
    await tester.pump(const Duration(seconds: 2));
    expect(session.calls, 1);
    session.complete();
    await tester.pump();
    await tester.pump(const Duration(seconds: 2));
    await tester.runAsync(
      () => Future<void>.delayed(const Duration(milliseconds: 1600)),
    );
    await tester.pump(const Duration(seconds: 2));
    await _waitForRaster(tester);
    await tester.runAsync(
      () => Future<void>.delayed(const Duration(seconds: 2)),
    );
    await tester.pump();
    expect(session.calls, 2);
    await tester.tap(find.byTooltip('Stop'));
    await tester.pump();
    await tester.tap(find.text('Retry last reply'));
    await tester.pump();
    await _waitForRaster(tester);
    expect(session.calls, 3);
    await tester.pump(const Duration(seconds: 3));
    expect(session.calls, 3);
    session.complete();
    await tester.pump(const Duration(seconds: 3));
  });

  testWidgets('turning off during stream saves partial and drops queued ink', (
    tester,
  ) async {
    final session = _ControlledSession();
    final container = _container(vault, session);
    addTearDown(container.dispose);
    await _openEditor(tester, container, folder);
    await tester.tap(find.byTooltip('Turn on live pen talk'));
    await tester.pump();
    await _writeQuestion(tester, const Offset(0, -80));
    await _waitForRaster(tester);
    await _writeQuestion(tester, const Offset(0, 40));
    await tester.pump(const Duration(seconds: 2));
    await tester.tap(find.byTooltip('Turn off pen talk'));
    await tester.pump(const Duration(seconds: 3));
    expect(session.calls, 1);
    final answers = container
        .read(editorProvider(folder))
        .value!
        .doc
        .blocks
        .where((b) => b.extra['source'] == 'pen-talk')
        .toList();
    expect(answers, hasLength(1));
    expect(answers.single.extra['stopped'], true);
    expect(answers.single.source, 'Partial answer');
  });

  testWidgets('turning off while preparing never starts a request', (
    tester,
  ) async {
    final keyStore = _DelayedKeyStore();
    final session = _ControlledSession();
    final container = _container(vault, session, keyStore: keyStore);
    addTearDown(container.dispose);
    await _openEditor(tester, container, folder);
    await tester.tap(find.byTooltip('Turn on live pen talk'));
    await tester.pump();
    await _writeQuestion(tester, const Offset(0, -80));
    await tester.pump(const Duration(seconds: 2));
    await tester.tap(find.byTooltip('Turn off pen talk'));
    keyStore.finish();
    await tester.pump(const Duration(seconds: 3));
    expect(session.calls, 0);
  });

  testWidgets(
    'note switch cancels pending response without writing to new note',
    (tester) async {
      final session = _ControlledSession();
      final container = _container(vault, session);
      addTearDown(container.dispose);
      await _openEditor(tester, container, folder);
      await tester.tap(find.byTooltip('Turn on live pen talk'));
      await tester.pump();
      await _writeQuestion(tester, const Offset(0, -80));
      await _waitForRaster(tester);
      expect(session.calls, 1);
      await _openEditor(tester, container, 'Other note');
      await tester.pump(const Duration(seconds: 3));
      expect(
        container
            .read(editorProvider('Other note'))
            .value!
            .doc
            .blocks
            .where((b) => b.extra['source'] == 'pen-talk'),
        isEmpty,
      );
    },
  );

  testWidgets('answer stays below its question on finite A4 after later ink', (
    tester,
  ) async {
    final session = _ControlledSession();
    final container = _container(vault, session);
    addTearDown(container.dispose);
    await _openEditor(tester, container, folder);
    await tester.tap(find.byTooltip('Turn on live pen talk'));
    await tester.pump();
    await _writeQuestion(tester, const Offset(0, -80));
    await _waitForRaster(tester);
    final editor = container.read(editorProvider(folder).notifier);
    final id = editor.current!.page.strokes.last.id;
    final bottom = editor.current!.page.strokes
        .firstWhere((s) => s.id == id)
        .bounds[3];
    session.complete();
    await tester.pump(const Duration(seconds: 2));
    final answer = editor.current!.doc.blocks.firstWhere(
      (b) => b.extra['source'] == 'pen-talk',
    );
    expect(editor.current!.page.width, a4Width);
    expect(editor.current!.page.height, a4Height);
    expect(answer.rect.y, greaterThan(bottom));
  });
}

ProviderContainer _container(
  Vault vault,
  PenTalkSession session, {
  SecureKeyStore? keyStore,
}) => ProviderContainer(
  overrides: [
    vaultProvider.overrideWith((ref) async => vault),
    settingsProvider.overrideWith(
      () => _TestSettings(
        AppSettings(
          vaultPath: 'memory',
          ai: const AiConfig(
            providerId: 'ollama',
            baseUrl: 'http://127.0.0.1:9/v1',
            model: 'mock',
            systemPrompt: 'Tutor',
          ),
        ),
      ),
    ),
    secureKeyStoreProvider.overrideWith((ref) => keyStore ?? _FakeKeyStore()),
    penTalkSessionProvider.overrideWith((ref) => session),
  ],
);

Future<void> _openEditor(
  WidgetTester tester,
  ProviderContainer container,
  String folder,
) async {
  await tester.pumpWidget(
    UncontrolledProviderScope(
      container: container,
      child: MaterialApp(
        locale: const Locale('en'),
        localizationsDelegates: AppLocalizations.localizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        home: Scaffold(
          body: EditorScreen(key: ValueKey(folder), relativePath: folder),
        ),
      ),
    ),
  );
  await tester.pump();
  await tester.pump();
}

Future<void> _writeQuestion(WidgetTester tester, Offset offset) async {
  final gesture = await tester.startGesture(
    tester.getCenter(find.byType(InkCanvas)) + offset,
    kind: PointerDeviceKind.stylus,
  );
  await gesture.moveBy(const Offset(60, 0));
  await gesture.moveBy(const Offset(40, 12));
  await gesture.up();
  await tester.pump();
  await tester.pump(const Duration(milliseconds: 1300));
}

Future<void> _waitForRaster(WidgetTester tester) async {
  await tester.runAsync(
    () => Future<void>.delayed(const Duration(milliseconds: 500)),
  );
  await tester.pump();
  await tester.pump(const Duration(milliseconds: 100));
}

class _DelayedKeyStore extends SecureKeyStore {
  final Completer<String?> pending = Completer<String?>();
  @override
  Future<String?> read() => pending.future;
  void finish() => pending.complete(null);
}

class _ControlledSession extends PenTalkSession {
  _ControlledSession() : super(transcriber: _NoopTranscriber());
  Completer<PenTalkResult>? pending;
  int calls = 0;
  @override
  Future<PenTalkResult> run({
    required AiConfig config,
    required String apiKey,
    required Uint8List png,
    Uint8List? pagePng,
    required String prompt,
    required String instruction,
    List<AiChatMessage> history = const [],
    void Function(String draft)? onDelta,
  }) {
    calls++;
    pending = Completer<PenTalkResult>();
    onDelta?.call('Partial answer');
    return pending!.future;
  }

  void complete({bool stopped = false}) {
    if (pending == null || pending!.isCompleted) return;
    pending!.complete(
      PenTalkResult(
        raw: 'Partial answer',
        cleaned: 'Partial answer',
        chunks: const [TranscriptChunk.text('Partial answer')],
        model: 'mock',
        stopped: stopped,
      ),
    );
  }

  @override
  void cancel() => complete(stopped: true);
  @override
  void dispose() {}
}

class _MemoryVault extends Vault {
  _MemoryVault(this.doc) : super(Directory.systemTemp);

  NoteDoc doc;

  @override
  Future<NoteDoc> read(String relativeFolder) async => doc;

  @override
  Future<NoteDoc> write(NoteDoc note, {NoteDoc? previous}) async {
    doc = note;
    return note;
  }
}

class _TestSettings extends SettingsController {
  _TestSettings(this.initial);

  final AppSettings initial;

  @override
  Future<AppSettings> build() async => initial;
}

class _FakeKeyStore extends SecureKeyStore {
  @override
  Future<String?> read() async => null;
}

class _ScriptedSession extends PenTalkSession {
  _ScriptedSession(this.answer) : super(transcriber: _NoopTranscriber());

  final String answer;
  String instruction = '';

  @override
  Future<PenTalkResult> run({
    required AiConfig config,
    required String apiKey,
    required Uint8List png,
    Uint8List? pagePng,
    required String prompt,
    required String instruction,
    List<AiChatMessage> history = const [],
    void Function(String draft)? onDelta,
  }) async {
    this.instruction = instruction;
    onDelta?.call('The derivative ');
    await Future<void>.delayed(Duration.zero);
    onDelta?.call(answer);
    final cleaned = TranscriptNormalizer.clean(answer);
    return PenTalkResult(
      raw: answer,
      cleaned: cleaned,
      chunks: TranscriptNormalizer.split(cleaned),
      model: 'mock',
    );
  }

  @override
  void cancel() {}

  @override
  void dispose() {}
}

/// Leaves the stream open until [cancel], so the test can press Stop while
/// the answer is visibly in progress.
class _ManualSession extends PenTalkSession {
  _ManualSession({this.answer = 'Partial answer'})
    : super(transcriber: _NoopTranscriber());

  final String answer;
  final Completer<PenTalkResult> _done = Completer<PenTalkResult>();
  String _text = '';

  @override
  Future<PenTalkResult> run({
    required AiConfig config,
    required String apiKey,
    required Uint8List png,
    Uint8List? pagePng,
    required String prompt,
    required String instruction,
    List<AiChatMessage> history = const [],
    void Function(String draft)? onDelta,
  }) {
    _text = answer;
    onDelta?.call(_text);
    return _done.future;
  }

  @override
  void cancel() {
    if (_done.isCompleted) return;
    final cleaned = TranscriptNormalizer.clean(_text);
    _done.complete(
      PenTalkResult(
        raw: _text,
        cleaned: cleaned,
        chunks: TranscriptNormalizer.split(cleaned),
        model: 'mock',
        stopped: true,
      ),
    );
  }

  @override
  void dispose() {}
}

class _NoopTranscriber extends Transcriber {
  @override
  Stream<String> stream({
    required AiConfig config,
    required String apiKey,
    required Uint8List png,
    required String prompt,
    String instruction = 'Transcribe the handwriting in this image.',
    bool repairPass = false,
    List<AiChatMessage> history = const [],
    Uint8List? contextPng,
  }) => const Stream.empty();

  @override
  void dispose() {}
}
