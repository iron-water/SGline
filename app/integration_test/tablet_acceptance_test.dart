// Runs on a real Android device. No model, HTTP, vault, or platform mocks.
// Opt in explicitly: --dart-define=SG_QA_REAL_AI=true
// Only synthetic test handwriting is sent to the configured AI endpoint.
import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:integration_test/integration_test.dart';
import 'package:path_provider/path_provider.dart';
import 'package:sgline/app.dart';
import 'package:sgline/core/ai/ai_config.dart';
import 'package:sgline/core/ai/pen_talk.dart';
import 'package:sgline/core/ai/transcriber.dart';
import 'package:sgline/core/model/note.dart';
import 'package:sgline/features/editor/editor_controller.dart';
import 'package:sgline/features/editor/math_block_view.dart';
import 'package:sgline/features/editor/pen_talk_providers.dart';
import 'package:sgline/features/library/library_controller.dart';
import 'package:sgline/features/settings/settings_controller.dart';
import 'package:sgline/features/settings/settings_screen.dart';
import 'package:sgline/ink/render/ink_canvas.dart';
import 'package:sgline/l10n/app_localizations.dart';

void main() {
  final binding = IntegrationTestWidgetsFlutterBinding.ensureInitialized();
  const enabled = bool.fromEnvironment('SG_QA_REAL_AI');

  testWidgets(
    'tablet canvas and real image-only live pen talk',
    (tester) async {
      final report = <String, Object?>{
        'startedUtc': DateTime.now().toUtc().toIso8601String(),
        'input':
            'synthetic stylus paths through the device Flutter input handlers',
        'physicalSPen': false,
        'networkMocked': false,
      };
      final recording = _RecordingRealSession();
      final container = ProviderContainer(
        overrides: [
          // Observation only: super.run uses the real HTTP client and model.
          penTalkSessionProvider.overrideWith((ref) {
            ref.onDispose(recording.dispose);
            return recording;
          }),
        ],
      );
      final settings = await container.read(settingsProvider.future);
      await container.read(settingsProvider.notifier).ensureVault();
      final vault = (await container.read(vaultProvider.future))!;
      final path = await container
          .read(libraryProvider.notifier)
          .createNote(
            title: 'QA-Canvas-PenTalk-${DateTime.now().millisecondsSinceEpoch}',
          );
      report['notePath'] = path;
      report['model'] = settings.ai.effectiveModel;
      await container.read(settingsProvider.notifier).setLastNote(path);
      final output = Directory(
        '${(await getApplicationDocumentsDirectory()).path}/SGline-qa',
      );
      await output.create(recursive: true);
      final reportFile = File('${output.path}/tablet-acceptance.json');
      try {
        await tester.pumpWidget(
          UncontrolledProviderScope(
            container: container,
            child: const SglineApp(),
          ),
        );
        await _until(
          tester,
          () => find.byType(InkCanvas).evaluate().isNotEmpty,
        );
        final controller = container.read(editorProvider(path).notifier);
        final canvas = tester.state<InkCanvasState>(find.byType(InkCanvas));
        final l10n = AppLocalizations.of(
          tester.element(find.byType(InkCanvas)),
        );

        // Exercise real settings UI and persist the existing configuration. No
        // shared_prefs injection, secret reading, or replacement endpoint.
        await tester.tap(find.byTooltip(l10n.more).first);
        await tester.pumpAndSettle();
        await tester.tap(find.text(l10n.settings).last);
        await tester.pumpAndSettle();
        await tester.scrollUntilVisible(
          find.text(l10n.testConnection),
          450,
          scrollable: find
              .descendant(
                of: find.byType(SettingsScreen),
                matching: find.byType(Scrollable),
              )
              .first,
        );
        await tester.tap(find.text(l10n.testConnection));
        await _until(tester, () => find.byType(SnackBar).evaluate().isNotEmpty);
        final snack = tester.widget<SnackBar>(find.byType(SnackBar));
        report['settingsConnection'] = (snack.content as Text).data;
        expect(
          (snack.content as Text).data,
          l10n.connectionOk(settings.ai.effectiveModel),
        );
        await tester.pageBack();
        await tester.pumpAndSettle();

        final original = controller.current!.page;
        await _stroke(tester, canvas, [
          Offset(original.width - 85, original.height - 85),
          Offset(original.width - 20, original.height - 20),
        ]);
        expect(controller.current!.page.width, greaterThan(original.width));
        expect(controller.current!.page.height, greaterThan(original.height));
        report['growthAfterStroke'] = [
          controller.current!.page.width,
          controller.current!.page.height,
        ];
        controller.undo();
        await tester.pump();
        expect(controller.current!.page.strokes, isEmpty);
        expect(controller.current!.page.width, original.width);
        expect(controller.current!.page.height, original.height);
        report['singleUndoRestoresCanvas'] = true;

        // Go beyond 16 A4 sheets using actual stylus dispatch, not a directly
        // mutated page size. Reach new paper using repeated on-screen finger
        // drags, not revealRect or another programmatic viewport setter.
        final growthSteps = <List<double>>[];
        final center = tester.getCenter(find.byType(InkCanvas));
        const travel = Offset(-460, -320);
        for (var i = 0; i < 6; i++) {
          final page = controller.current!.page;
          final finger = await tester.startGesture(center - travel / 2);
          await finger.moveBy(travel / 2);
          await finger.moveBy(travel / 2);
          await finger.up();
          await tester.pumpAndSettle();
          final start = canvas.viewport.toScene(center);
          await _stroke(tester, canvas, [start, start + const Offset(50, 35)]);
          expect(
            controller.current!.page.width,
            greaterThanOrEqualTo(page.width),
          );
          expect(
            controller.current!.page.height,
            greaterThanOrEqualTo(page.height),
          );
          growthSteps.add([
            controller.current!.page.width,
            controller.current!.page.height,
          ]);
        }
        report['growthSteps'] = growthSteps;
        expect(
          controller.current!.page.width /
              original.width *
              controller.current!.page.height /
              original.height,
          greaterThan(16),
        );
        await controller.saveNow();
        final largeOnDisk = await vault.read(path);
        expect(largeOnDisk.pages.first.width, controller.current!.page.width);
        expect(largeOnDisk.strokeCount, 6);
        report['largeCanvasSaved'] = true;
        for (var i = 0; i < 6; i++) {
          controller.undo();
        }
        canvas.revealPage(controller.current!.page);
        await tester.pumpAndSettle();
        expect(controller.current!.page.strokes, isEmpty);

        // Actual two-pointer dispatch on device (not two sequential adb swipes).
        final first = await tester.startGesture(
          center - const Offset(80, 0),
          pointer: 71,
        );
        final second = await tester.startGesture(
          center + const Offset(80, 0),
          pointer: 72,
        );
        await first.moveTo(center - const Offset(80, 0));
        final beforePan = canvas.viewport.offset;
        await first.moveBy(const Offset(30, 0));
        await second.moveBy(const Offset(30, 0));
        await tester.pump();
        expect((canvas.viewport.offset - beforePan).distance, greaterThan(5));
        await first.up();
        await second.up();
        await tester.pumpAndSettle();
        report['twoPointerPan'] = true;

        final rungs = <int>[];
        for (var i = 0; i < 5; i++) {
          canvas.cycleZoomLadder();
          await tester.pumpAndSettle();
          rungs.add(canvas.sheetsVisible);
        }
        expect(rungs, contains(1));
        report['zoomCycle'] = rungs;
        canvas.revealPage(controller.current!.page);
        await tester.pumpAndSettle();

        await tester.tap(find.byTooltip(l10n.penTalkOn));
        await tester.pump();
        final mark = _equation();
        for (final points in mark) {
          await _stroke(tester, canvas, points);
        }
        report['question'] = '2 + 3 = ? (ink only, no text blocks)';
        expect(controller.current!.doc.blocks, isEmpty);
        var sawBusy = false;
        final drafts = <String>{};
        await _until(tester, () {
          sawBusy |= find.byTooltip(l10n.penTalkStop).evaluate().isNotEmpty;
          if (controller.current!.doc.blocks.isEmpty) {
            for (final element in find.byType(RichNoteText).evaluate()) {
              final text = (element.widget as RichNoteText).markdown;
              if (text.trim().isNotEmpty) drafts.add(text);
            }
          }
          return _answers(controller.current!.doc).isNotEmpty;
        }, timeout: const Duration(minutes: 3));
        final answer = _answers(controller.current!.doc);
        expect(
          RegExp(r'2\s*\+\s*3\s*=\s*5').hasMatch(answer),
          isTrue,
          reason:
              'The saved answer must explicitly state the correct equation.',
        );
        expect(sawBusy, isTrue);
        expect(
          recording.drafts.toSet().length,
          greaterThanOrEqualTo(2),
          reason: 'At least two distinct real network deltas must arrive before completion.',
        );
        expect(
          recording.drafts.first.length,
          lessThan(recording.drafts.last.length),
        );
        expect(
          drafts,
          isNotEmpty,
          reason: 'A real partial answer must also be visible before final insertion.',
        );
        report['networkDraftSamples'] = recording.drafts;
        await File('${output.path}/question.png')
            .writeAsBytes(recording.question!);
        report['sawBusy'] = sawBusy;
        report['streamDraftSamples'] = drafts.toList();
        report['answer'] = answer;
        await controller.saveNow();
        final disk = await vault.read(path);
        expect(_answers(disk), answer);
        expect(disk.strokeCount, mark.length);
        report['diskRoundTrip'] = true;
        report['canvasAfterAnswer'] = [
          disk.pages.first.width,
          disk.pages.first.height,
        ];
        await tester.tap(find.byTooltip(l10n.penTalkOff));
        await tester.pumpAndSettle();
        report['passed'] = true;
      } catch (error, stack) {
        report['passed'] = false;
        report['error'] = '$error';
        report['stack'] = '$stack';
        rethrow;
      } finally {
        report['finishedUtc'] = DateTime.now().toUtc().toIso8601String();
        await reportFile.writeAsString(
          const JsonEncoder.withIndent('  ').convert(report),
          flush: true,
        );
        binding.reportData = report;
        // Leave the QA note for inspection but restore the previous selection,
        // unless the user selected a different note during this test.
        if (container.read(settingsProvider).value?.lastNotePath == path) {
          await container
              .read(settingsProvider.notifier)
              .setLastNote(settings.lastNotePath);
        }
        debugPrint('SG_QA_REPORT ${jsonEncode(report)}');
        await tester.pumpWidget(const SizedBox());
        container.dispose();
      }
    },
    skip: !enabled,
    timeout: const Timeout(Duration(minutes: 6)),
  );
}

