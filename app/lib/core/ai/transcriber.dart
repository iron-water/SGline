import 'dart:async';
import 'dart:convert';
import 'dart:typed_data';

import 'package:http/http.dart' as http;

import 'ai_config.dart';
import 'ai_endpoint.dart';
import 'sse.dart';
import 'transcript.dart';

/// One text-only message in a chat history. Pen talk uses these to carry
/// earlier answers into the next request; images stay on the current turn.
class AiChatMessage {
  const AiChatMessage({required this.role, required this.content});

  final String role;
  final String content;

  Map<String, Object?> toJson() => {'role': role, 'content': content};
}

/// Streaming hand-written → LaTeX transcription over an OpenAI-compatible API.
///
/// The transcriber owns transport only: crop, insertion and error UX live in
/// the feature layer.
class Transcriber {
  Transcriber({
    http.Client? client,
    this.connectTimeout = const Duration(seconds: 20),
    this.idleTimeout = const Duration(seconds: 60),
  }) : _client = client ?? http.Client();

  final http.Client _client;
  final Duration connectTimeout;
  final Duration idleTimeout;

  /// Streams partial transcriptions. The returned stream completes with
  /// [TranscriptionResult] semantics via `onDone` of the final chunk list; use
  /// [transcribe] for the buffered version.
  Stream<String> stream({
    required AiConfig config,
    required String apiKey,
    required Uint8List png,
    required String prompt,
    String instruction = 'Transcribe the handwriting in this image.',
    bool repairPass = false,
    List<AiChatMessage> history = const [],
    Uint8List? contextPng,
  }) async* {
    final base = AiEndpoint.chatCompletions(config.effectiveBaseUrl);
    final request = http.Request('POST', Uri.parse(base))
      ..headers.addAll({
        'Content-Type': 'application/json',
        'Accept': 'text/event-stream',
        if (config.provider.needsKey || apiKey.isNotEmpty)
          'Authorization': 'Bearer $apiKey',
      })
      ..body = jsonEncode(
        _body(
          config,
          png,
          prompt,
          instruction,
          repairPass,
          history: history,
          contextPng: contextPng,
        ),
      );

    final http.StreamedResponse response;
    try {
      response = await _client.send(request).timeout(connectTimeout);
    } on TimeoutException {
      throw AiFailure('Connection timed out. Check the network and endpoint.');
    } on http.ClientException catch (e) {
      throw AiFailure('Network error: ${e.message}');
    }

    if (response.statusCode != 200) {
      final String body;
      try {
        body = await response.stream.bytesToString().timeout(idleTimeout);
      } on TimeoutException {
        throw AiFailure(
          'The provider stopped responding while reporting an error.',
        );
      }
      throw AiFailure(AiEndpoint.describeError(response.statusCode, body));
    }

    final decoder = SseDecoder();
    final contentType = response.headers['content-type'] ?? '';
    if (!contentType.contains('event-stream')) {
      // Non-streaming JSON response (some proxies ignore stream:true).
      final raw = await response.stream.bytesToString().timeout(idleTimeout);
      final text = _contentFromJson(raw);
      if (text != null) {
        yield text;
        return;
      }
      throw AiFailure('Unexpected response from the provider.');
    }

    // Consume the response directly so each decoded delta reaches the UI as
    // soon as the provider sends it. The previous controller/completer bridge
    // buffered the whole response until [DONE], which made the UI look stuck.
    try {
      await for (final text
          in utf8.decoder.bind(response.stream).timeout(idleTimeout)) {
        for (final delta in decoder.add(text)) {
          yield delta;
        }
        if (decoder.isDone) break;
      }
      for (final delta in decoder.finish()) {
        yield delta;
      }
      if (!decoder.isComplete) {
        throw AiFailure(
          'The provider response was interrupted before completion.',
        );
      }
    } on TimeoutException {
      throw AiFailure(
        'The provider stopped responding. Retry, or select a smaller region.',
      );
    } on StreamProviderError catch (e) {
      throw AiFailure(e.message);
    } on Exception catch (e) {
      throw AiFailure('Stream failed: $e');
    }
  }

