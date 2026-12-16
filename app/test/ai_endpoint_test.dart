import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/core/ai/ai_endpoint.dart';

void main() {
  test('accepts /v1, trailing slash, host-only and full path', () {
    expect(
      AiEndpoint.chatCompletions('https://api.x.com/v1'),
      'https://api.x.com/v1/chat/completions',
    );
    expect(
      AiEndpoint.chatCompletions('https://api.x.com/v1/'),
      'https://api.x.com/v1/chat/completions',
    );
    expect(
      AiEndpoint.chatCompletions('https://api.x.com'),
      'https://api.x.com/v1/chat/completions',
    );
    expect(
      AiEndpoint.chatCompletions('https://api.x.com/v1/chat/completions'),
      'https://api.x.com/v1/chat/completions',
    );
    expect(
      AiEndpoint.chatCompletions('http://10.0.2.2:8765/v1'),
      'http://10.0.2.2:8765/v1/chat/completions',
    );
  });

  test('normalises an auto-capitalised /V1 from a mobile keyboard', () {
    expect(
      AiEndpoint.chatCompletions('http://10.0.2.2:8765/V1'),
      'http://10.0.2.2:8765/V1/chat/completions',
    );
  });

  test('rejects non-http schemes and junk', () {
    expect(
      () => AiEndpoint.chatCompletions('file:///etc/passwd'),
      throwsA(isA<EndpointError>()),
    );
    expect(
      () => AiEndpoint.chatCompletions('not a url'),
      throwsA(isA<EndpointError>()),
    );
    expect(() => AiEndpoint.chatCompletions(''), throwsA(isA<EndpointError>()));
  });
}
