import 'dart:io';
import 'dart:typed_data';
import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/core/ai/ai_config.dart';
import 'package:sgline/core/ai/pen_talk.dart';
import 'package:sgline/core/ai/transcriber.dart';

void main() {
  final base = Platform.environment['SGLINE_LIVE_BASE'];
  final model = Platform.environment['SGLINE_LIVE_MODEL'];
  test('opt-in real text model uses application streaming and interaction parsing', () async {
    if (base == null || model == null) return;
    final session = PenTalkSession(
      transcriber: Transcriber(idleTimeout: const Duration(seconds: 90)),
    );
    addTearDown(session.dispose);
    final result = await session.run(
      config: AiConfig(providerId: 'custom', baseUrl: base, model: model, maxTokens: 2400),
      apiKey: Platform.environment['SGLINE_LIVE_KEY'] ?? '',
      png: Uint8List(0),
      prompt: 'You are a concise maths tutor. Return an explanation, then optionally one inert self-test as a fenced sgline-interaction JSON object. Schema: {"type":"self_test","question":"...","choices":["...","..."],"correctIndex":0,"explanation":"..."}. No scripts or links.',
      instruction: 'TEXT ONLY: Explain why 4 is even, then provide one short self-test using the requested schema. Do not describe images.',
    ).timeout(const Duration(minutes: 2));
    expect(result.failed, isFalse, reason: result.error);
    expect(result.stopped, isFalse);
    expect(result.cleaned.trim(), isNotEmpty);
    expect(result.interaction, isNotNull, reason: 'The actual response must produce the supported interaction, not merely plain text.');
    expect(result.interaction!.choices.length, inInclusiveRange(2, 5));
    // ignore: avoid_print
    print('LIVE_APP_PASS model=$model bodyChars=${result.cleaned.length} choices=${result.interaction!.choices.length}');
  }, timeout: const Timeout(Duration(minutes: 3)), skip: base == null || model == null);
}