class _RecordingRealSession extends PenTalkSession {
  final drafts = <String>[];
  Uint8List? question;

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
    question = png;
    return super.run(
      config: config,
      apiKey: apiKey,
      png: png,
      pagePng: pagePng,
      prompt: prompt,
      instruction: instruction,
      history: history,
      onDelta: (draft) {
        drafts.add(draft);
        onDelta?.call(draft);
      },
    );
  }
}

String _answers(NoteDoc doc) => doc.blocks
    .where((b) => b.extra['source'] == 'pen-talk')
    .map((b) => b.source)
    .join('\n');

Future<void> _until(
  WidgetTester tester,
  bool Function() ready, {
  Duration timeout = const Duration(seconds: 30),
}) async {
  final end = DateTime.now().add(timeout);
  while (!ready()) {
    if (DateTime.now().isAfter(end)) fail('Timed out after $timeout');
    await tester.pump(const Duration(milliseconds: 100));
  }
}

Future<void> _stroke(
  WidgetTester tester,
  InkCanvasState canvas,
  List<Offset> points,
) async {
  final origin = tester.getTopLeft(find.byType(InkCanvas));
  final transform = canvas.viewport;
  final gesture = await tester.startGesture(
    origin + transform.toScreen(points.first),
    kind: PointerDeviceKind.stylus,
  );
  for (final point in points.skip(1)) {
    await gesture.moveTo(origin + transform.toScreen(point));
    await tester.pump(const Duration(milliseconds: 8));
  }
  await gesture.up();
  await tester.pump(const Duration(milliseconds: 20));
}

