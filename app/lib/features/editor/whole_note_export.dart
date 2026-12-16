import 'dart:async';
import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../core/ai/ai_config.dart';
import '../../core/ai/transcriber.dart';
import '../../core/model/note.dart';
import '../../l10n/app_localizations.dart';
import '../../ui/components/ink_icons.dart';
import '../settings/settings_controller.dart';
import 'export_service.dart';
import 'note_transcriber.dart';

/// Whole-note "handwriting → Markdown" export.
///
/// One request per inked page, live progress, cancel at any time. The result
/// can be copied, shared as a `.md`, or written next to the note, and is never
/// inserted into the note itself.
Future<void> runWholeNoteMarkdownExport({
  required BuildContext context,
  required WidgetRef ref,
  required NoteDoc doc,
}) async {
  final l10n = AppLocalizations.of(context);
  final messenger = ScaffoldMessenger.of(context);

  final settings = await ref.read(settingsProvider.future);
  final key = await ref.read(secureKeyStoreProvider).read();
  final keyPresent =
      !settings.ai.provider.needsKey || (key != null && key.isNotEmpty);
  if (!keyPresent || settings.ai.effectiveBaseUrl.trim().isEmpty) {
    if (!context.mounted) return;
    _showMissingKey(context, l10n);
    return;
  }
  if (doc.pages.every((p) => p.strokes.isEmpty)) {
    messenger.showSnackBar(SnackBar(content: Text(l10n.drawSomething)));
    return;
  }

  final prompt = await _loadPrompt(settings.ai);
  if (!context.mounted) return;

  final merged = await showDialog<String>(
    context: context,
    barrierDismissible: false,
    builder: (_) => WholeNoteTranscribeDialog(
      doc: doc,
      config: settings.ai,
      apiKey: key ?? '',
      prompt: prompt,
    ),
  );
  if (merged == null || !context.mounted) return;

  final action = await showModalBottomSheet<_MarkdownAction>(
    context: context,
    useSafeArea: true,
    isScrollControlled: true,
    builder: (_) => _MarkdownResultSheet(markdown: merged),
  );
  if (action == null || !context.mounted) return;

  switch (action) {
    case _MarkdownAction.copy:
      await Clipboard.setData(ClipboardData(text: merged));
      messenger.showSnackBar(SnackBar(content: Text(l10n.copy)));
    case _MarkdownAction.share:
      final path = await ExportService.saveMarkdownFile(
        title: doc.title,
        markdown: merged,
      );
      messenger.showSnackBar(SnackBar(content: Text(path)));
    case _MarkdownAction.saveToVault:
      try {
        final vault = await ref.read(vaultProvider.future);
        final relative = doc.relativePath;
        if (vault == null || relative == null) {
          throw StateError('No open vault for this note.');
        }
        final target = '$relative/export.md';
        await vault.writeRaw(target, utf8.encode(merged));
        messenger.showSnackBar(SnackBar(content: Text(target)));
      } on Exception catch (e) {
        messenger.showSnackBar(
          SnackBar(content: Text(l10n.errorSaveNote('$e'))),
        );
      }
  }
}

void _showMissingKey(BuildContext context, AppLocalizations l10n) {
  ScaffoldMessenger.of(context).showSnackBar(
    SnackBar(
      content: Text(l10n.aiNotConfigured),
      action: SnackBarAction(
        label: l10n.openAiSettings,
        onPressed: () => GoRouter.of(context).push('/settings'),
      ),
    ),
  );
}

Future<String> _loadPrompt(AiConfig config) async {
  if (config.systemPrompt.trim().isNotEmpty) return config.systemPrompt;
  return rootBundle.loadString('assets/prompts/ocr_v1.txt');
}

enum _MarkdownAction { copy, share, saveToVault }

/// Progress + cancel. Pops with the merged Markdown, or null when cancelled.
class WholeNoteTranscribeDialog extends ConsumerStatefulWidget {
  const WholeNoteTranscribeDialog({
    super.key,
    required this.doc,
    required this.config,
    required this.apiKey,
    required this.prompt,
  });

  final NoteDoc doc;
  final AiConfig config;
  final String apiKey;
  final String prompt;

  @override
  ConsumerState<WholeNoteTranscribeDialog> createState() =>
      _WholeNoteTranscribeDialogState();
}