  /// Buffered transcription with one repair pass and normalisation.
  Future<TranscriptionResult> transcribe({
    required AiConfig config,
    required String apiKey,
    required Uint8List png,
    required String prompt,
    String instruction = 'Transcribe the handwriting in this image.',
    bool allowRepair = true,
  }) async {
    final buffer = StringBuffer();
    await for (final delta in stream(
      config: config,
      apiKey: apiKey,
      png: png,
      prompt: prompt,
      instruction: instruction,
    )) {
      buffer.write(delta);
    }
    var raw = buffer.toString();
    var cleaned = TranscriptNormalizer.clean(raw);
    var repaired = false;

    if (allowRepair && _needsRepair(cleaned)) {
      final second = StringBuffer();
      await for (final delta in stream(
        config: config,
        apiKey: apiKey,
        png: png,
        prompt: prompt,
        instruction: instruction,
        repairPass: true,
      )) {
        second.write(delta);
      }
      final retry = TranscriptNormalizer.clean(second.toString());
      if (retry.isNotEmpty && !_needsRepair(retry)) {
        cleaned = retry;
        raw = second.toString();
        repaired = true;
      }
    }

    final chunks = TranscriptNormalizer.split(cleaned);
    final issues = [
      if (cleaned.trim().isEmpty) 'The model returned nothing.',
      for (final chunk in chunks)
        if (chunk.kind == TranscriptChunkKind.math)
          ...LatexSanity.problems(chunk.content),
    ];
    return TranscriptionResult(
      raw: raw,
      cleaned: cleaned,
      chunks: chunks,
      issues: issues,
      repaired: repaired,
      model: config.effectiveModel,
    );
  }

  /// A cheap connectivity probe that does not send an image.
  Future<String> testConnection({
    required AiConfig config,
    required String apiKey,
  }) async {
    final base = AiEndpoint.chatCompletions(config.effectiveBaseUrl);
    try {
      final response = await _client
          .post(
            Uri.parse(base),
            headers: {
              'Content-Type': 'application/json',
              if (apiKey.isNotEmpty) 'Authorization': 'Bearer $apiKey',
            },
            body: jsonEncode({
              'model': config.effectiveModel,
              'max_tokens': 1,
              'messages': [
                {'role': 'user', 'content': 'ping'},
              ],
            }),
          )
          .timeout(connectTimeout);
      if (response.statusCode == 200) return config.effectiveModel;
      throw AiFailure(
        AiEndpoint.describeError(response.statusCode, response.body),
      );
    } on TimeoutException {
      throw AiFailure('Connection timed out.');
    } on http.ClientException catch (e) {
      throw AiFailure('Network error: ${e.message}');
    }
  }

  bool _needsRepair(String cleaned) {
    if (cleaned.trim().isEmpty) return true;
    if (cleaned.contains('```')) return true;
    for (final chunk in TranscriptNormalizer.split(cleaned)) {
      if (chunk.kind == TranscriptChunkKind.math &&
          LatexSanity.problems(chunk.content).isNotEmpty) {
        return true;
      }
    }
    return false;
  }

  Map<String, Object?> _body(
    AiConfig config,
    Uint8List png,
    String prompt,
    String instruction,
    bool repairPass, {
    List<AiChatMessage> history = const [],
    Uint8List? contextPng,
  }) {
    final system = prompt.trim().isEmpty ? _fallbackPrompt : prompt.trim();
    // The crop to answer comes first: providers that only read one image still
    // see the question, and the optional page thumbnail is pure context.
    final images = [if (png.isNotEmpty) png, ?contextPng];
    return {
      'model': config.effectiveModel,
      'stream': true,
      'temperature': config.temperature,
      'max_tokens': config.maxTokens,
      'messages': [
        {'role': 'system', 'content': system},
        for (final message in history) message.toJson(),
        {
          'role': 'user',
          'content': images.isEmpty
              ? instruction
              : [
                  for (final image in images)
                    {
                      'type': 'image_url',
                      'image_url': {
                        'url': 'data:image/png;base64,${base64Encode(image)}',
                      },
                    },
                  {
                    'type': 'text',
                    'text': repairPass
                        ? '$instruction\n\nYour previous reply was not valid LaTeX. Return only the '
                              'transcription, with balanced braces and no code fences.'
                        : instruction,
                  },
                ],
        },
      ],
    };
  }

  static const _fallbackPrompt =
      'Transcribe the handwriting exactly. Wrap display math in \$\$ and inline math in \$. '
      'Do not solve or add commentary.';

  String? _contentFromJson(String raw) {
    try {
      final json = jsonDecode(raw);
      if (json is! Map) return null;
      final choices = json['choices'];
      if (choices is! List || choices.isEmpty) return null;
      final message = (choices.first as Map)['message'];
      if (message is Map && message['content'] is String) {
        return message['content'] as String;
      }
    } on FormatException {
      return null;
    } on TypeError {
      return null;
    }
    return null;
  }

  void dispose() => _client.close();
}

class AiFailure implements Exception {
  AiFailure(this.message);

  final String message;

  @override
  String toString() => message;
}

class TranscriptionResult {
  const TranscriptionResult({
    required this.raw,
    required this.cleaned,
    required this.chunks,
    required this.issues,
    required this.repaired,
    required this.model,
  });

  final String raw;
  final String cleaned;
  final List<TranscriptChunk> chunks;
  final List<String> issues;
  final bool repaired;
  final String model;

  bool get hasMath => chunks.any((c) => c.kind == TranscriptChunkKind.math);
  bool get isEmpty => cleaned.trim().isEmpty;
}