List<List<Offset>> _equation() {
  const x = 155.0, y = 220.0;
  return [
    // 2
    [
      const Offset(x, y + 10),
      const Offset(x + 8, y),
      const Offset(x + 25, y),
      const Offset(x + 35, y + 10),
      const Offset(x + 32, y + 22),
      const Offset(x, y + 50),
      const Offset(x + 36, y + 50),
    ],
    // +
    [const Offset(x + 55, y + 25), const Offset(x + 85, y + 25)],
    [const Offset(x + 70, y + 10), const Offset(x + 70, y + 40)],
    // 3
    [
      const Offset(x + 105, y + 3),
      const Offset(x + 130, y),
      const Offset(x + 140, y + 12),
      const Offset(x + 130, y + 24),
      const Offset(x + 118, y + 25),
      const Offset(x + 132, y + 26),
      const Offset(x + 141, y + 38),
      const Offset(x + 132, y + 50),
      const Offset(x + 105, y + 48),
    ],
    // =
    [const Offset(x + 160, y + 18), const Offset(x + 190, y + 18)],
    [const Offset(x + 160, y + 33), const Offset(x + 190, y + 33)],
    // ? and its dot (the question as a whole is not a dot).
    [
      const Offset(x + 210, y + 8),
      const Offset(x + 219, y),
      const Offset(x + 235, y),
      const Offset(x + 244, y + 10),
      const Offset(x + 240, y + 21),
      const Offset(x + 227, y + 30),
      const Offset(x + 227, y + 37),
    ],
    [const Offset(x + 227, y + 48), const Offset(x + 229, y + 50)],
  ];
}