class _WholeNoteTranscribeDialogState
    extends ConsumerState<WholeNoteTranscribeDialog> {
  final Transcriber _transcriber = Transcriber();
  late final NoteTranscriber _note = NoteTranscriber(transcriber: _transcriber);
  NoteTranscriptionProgress? _progress;
  String _draft = '';
  bool _cancelled = false;

  @override
  void initState() {
    super.initState();
    _run();
  }

  Future<void> _run() async {
    final outcomes = await _note.run(
      doc: widget.doc,
      config: widget.config,
      apiKey: widget.apiKey,
      prompt: widget.prompt,
      onProgress: (p) {
        if (!mounted) return;
        setState(() {
          _progress = p;
          if (p.partialText.isNotEmpty) _draft = p.partialText;
        });
      },
    );
    if (!mounted) return;

    final cancelled = _note.isCancelled;
    final done = outcomes.where((o) => o.ok).length;
    final failed = outcomes.where((o) => o.error != null).length;

    if (cancelled) {
      setState(() {
        _cancelled = true;
        _progress = NoteTranscriptionProgress(
          completed: outcomes.length,
          total: widget.doc.pages.length,
          pageNumber: outcomes.isEmpty ? 1 : outcomes.last.pageNumber,
        );
      });
      // Give the user a beat to see what was done, then hand back the partial
      // document instead of discarding paid work.
      await Future<void>.delayed(const Duration(milliseconds: 600));
      if (!mounted) return;
      if (done == 0) {
        Navigator.pop(context);
      } else {
        Navigator.pop(
          context,
          mergeNoteMarkdown(doc: widget.doc, pages: outcomes),
        );
      }
      return;
    }

    final merged = mergeNoteMarkdown(doc: widget.doc, pages: outcomes);
    final l10n = AppLocalizations.of(context);
    final messenger = ScaffoldMessenger.of(context);
    Navigator.pop(context, merged);
    messenger.showSnackBar(
      SnackBar(
        content: Text(
          failed == 0
              ? l10n.transcribeDone(done)
              : l10n.transcribePartial(done, widget.doc.pages.length, failed),
        ),
      ),
    );
  }

  @override
  void dispose() {
    _transcriber.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final l10n = AppLocalizations.of(context);
    final scheme = Theme.of(context).colorScheme;
    final progress = _progress;
    final done = progress?.completed ?? 0;
    final total = progress?.total ?? widget.doc.pages.length;

    return AlertDialog(
      title: Text(l10n.exportWholeNoteMarkdown),
      content: SizedBox(
        width: 440,
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            LinearProgressIndicator(
              value: total == 0 ? null : done / total,
              minHeight: 4,
              borderRadius: BorderRadius.circular(2),
            ),
            const SizedBox(height: 12),
            Text(
              _cancelled
                  ? l10n.transcribeCancelled(done, total)
                  : l10n.transcribingPage(
                      (progress?.pageNumber ?? 1).clamp(1, total),
                      total,
                    ),
            ),
            if (_draft.isNotEmpty) ...[
              const SizedBox(height: 12),
              Container(
                width: double.infinity,
                constraints: const BoxConstraints(maxHeight: 180),
                padding: const EdgeInsets.all(10),
                decoration: BoxDecoration(
                  color: scheme.surfaceContainerHighest.withValues(alpha: 0.4),
                  borderRadius: BorderRadius.circular(8),
                ),
                child: SingleChildScrollView(
                  child: Text(
                    _draft,
                    style: const TextStyle(
                      fontFamily: 'JetBrainsMono',
                      fontSize: 11.5,
                    ),
                  ),
                ),
              ),
            ],
          ],
        ),
      ),
      actions: [
        TextButton(
          onPressed: _cancelled
              ? null
              : () {
                  _note.cancel();
                  setState(() => _cancelled = true);
                },
          child: Text(l10n.transcribeCancel),
        ),
      ],
    );
  }
}

class _MarkdownResultSheet extends StatelessWidget {
  const _MarkdownResultSheet({required this.markdown});

  final String markdown;

  @override
  Widget build(BuildContext context) {
    final l10n = AppLocalizations.of(context);
    final scheme = Theme.of(context).colorScheme;
    return DraggableScrollableSheet(
      expand: false,
      initialChildSize: 0.7,
      minChildSize: 0.4,
      maxChildSize: 0.95,
      builder: (context, controller) => Column(
        children: [
          const SizedBox(height: 10),
          Container(
            width: 36,
            height: 4,
            decoration: BoxDecoration(
              color: scheme.outlineVariant,
              borderRadius: BorderRadius.circular(2),
            ),
          ),
          Padding(
            padding: const EdgeInsets.fromLTRB(20, 12, 20, 4),
            child: Row(
              children: [
                Icon(InkIcons.sparkle, size: 18, color: scheme.primary),
                const SizedBox(width: 10),
                Expanded(
                  child: Text(
                    l10n.exportWholeNoteMarkdown,
                    style: Theme.of(context).textTheme.titleMedium,
                  ),
                ),
              ],
            ),
          ),
          Expanded(
            child: SingleChildScrollView(
              controller: controller,
              padding: const EdgeInsets.fromLTRB(20, 8, 20, 16),
              child: SelectableText(
                markdown,
                style: const TextStyle(
                  fontFamily: 'JetBrainsMono',
                  fontSize: 12.5,
                  height: 1.55,
                ),
              ),
            ),
          ),
          const Divider(height: 1),
          Padding(
            padding: EdgeInsets.fromLTRB(
              16,
              10,
              16,
              10 + MediaQuery.paddingOf(context).bottom,
            ),
            child: Row(
              children: [
                Expanded(
                  child: OutlinedButton.icon(
                    onPressed: () =>
                        Navigator.pop(context, _MarkdownAction.copy),
                    icon: const Icon(InkIcons.copy, size: 16),
                    label: Text(l10n.copyMarkdown),
                  ),
                ),
                const SizedBox(width: 8),
                Expanded(
                  child: OutlinedButton.icon(
                    onPressed: () =>
                        Navigator.pop(context, _MarkdownAction.share),
                    icon: const Icon(InkIcons.export, size: 16),
                    label: Text(l10n.shareMarkdown),
                  ),
                ),
              ],
            ),
          ),
          Padding(
            padding: const EdgeInsets.fromLTRB(16, 0, 16, 12),
            child: SizedBox(
              width: double.infinity,
              child: FilledButton.icon(
                onPressed: () =>
                    Navigator.pop(context, _MarkdownAction.saveToVault),
                icon: const Icon(InkIcons.folder, size: 16),
                label: Text(l10n.saveToVault),
              ),
            ),
          ),
        ],
      ),
    );
  }
}
