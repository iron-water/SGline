import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/core/ai/ai_config.dart';

void main() {
  test(
    'new providers do not change existing defaults or remove BYOK routes',
    () {
      expect(const AiConfig().providerId, 'dashscope');
      for (final id in [
        'dashscope',
        'openai',
        'openrouter',
        'siliconflow',
        'ollama',
        'magpie',
        'custom',
        'deepseek',
        'hy4',
      ]) {
        expect(AiProvider.byId(id).id, id);
      }
      expect(AiProvider.byId('hy4').baseUrl, isEmpty);
      expect(AiProvider.byId('hy4').defaultModel, isEmpty);
      expect(
        const AiConfig(
          providerId: 'hy4',
          baseUrl: 'http://localhost:8080/v1',
          model: 'custom/hy4-model',
        ).effectiveModel,
        'custom/hy4-model',
      );
    },
  );
  test(
    'saved custom choices round trip without secrets or silent model fallback',
    () {
      final original = const AiConfig(
        providerId: 'hy4',
        baseUrl: 'http://localhost:8080/v1',
        model: 'chosen-route',
      );
      final restored = AiConfig.fromJson(original.toJson());
      expect(restored.effectiveModel, 'chosen-route');
      expect(restored.effectiveBaseUrl, original.baseUrl);
      expect(original.toJson().keys, isNot(contains('apiKey')));
    },
  );
}
