import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../core/ai/ai_config.dart';
import '../../core/ai/ai_endpoint.dart';
import '../../core/ai/gateway_models.dart';
import '../../core/ai/pen_talk.dart';
import '../../core/ai/transcriber.dart';
import '../../core/model/page.dart';
import '../../l10n/app_localizations.dart';
import '../../ui/components/ink_icons.dart';
import '../../ui/theme/palette.dart';
import 'app_settings.dart';
import 'settings_controller.dart';

class SettingsScreen extends ConsumerStatefulWidget {
  const SettingsScreen({super.key});

  @override
  ConsumerState<SettingsScreen> createState() => _SettingsScreenState();
}

class _SettingsScreenState extends ConsumerState<SettingsScreen> {
  final _endpoint = TextEditingController();
  final _key = TextEditingController();
  final _model = TextEditingController();
  final _prompt = TextEditingController();
  bool _bound = false;
  bool _obscureKey = true;
  bool _testing = false;
  bool _discoveringModels = false;
  bool _hasKey = false;
  List<GatewayModel> _gatewayModels = const [];
  String? _gatewayError;

  @override
  void initState() {
    super.initState();
    Future<void>.microtask(() async {
      final store = ref.read(secureKeyStoreProvider);
      final existing = await store.read();
      if (!mounted) return;
      setState(() => _hasKey = existing != null && existing.isNotEmpty);
    });
  }

  @override
  void dispose() {
    _endpoint.dispose();
    _key.dispose();
    _model.dispose();
    _prompt.dispose();
    super.dispose();
  }

  Future<void> _saveAi(AppSettings settings) async {
    final notifier = ref.read(settingsProvider.notifier);
    final store = ref.read(secureKeyStoreProvider);
    final key = _key.text;
    final endpoint = _endpoint.text.trim();
    final model = _model.text.trim();
    final prompt = _prompt.text;
    var hasKey = _hasKey;
    if (key.trim().isNotEmpty) {
      await store.write(key);
      hasKey = true;
      if (mounted) {
        setState(() {
          _hasKey = true;
          _key.clear();
        });
      }
    }
    final ai = settings.ai.copyWith(
      baseUrl: endpoint,
      model: model,
      systemPrompt: prompt,
      hasKey: hasKey,
    );
    await notifier.updateAi(ai);
  }

  Future<void> _discoverMagpieModels(AppSettings settings) async {
    final messenger = ScaffoldMessenger.of(context);
    setState(() {
      _discoveringModels = true;
      _gatewayError = null;
    });
    try {
      await _saveAi(settings);
      if (!mounted) return;
      final key = await ref.read(secureKeyStoreProvider).read() ?? '';
      if (!mounted) return;
      final models = await GatewayModels.fetch(
        baseUrl: _endpoint.text,
        apiKey: key,
      );
      if (!mounted) return;
      // One click should leave the gateway usable: if no model is chosen yet,
      // take the first one the gateway advertises and persist it.
      final pickedFirst = _model.text.trim().isEmpty;
      setState(() {
        _gatewayModels = models;
        if (pickedFirst) _model.text = models.first.id;
      });
      if (pickedFirst) await _saveAi(settings);
      messenger.showSnackBar(
        SnackBar(content: Text('Magpie: ${models.length} models available.')),
      );
    } on GatewayException catch (error) {
      if (!mounted) return;
      setState(() => _gatewayError = error.message);
      messenger.showSnackBar(SnackBar(content: Text(error.message)));
    } finally {
      if (mounted) setState(() => _discoveringModels = false);
    }
  }

