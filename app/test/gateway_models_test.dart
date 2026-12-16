import 'dart:async';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/core/ai/ai_config.dart';
import 'package:sgline/core/ai/gateway_models.dart';

Future<HttpServer> _serve(Future<void> Function(HttpRequest) handler) async {
  final server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
  server.listen((request) {
    unawaited(handler(request));
  });
  return server;
}

void main() {
  group('modelsEndpoint', () {
    test('normalises host-only, /v1, trailing slash and /V1', () {
      expect(
        GatewayModels.modelsEndpoint('http://192.168.1.20:8080'),
        'http://192.168.1.20:8080/v1/models',
      );
      expect(
        GatewayModels.modelsEndpoint('http://192.168.1.20:8080/v1'),
        'http://192.168.1.20:8080/v1/models',
      );
      expect(
        GatewayModels.modelsEndpoint('http://192.168.1.20:8080/v1/'),
        'http://192.168.1.20:8080/v1/models',
      );
      expect(
        GatewayModels.modelsEndpoint('http://192.168.1.20:8080/V1'),
        'http://192.168.1.20:8080/V1/models',
      );
    });

    test('rejects junk and non-http schemes', () {
      expect(
        () => GatewayModels.modelsEndpoint('not a url'),
        throwsA(isA<GatewayException>()),
      );
      expect(
        () => GatewayModels.modelsEndpoint('file:///etc/passwd'),
        throwsA(isA<GatewayException>()),
      );
      expect(
        () => GatewayModels.modelsEndpoint(''),
        throwsA(isA<GatewayException>()),
      );
    });
  });

  group('fetch', () {
    test('parses OpenAI-style model lists and sends the bearer key', () async {
      final server = await _serve((request) async {
        expect(request.uri.path, '/v1/models');
        expect(request.headers.value('authorization'), 'Bearer lan-key');
        request.response.headers.contentType = ContentType.json;
        request.response.write('''
{"object":"list","data":[
  {"id":"qwen3-vl-plus","object":"model"},
  {"id":"qwen2.5vl:7b","name":"Qwen 2.5 VL 7B","object":"model"}
]}''');
        await request.response.close();
      });
      addTearDown(() => server.close(force: true));

      final models = await GatewayModels.fetch(
        baseUrl: 'http://127.0.0.1:${server.port}/v1',
        apiKey: 'lan-key',
      );
      expect(models.map((m) => m.id), ['qwen3-vl-plus', 'qwen2.5vl:7b']);
      expect(models.first.label, 'qwen3-vl-plus');
      expect(models.last.label, 'Qwen 2.5 VL 7B');
    });

    test('omits the authorization header when no key is set', () async {
      final server = await _serve((request) async {
        expect(request.headers.value('authorization'), isNull);
        request.response.headers.contentType = ContentType.json;
        request.response.write('{"data":[{"id":"m"}]}');
        await request.response.close();
      });
      addTearDown(() => server.close(force: true));

      final models = await GatewayModels.fetch(
        baseUrl: 'http://127.0.0.1:${server.port}',
      );
      expect(models.single.id, 'm');
    });

    test('surfaces a 401 as an actionable gateway error', () async {
      final server = await _serve((request) async {
        request.response.statusCode = 401;
        request.response.write('{"error":{"message":"bad key"}}');
        await request.response.close();
      });
      addTearDown(() => server.close(force: true));

      await expectLater(
        GatewayModels.fetch(baseUrl: 'http://127.0.0.1:${server.port}/v1'),
        throwsA(
          isA<GatewayException>().having(
            (e) => e.message,
            'message',
            contains('401'),
          ),
        ),
      );
    });

    test('rejects a body without a data list', () async {
      final server = await _serve((request) async {
        request.response.write('{"models":[]}');
        await request.response.close();
      });
      addTearDown(() => server.close(force: true));

      await expectLater(
        GatewayModels.fetch(baseUrl: 'http://127.0.0.1:${server.port}/v1'),
        throwsA(
          isA<GatewayException>().having(
            (e) => e.message,
            'message',
            contains('invalid /models'),
          ),
        ),
      );
    });

    test('rejects an empty model list', () async {
      final server = await _serve((request) async {
        request.response.write('{"data":[]}');
        await request.response.close();
      });
      addTearDown(() => server.close(force: true));

      await expectLater(
        GatewayModels.fetch(baseUrl: 'http://127.0.0.1:${server.port}/v1'),
        throwsA(isA<GatewayException>()),
      );
    });

    test('wraps an unreachable gateway in a GatewayException', () async {
      await expectLater(
        GatewayModels.fetch(
          baseUrl: 'http://127.0.0.1:1/v1',
          timeout: const Duration(seconds: 1),
        ),
        throwsA(isA<GatewayException>()),
      );
    });
  });

  test('Magpie preset needs no key and has no emulator-only default', () {
    final provider = AiProvider.byId('magpie');
    expect(provider.needsKey, isFalse);
    // A baked-in 10.0.2.2 default would silently point a real tablet at the
    // emulator loopback; the user must enter the computer's LAN address.
    expect(provider.baseUrl, isEmpty);
    expect(provider.hint, contains('192.168.'));
    expect(AiConfig(providerId: 'magpie').isConfigured, isTrue);
  });

  test('Magpie settings round-trip through JSON', () {
    const config = AiConfig(
      providerId: 'magpie',
      baseUrl: 'http://192.168.1.20:8080/v1',
      model: 'qwen3-vl-plus',
    );
    final restored = AiConfig.fromJson(config.toJson());
    expect(restored.providerId, 'magpie');
    expect(restored.effectiveBaseUrl, 'http://192.168.1.20:8080/v1');
    expect(restored.effectiveModel, 'qwen3-vl-plus');
  });
}
