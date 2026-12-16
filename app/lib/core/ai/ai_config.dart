/// OpenAI-compatible provider presets. All of them speak
/// `POST <base>/chat/completions` with multimodal `content` arrays.
class AiProvider {
  const AiProvider({
    required this.id,
    required this.label,
    required this.baseUrl,
    required this.defaultModel,
    this.needsKey = true,
    this.hint = '',
  });

  final String id;
  final String label;
  final String baseUrl;
  final String defaultModel;
  final bool needsKey;
  final String hint;

  static const presets = <AiProvider>[
    AiProvider(
      id: 'dashscope',
      label: 'DashScope (Qwen)',
      baseUrl: 'https://dashscope.aliyuncs.com/compatible-mode/v1',
      defaultModel: 'qwen3-vl-plus',
      hint: 'Alibaba Cloud Model Studio key (sk-…)',
    ),
    AiProvider(
      id: 'openai',
      label: 'OpenAI',
      baseUrl: 'https://api.openai.com/v1',
      defaultModel: 'gpt-5-vision',
      hint: 'OpenAI API key (sk-…)',
    ),
    AiProvider(
      id: 'openrouter',
      label: 'OpenRouter',
      baseUrl: 'https://openrouter.ai/api/v1',
      defaultModel: 'qwen/qwen3-vl-235b-a22b-instruct',
      hint: 'OpenRouter key (sk-or-…)',
    ),
    AiProvider(
      id: 'siliconflow',
      label: 'SiliconFlow',
      baseUrl: 'https://api.siliconflow.cn/v1',
      defaultModel: 'Qwen/Qwen3-VL-32B-Instruct',
      hint: 'SiliconFlow key (sk-…)',
    ),
    AiProvider(
      id: 'ollama',
      label: 'Ollama (local)',
      baseUrl: 'http://localhost:11434/v1',
      defaultModel: 'qwen2.5vl:7b',
      needsKey: false,
      hint: 'No key needed for a local server',
    ),
    AiProvider(
      id: 'magpie',
      label: 'Magpie (LAN gateway)',
      baseUrl: '',
      defaultModel: '',
      needsKey: false,
      hint: 'Computer LAN address, for example http://192.168.1.20:8080/v1',
    ),
    AiProvider(
      id: 'deepseek',
      label: 'DeepSeek',
      baseUrl: 'https://api.deepseek.com/v1',
      defaultModel: 'deepseek-chat',
      hint: 'DeepSeek API key; handwriting requires an image-capable route',
    ),
    AiProvider(
      id: 'hy4',
      label: 'HY4 (compatible gateway)',
      baseUrl: '',
      defaultModel: '',
      needsKey: false,
      hint: 'Use your gateway address and select its advertised HY4 model',
    ),
    AiProvider(
      id: 'custom',
      label: 'Custom endpoint',
      baseUrl: '',
      defaultModel: '',
      hint: 'Any OpenAI-compatible /chat/completions endpoint',
    ),
  ];

  static AiProvider byId(String id) =>
      presets.firstWhere((p) => p.id == id, orElse: () => presets.first);
}

/// The user's AI settings. The API key is NOT stored here: it lives in the
/// platform keystore and is injected when a request is built.
class AiConfig {
  const AiConfig({
    this.providerId = 'dashscope',
    this.baseUrl = '',
    this.model = '',
    this.systemPrompt = '',
    this.temperature = 0.1,
    this.maxTokens = 4096,
    this.hasKey = false,
  });

  final String providerId;

  /// Empty means "use the preset base URL".
  final String baseUrl;

  /// Empty means "use the preset default model".
  final String model;

  /// Empty means "use the bundled prompt".
  final String systemPrompt;
  final double temperature;
  final int maxTokens;

  /// Whether a key exists in the keystore (never the key itself).
  final bool hasKey;

  AiProvider get provider => AiProvider.byId(providerId);
  String get effectiveBaseUrl =>
      baseUrl.trim().isEmpty ? provider.baseUrl : baseUrl.trim();
  String get effectiveModel =>
      model.trim().isEmpty ? provider.defaultModel : model.trim();
  bool get isConfigured => hasKey || !provider.needsKey;

  AiConfig copyWith({
    String? providerId,
    String? baseUrl,
    String? model,
    String? systemPrompt,
    double? temperature,
    int? maxTokens,
    bool? hasKey,
  }) => AiConfig(
    providerId: providerId ?? this.providerId,
    baseUrl: baseUrl ?? this.baseUrl,
    model: model ?? this.model,
    systemPrompt: systemPrompt ?? this.systemPrompt,
    temperature: temperature ?? this.temperature,
    maxTokens: maxTokens ?? this.maxTokens,
    hasKey: hasKey ?? this.hasKey,
  );

  Map<String, Object?> toJson() => {
    'provider': providerId,
    'baseUrl': baseUrl,
    'model': model,
    'prompt': systemPrompt,
    'temperature': temperature,
    'maxTokens': maxTokens,
  };

  static AiConfig fromJson(Object? json) {
    if (json is! Map) return const AiConfig();
    return AiConfig(
      providerId: json['provider'] is String
          ? json['provider'] as String
          : 'dashscope',
      baseUrl: json['baseUrl'] is String ? json['baseUrl'] as String : '',
      model: json['model'] is String ? json['model'] as String : '',
      systemPrompt: json['prompt'] is String ? json['prompt'] as String : '',
      temperature: (json['temperature'] as num?)?.toDouble() ?? 0.1,
      maxTokens: (json['maxTokens'] as num?)?.toInt() ?? 4096,
    );
  }
}
