import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/core/ai/ai_config.dart';
import 'package:sgline/core/ai/transcriber.dart';
import 'package:sgline/core/ai/transcript.dart';

/// A 1×1 transparent PNG: enough for the request body, never decoded here.
final _png = Uint8List.fromList(const [
  0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, //
  0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
  0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
  0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, 0xC4,
  0x89, 0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41,
  0x54, 0x78, 0x9C, 0x63, 0x00, 0x01, 0x00, 0x00,
  0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, 0xB4, 0x00,
  0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44, 0xAE,
  0x42, 0x60, 0x82,
]);

Future<HttpServer> _serve(Future<void> Function(HttpRequest) handler) async {
  final server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
  server.listen((request) {
    unawaited(handler(request));
  });
  return server;
}

void main() {
  test('premature SSE EOF reports an interrupted response', () async {
    final server = await _serve((request) async {
      await utf8.decodeStream(request);
      request.response.headers.contentType = ContentType(
        'text',
        'event-stream',
      );
      request.response.write(
        'data: {"choices":[{"delta":{"content":"partial"}}]}\n\n',
      );
      await request.response.close();
    });
    addTearDown(() => server.close(force: true));
    final transcriber = Transcriber();
    addTearDown(transcriber.dispose);
    await expectLater(
      transcriber
          .stream(
            config: AiConfig(
              providerId: 'custom',
              baseUrl: 'http://127.0.0.1:${server.port}/v1',
              model: 'm',
            ),
            apiKey: '',
            png: _png,
            prompt: '',
          )
          .toList(),
      throwsA(isA<AiFailure>()),
    );
  });
  test(
    'streams SSE from an OpenAI-compatible endpoint and normalizes',
    () async {
      final server = await _serve((request) async {
        expect(request.uri.path, '/v1/chat/completions');
        expect(request.headers.value('authorization'), 'Bearer test-key');
        final body = await utf8.decodeStream(request);
        expect(body, contains('data:image/png;base64,'));
        expect(body, contains('"stream":true'));
        request.response.headers.contentType = ContentType(
          'text',
          'event-stream',
          charset: 'utf-8',
        );
        // Split a JSON frame across two writes: the decoder must reassemble it.
        request.response.write(
          'data: {"choices":[{"delta":{"content":"\$\$x^2"}}]}\n\n',
        );
        await request.response.flush();
        request.response.write(
          'data: {"choices":[{"delta":{"content":" + y^2 = r^2\$\$"}}]}\n\n',
        );
        request.response.write('data: [DONE]\n\n');
        await request.response.close();
      });
      addTearDown(() => server.close(force: true));

      final transcriber = Transcriber();
      addTearDown(transcriber.dispose);
      final result = await transcriber.transcribe(
        config: AiConfig(
          providerId: 'custom',
          baseUrl: 'http://127.0.0.1:${server.port}/v1',
          model: 'mock-vl',
          temperature: 0,
        ),
        apiKey: 'test-key',
        png: _png,
        prompt: 'Transcribe.',
        allowRepair: false,
      );

      expect(result.model, 'mock-vl');
      expect(result.cleaned, contains(r'$$x^2 + y^2 = r^2$$'));
      final math = result.chunks.where(
        (c) => c.kind == TranscriptChunkKind.math,
      );
      expect(math.single.content, 'x^2 + y^2 = r^2');
    },
  );

  test('pen talk history and page context precede the current image', () async {
    late String body;
    final server = await _serve((request) async {
      body = await utf8.decodeStream(request);
      request.response.headers.contentType = ContentType(
        'text',
        'event-stream',
        charset: 'utf-8',
      );
      request.response.write(
        'data: {"choices":[{"delta":{"content":"ok"}}]}\n\n',
      );
      request.response.write('data: [DONE]\n\n');
      await request.response.close();
    });
    addTearDown(() => server.close(force: true));

    final transcriber = Transcriber();
    addTearDown(transcriber.dispose);
    await for (final _ in transcriber.stream(
      config: AiConfig(
        providerId: 'custom',
        baseUrl: 'http://127.0.0.1:${server.port}/v1',
        model: 'mock-vl',
      ),
      apiKey: 'test-key',
      png: _png,
      prompt: 'pen talk',
      instruction: 'answer this',
      history: const [
        AiChatMessage(role: 'user', content: 'Earlier turns'),
        AiChatMessage(role: 'assistant', content: 'Understood'),
      ],
      contextPng: _png,
    )) {
      // Drain the stream; the request body is what this test inspects.
    }

    final json = jsonDecode(body) as Map<String, Object?>;
    final messages = json['messages'] as List;
    expect(messages, hasLength(4));
    expect(messages[0]['role'], 'system');
    expect(messages[1]['content'], contains('Earlier turns'));
    expect(messages[2]['role'], 'assistant');
    final content = messages[3]['content'] as List;
    final images = content
        .where((part) => part['type'] == 'image_url')
        .toList();
    expect(images, hasLength(2));
    final text = content.last['text'] as String;
    expect(text, contains('answer this'));
  });

  test('a 401 becomes an actionable message, not a raw stack', () async {
    final server = await _serve((request) async {
      request.response.statusCode = 401;
      request.response.write('{"error":{"message":"bad key"}}');
      await request.response.close();
    });
    addTearDown(() => server.close(force: true));

    final transcriber = Transcriber();
    addTearDown(transcriber.dispose);
    await expectLater(
      transcriber.transcribe(
        config: AiConfig(
          providerId: 'custom',
          baseUrl: 'http://127.0.0.1:${server.port}/v1',
          model: 'm',
        ),
        apiKey: 'wrong',
        png: _png,
        prompt: 'x',
        allowRepair: false,
      ),
      throwsA(
        isA<AiFailure>().having(
          (e) => e.message,
          'message',
          allOf(contains('401'), contains('Settings')),
        ),
      ),
    );
  });
}