  Future<void> _testConnection(AppSettings settings) async {
    final l10n = AppLocalizations.of(context);
    final messenger = ScaffoldMessenger.of(context);
    setState(() => _testing = true);
    try {
      await _saveAi(settings);
      if (!mounted) return;
      final fresh = await ref.read(settingsProvider.future);
      if (!mounted) return;
      final key = await ref.read(secureKeyStoreProvider).read() ?? '';
      if (!mounted) return;
      final model = await Transcriber().testConnection(
        config: fresh.ai,
        apiKey: key,
      );
      if (!mounted) return;
      messenger.showSnackBar(SnackBar(content: Text(l10n.connectionOk(model))));
    } on AiFailure catch (e) {
      if (!mounted) return;
      messenger.showSnackBar(SnackBar(content: Text(e.message)));
    } on EndpointError catch (e) {
      if (!mounted) return;
      messenger.showSnackBar(SnackBar(content: Text(e.message)));
    } finally {
      if (mounted) setState(() => _testing = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final l10n = AppLocalizations.of(context);
    final settingsAsync = ref.watch(settingsProvider);
    return Scaffold(
      appBar: AppBar(
        leading: IconButton(
          icon: const Icon(InkIcons.back),
          onPressed: () => context.pop(),
        ),
        title: Text(l10n.settings),
      ),
      body: settingsAsync.when(
        loading: () => const Center(child: CircularProgressIndicator()),
        error: (error, _) => Center(child: Text('$error')),
        data: (settings) {
          if (!_bound) {
            _endpoint.text = settings.ai.baseUrl;
            _model.text = settings.ai.model;
            _prompt.text = settings.ai.systemPrompt;
            _bound = true;
          }
          return ListView(
            padding: const EdgeInsets.fromLTRB(20, 8, 20, 40),
            children: [
              _Section(
                title: l10n.appearance,
                icon: InkIcons.eye,
                children: [
                  _ThemePicker(
                    value: settings.themeMode,
                    onChanged: ref.read(settingsProvider.notifier).setThemeMode,
                  ),
                  const SizedBox(height: 14),
                  Text(
                    l10n.paperStyle,
                    style: Theme.of(context).textTheme.labelLarge,
                  ),
                  const SizedBox(height: 8),
                  Wrap(
                    spacing: 8,
                    runSpacing: 8,
                    children: [
                      for (final paper in PaperKind.values)
                        ChoiceChip(
                          label: Text(_paperLabel(l10n, paper)),
                          selected: settings.defaultPaper == paper,
                          onSelected: (_) => ref
                              .read(settingsProvider.notifier)
                              .setPaper(paper),
                        ),
                    ],
                  ),
                  const SizedBox(height: 12),
                  Text(
                    'Paper tone',
                    style: Theme.of(context).textTheme.labelLarge,
                  ),
                  const SizedBox(height: 8),
                  Wrap(
                    spacing: 10,
                    children: [
                      for (final entry in Palette.paperTones.entries)
                        InkWell(
                          borderRadius: BorderRadius.circular(20),
                          onTap: () => ref
                              .read(settingsProvider.notifier)
                              .setPaperTone(entry.key),
                          child: Container(
                            width: 34,
                            height: 34,
                            decoration: BoxDecoration(
                              color: entry.value,
                              shape: BoxShape.circle,
                              border: Border.all(
                                color: settings.paperTone == entry.key
                                    ? Theme.of(context).colorScheme.primary
                                    : Theme.of(context)
                                          .colorScheme
                                          .outlineVariant,
                                width: settings.paperTone == entry.key
                                    ? 2.4
                                    : 1,
                              ),
                            ),
                          ),
                        ),
                    ],
                  ),
                ],
              ),
              const SizedBox(height: 14),
              _Section(
                title: l10n.handwriting,
                icon: InkIcons.pen,
                children: [
                  SwitchListTile(
                    contentPadding: EdgeInsets.zero,
                    value: settings.penOnly,
                    onChanged: ref.read(settingsProvider.notifier).setPenOnly,
                    title: Text(l10n.penOnly),
                    subtitle: Text(l10n.penOnlyHint),
                  ),
                  const Divider(height: 1),
                  SwitchListTile(
                    contentPadding: EdgeInsets.zero,
                    value: settings.reduceMotion,
                    onChanged: ref
                        .read(settingsProvider.notifier)
                        .setReduceMotion,
                    title: const Text('Reduce motion'),
                  ),
                  SwitchListTile(
                    contentPadding: EdgeInsets.zero,
                    value: settings.showCanvasGuides,
                    onChanged: ref
                        .read(settingsProvider.notifier)
                        .setShowCanvasGuides,
                    title: Text(l10n.showGuideLines),
                    subtitle: Text(l10n.guideLinesHint),
                  ),
                ],
              ),
              const SizedBox(height: 14),
              _Section(
                title: l10n.ai,
                icon: InkIcons.sparkle,
                children: [
                  Text(
                    l10n.aiProvider,
                    style: Theme.of(context).textTheme.labelLarge,
                  ),
                  const SizedBox(height: 8),
                  DropdownButtonFormField<String>(
                    initialValue: settings.ai.providerId,
                    items: [
                      for (final provider in AiProvider.presets)
                        DropdownMenuItem(
                          value: provider.id,
                          child: Text(provider.label),
                        ),
                    ],
                    onChanged: (value) async {
                      if (value == null) return;
                      final provider = AiProvider.byId(value);
                      _endpoint.text = '';
                      _model.text = '';
                      setState(() {
                        _gatewayModels = const [];
                        _gatewayError = null;
                      });
                      await ref
                          .read(settingsProvider.notifier)
                          .updateAi(
                            settings.ai.copyWith(
                              providerId: value,
                              baseUrl: '',
                              model: provider.defaultModel,
                            ),
                          );
                    },
                  ),
                  const SizedBox(height: 12),
                  TextField(
                    controller: _endpoint,
                    // URLs are never capitalised; the platform keyboard would
                    // otherwise turn `/v1` into `/V1` on the first character.
                    textCapitalization: TextCapitalization.none,
                    autocorrect: false,
                    enableSuggestions: false,
                    decoration: InputDecoration(
                      labelText: l10n.aiEndpoint,
                      hintText:
                          {'magpie', 'hy4'}.contains(settings.ai.providerId)
                          ? settings.ai.provider.hint
                          : settings.ai.provider.baseUrl.isEmpty
                          ? 'https://…'
                          : settings.ai.provider.baseUrl,
                      helperText: l10n.aiEndpointHint,
                    ),
                    keyboardType: TextInputType.url,
                    onSubmitted: (_) => _saveAi(settings),
                  ),
                  const SizedBox(height: 12),
                  TextField(
                    controller: _key,
                    textCapitalization: TextCapitalization.none,
                    autocorrect: false,
                    enableSuggestions: false,
                    obscureText: _obscureKey,
                    decoration: InputDecoration(
                      labelText: l10n.aiKey,
                      hintText: _hasKey
                          ? l10n.aiKeyStored
                          : settings.ai.provider.hint,
                      suffixIcon: Row(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          IconButton(
                            icon: Icon(
                              _obscureKey ? InkIcons.eyeClosed : InkIcons.eye,
                              size: 18,
                            ),
                            onPressed: () =>
                                setState(() => _obscureKey = !_obscureKey),
                          ),
                          if (_hasKey)
                            IconButton(
                              tooltip: l10n.removeKey,
                              icon: const Icon(InkIcons.trash, size: 18),
                              onPressed: () async {
                                await ref.read(secureKeyStoreProvider).clear();
                                if (mounted) setState(() => _hasKey = false);
                              },
                            ),
                        ],
                      ),
                    ),
                    onSubmitted: (_) => _saveAi(settings),
                  ),
                  const SizedBox(height: 12),
                  if ({'magpie', 'hy4'}.contains(settings.ai.providerId) &&
                      _gatewayModels.isNotEmpty)
                    DropdownButtonFormField<String>(
                      // Rebuild the field when discovery returns a new list so
                      // a previously selected model cannot go stale.
                      key: ValueKey(
                        _gatewayModels.map((model) => model.id).join('|'),
                      ),
                      initialValue:
                          _gatewayModels.any((model) => model.id == _model.text)
                          ? _model.text
                          : null,
                      decoration: InputDecoration(labelText: l10n.aiModel),
                      hint: Text(l10n.discoverModels),
                      items: [
                        for (final model in _gatewayModels)
                          DropdownMenuItem(
                            value: model.id,
                            child: Text(model.label),
                          ),
                      ],
                      onChanged: (value) async {
                        if (value == null) return;
                        setState(() => _model.text = value);
                        await _saveAi(settings);
                      },
                    )
                  else
                    TextField(
                      controller: _model,
                      textCapitalization: TextCapitalization.none,
                      autocorrect: false,
                      enableSuggestions: false,
                      decoration: InputDecoration(
                        labelText: l10n.aiModel,
                        hintText: settings.ai.provider.defaultModel,
                      ),
                      onSubmitted: (_) => _saveAi(settings),
                    ),
                  if ({'magpie', 'hy4'}.contains(settings.ai.providerId)) ...[
                    const SizedBox(height: 8),
                    Align(
                      alignment: Alignment.centerLeft,
                      child: OutlinedButton.icon(
                        onPressed: _discoveringModels
                            ? null
                            : () => _discoverMagpieModels(settings),
                        icon: _discoveringModels
                            ? const SizedBox(
                                width: 14,
                                height: 14,
                                child: CircularProgressIndicator(
                                  strokeWidth: 2,
                                ),
                              )
                            : const Icon(InkIcons.refresh, size: 16),
                        label: Text(l10n.discoverModels),
                      ),
                    ),
                    if (_gatewayError != null) ...[
                      const SizedBox(height: 4),
                      Text(
                        _gatewayError!,
                        style: TextStyle(
                          color: Theme.of(context).colorScheme.error,
                          fontSize: 12,
                        ),
                      ),
                    ],
                  ],
                  const SizedBox(height: 12),
                  TextField(
                    controller: _prompt,
                    minLines: 3,
                    maxLines: 6,
                    decoration: InputDecoration(
                      labelText: l10n.aiPrompt,
                      hintText: l10n.aiPromptHint,
                    ),
                  ),
                  const SizedBox(height: 12),
                  Row(
                    children: [
                      FilledButton.tonalIcon(
                        onPressed: _testing
                            ? null
                            : () => _testConnection(settings),
                        icon: _testing
                            ? const SizedBox(
                                width: 14,
                                height: 14,
                                child: CircularProgressIndicator(
                                  strokeWidth: 2,
                                ),
                              )
                            : const Icon(InkIcons.key, size: 16),
                        label: Text(l10n.testConnection),
                      ),
                      const SizedBox(width: 10),
                      TextButton(
                        onPressed: () => _saveAi(settings),
                        child: Text(l10n.save),
                      ),
                    ],
                  ),
                ],
              ),
              const SizedBox(height: 14),
              _Section(
                title: l10n.penTalkTitle,
                icon: InkIcons.sparkle,
                children: [
                  Text(
                    l10n.penTalkSettingsHint,
                    style: TextStyle(
                      fontSize: 12.5,
                      color: Theme.of(context).colorScheme.onSurfaceVariant,
                      height: 1.5,
                    ),
                  ),
                  const SizedBox(height: 12),
                  DropdownButtonFormField<PenTalkMode>(
                    initialValue: settings.penTalkMode,
                    decoration: InputDecoration(
                      labelText: l10n.penTalkDefaultMode,
                      isDense: true,
                    ),
                    items: [
                      for (final mode in PenTalkMode.values)
                        DropdownMenuItem(
                          value: mode,
                          child: Text(_penTalkModeLabel(l10n, mode)),
                        ),
                    ],
                    onChanged: (mode) {
                      if (mode == null) return;
                      ref.read(settingsProvider.notifier).setPenTalkMode(mode);
                    },
                  ),
                  const SizedBox(height: 12),
                  DropdownButtonFormField<PenTalkDetail>(
                    initialValue: settings.penTalkDetail,
                    decoration: InputDecoration(
                      labelText: l10n.penTalkDetail,
                      isDense: true,
                    ),
                    items: [
                      for (final detail in PenTalkDetail.values)
                        DropdownMenuItem(
                          value: detail,
                          child: Text(_penTalkDetailLabel(l10n, detail)),
                        ),
                    ],
                    onChanged: (detail) {
                      if (detail == null) return;
                      ref
                          .read(settingsProvider.notifier)
                          .setPenTalkDetail(detail);
                    },
                  ),
                  const SizedBox(height: 12),
                  DropdownButtonFormField<PenTalkLanguage>(
                    initialValue: settings.penTalkLanguage,
                    decoration: InputDecoration(
                      labelText: l10n.penTalkLanguage,
                      isDense: true,
                    ),
                    items: [
                      for (final language in PenTalkLanguage.values)
                        DropdownMenuItem(
                          value: language,
                          child: Text(_penTalkLanguageLabel(l10n, language)),
                        ),
                    ],
                    onChanged: (language) {
                      if (language == null) return;
                      ref
                          .read(settingsProvider.notifier)
                          .setPenTalkLanguage(language);
                    },
                  ),
                ],
              ),
              const SizedBox(height: 14),
              _Section(
                title: l10n.vault,
                icon: InkIcons.folder,
                children: [
                  SelectableText(
                    settings.vaultPath ?? '—',
                    style: const TextStyle(fontSize: 12.5),
                  ),
                  const SizedBox(height: 8),
                  Text(
                    l10n.vaultExplanation,
                    style: TextStyle(
                      fontSize: 12.5,
                      color: Theme.of(context).colorScheme.onSurfaceVariant,
                      height: 1.5,
                    ),
                  ),
                ],
              ),
              const SizedBox(height: 14),
              _Section(
                title: l10n.about,
                icon: InkIcons.library,
                children: [
                  const Text('SGline 0.1.0 — open file format v1'),
                  const SizedBox(height: 6),
                  Text(
                    'Ink is stored as vector JSON next to a Markdown note. '
                    'Nothing is locked in a database.',
                    style: TextStyle(
                      fontSize: 12.5,
                      color: Theme.of(context).colorScheme.onSurfaceVariant,
                      height: 1.5,
                    ),
                  ),
                ],
              ),
            ],
          );
        },
      ),
    );
  }

  static String _paperLabel(AppLocalizations l10n, PaperKind paper) =>
      switch (paper) {
        PaperKind.blank => l10n.paperBlank,
        PaperKind.dot => l10n.paperDot,
        PaperKind.rule => l10n.paperRule,
        PaperKind.grid => l10n.paperGrid,
        PaperKind.graph => l10n.paperGraph,
      };

  static String _penTalkModeLabel(AppLocalizations l10n, PenTalkMode mode) =>
      switch (mode) {
        PenTalkMode.solve => l10n.penTalkModeSolve,
        PenTalkMode.hint => l10n.penTalkModeHint,
        PenTalkMode.check => l10n.penTalkModeCheck,
        PenTalkMode.explain => l10n.penTalkModeExplain,
      };

  static String _penTalkDetailLabel(
    AppLocalizations l10n,
    PenTalkDetail detail,
  ) => switch (detail) {
    PenTalkDetail.concise => l10n.penTalkDetailConcise,
    PenTalkDetail.detailed => l10n.penTalkDetailDetailed,
  };

  static String _penTalkLanguageLabel(
    AppLocalizations l10n,
    PenTalkLanguage language,
  ) => switch (language) {
    PenTalkLanguage.auto => l10n.penTalkLanguageAuto,
    PenTalkLanguage.zh => l10n.penTalkLanguageZh,
    PenTalkLanguage.en => l10n.penTalkLanguageEn,
  };
}

class _Section extends StatelessWidget {
  const _Section({
    required this.title,
    required this.icon,
    required this.children,
  });

  final String title;
  final IconData icon;
  final List<Widget> children;

  @override
  Widget build(BuildContext context) {
    return Card(
      child: Padding(
        padding: const EdgeInsets.fromLTRB(16, 14, 16, 16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Icon(
                  icon,
                  size: 17,
                  color: Theme.of(context).colorScheme.primary,
                ),
                const SizedBox(width: 8),
                Text(title, style: Theme.of(context).textTheme.titleMedium),
              ],
            ),
            const SizedBox(height: 14),
            ...children,
          ],
        ),
      ),
    );
  }
}

class _ThemePicker extends StatelessWidget {
  const _ThemePicker({required this.value, required this.onChanged});

  final ThemeMode value;
  final void Function(ThemeMode) onChanged;

  @override
  Widget build(BuildContext context) {
    final l10n = AppLocalizations.of(context);
    return SegmentedButton<ThemeMode>(
      segments: [
        ButtonSegment(value: ThemeMode.system, label: Text(l10n.themeSystem)),
        ButtonSegment(value: ThemeMode.light, label: Text(l10n.themeLight)),
        ButtonSegment(value: ThemeMode.dark, label: Text(l10n.themeDark)),
      ],
      selected: {value},
      onSelectionChanged: (selection) => onChanged(selection.first),
    );
  }
}
