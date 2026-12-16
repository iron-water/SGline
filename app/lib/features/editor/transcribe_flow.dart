import 'dart:async';

import 'dart:ui' show ImageByteFormat;

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../core/ai/ai_config.dart';
import '../../core/ai/ai_endpoint.dart';
import '../../core/ai/transcriber.dart';
import '../../core/ai/transcript.dart';
import '../../core/model/block.dart';
import '../../core/model/ids.dart';
import '../../core/model/page.dart';
import '../../l10n/app_localizations.dart';
import '../../ink/render/ink_painter.dart';
import '../../ink/render/transcribe_crop.dart';
import '../settings/settings_controller.dart';
import 'editor_controller.dart';
import 'export_service.dart';
import 'transcribe_sheet.dart';

/// Crop the selected ink, stream a transcription, then let the user insert or
/// replace. Cancelling or failing never touches the note.
Future<void> runTranscribeFlow({
  required BuildContext context,
  required WidgetRef ref,
  required EditorController controller,
  required NotePage page,
  required Set<String> selectedIds,
}) async {
  final l10n = AppLocalizations.of(context);
  final messenger = ScaffoldMessenger.of(context);

  final settings = await ref.read(settingsProvider.future);
  // Ask the keystore itself: a cached "hasKey" flag can be stale (e.g. after a
  // restore or a settings file edit), and failing here would be a dead end.
  final key = await ref.read(secureKeyStoreProvider).read();
  final baseUrl = settings.ai.effectiveBaseUrl.trim();
  final keyPresent =
      !settings.ai.provider.needsKey || (key != null && key.isNotEmpty);
  if (!keyPresent || baseUrl.isEmpty) {
    if (!context.mounted) return;
    _showMissingKey(context, ref, l10n);
    return;
  }
  // No selection means "transcribe the whole page": one tap, no marquee. A
  // selection narrows the crop, which is only needed to redo one formula.
  final wholePage = selectedIds.isEmpty;
  final crop = TranscribeCrop.forPage(page, selectedIds);
  if (crop == null) {
    messenger.showSnackBar(SnackBar(content: Text(l10n.drawSomething)));
    return;
  }

  final prompt = await _loadPrompt(settings.ai);
  if (!context.mounted) return;

  final scale = TranscribeCrop.scaleFor(crop, wholePage: wholePage);
  final result = await showDialog<TranscriptionResult>(
    context: context,
    barrierDismissible: false,
    builder: (_) => TranscribeDialog(
      config: settings.ai,
      apiKey: key ?? '',
      prompt: prompt,
      imageFuture: () async {
        final image = await InkRasterizer.renderRegion(
          page,
          crop,
          scale: scale,
          // A lasso transcription must not include unselected neighbours in
          // the same padded crop.
          onlyStrokeIds: selectedIds.isEmpty ? null : selectedIds,
        );
        final data = await image.toByteData(format: ImageByteFormat.png);
        image.dispose();
        return data!.buffer.asUint8List();
      },
    ),
  );
  if (result == null || !context.mounted) return;

  final action = await showModalBottomSheet<TranscribeAction>(
    context: context,
    useSafeArea: true,
    isScrollControlled: true,
    builder: (_) => TranscribeSheet(result: result, inkSelected: true),
  );
  if (action == null || !context.mounted) return;

  switch (action) {
    case TranscribeAction.copy:
      await Clipboard.setData(ClipboardData(text: result.cleaned));
      messenger.showSnackBar(SnackBar(content: Text(l10n.copy)));
    case TranscribeAction.saveMarkdown:
      final path = await ExportService.saveMarkdownFile(
        title: controller.current?.doc.title ?? 'note',
        markdown: result.cleaned,
      );
      messenger.showSnackBar(SnackBar(content: Text(path)));
    case TranscribeAction.insert:
      _insertChunks(controller, page, result, selectedIds: selectedIds);
    case TranscribeAction.replace:
      _insertChunks(controller, page, result, selectedIds: selectedIds);
      // Whole-page runs replace every stroke on the page; a crop replaces only
      // the strokes the user selected.
      final ids = wholePage
          ? page.strokes.map((s) => s.id).toSet()
          : selectedIds;
      controller.removeStrokes(ids);
      controller.clearSelection();
  }
}

void _showMissingKey(
  BuildContext context,
  WidgetRef ref,
  AppLocalizations l10n,
) {
  ScaffoldMessenger.of(context).showSnackBar(
    SnackBar(
      content: Text(l10n.aiNotConfigured),
      action: SnackBarAction(
        label: l10n.openAiSettings,
        // go_router owns the stack; a named route would not resolve here.
        onPressed: () => GoRouter.of(context).push('/settings'),
      ),
    ),
  );
}

Future<String> _loadPrompt(AiConfig config) async {
  if (config.systemPrompt.trim().isNotEmpty) return config.systemPrompt;
  final data = await rootBundle.loadString('assets/prompts/ocr_v1.txt');
  return data;
}

/// Places transcribed chunks below the ink region as collapsed blocks.
void _insertChunks(
  EditorController controller,
  NotePage page,
  TranscriptionResult result, {
  Set<String> selectedIds = const {},
}) {
  final editor = controller.current;
  if (editor == null) return;
  final bounds = selectedIds.isEmpty
      ? page.inkBounds
      : _selectedBounds(page, selectedIds);
  var y = bounds == null ? 120.0 : bounds[3] + 24;
  final width = page.width - 96;
  final chunks = result.chunks.isEmpty
      ? [TranscriptChunk.text(result.cleaned)]
      : result.chunks;
  final blocks = <NoteBlock>[];
  for (final chunk in chunks) {
    if (chunk.isEmpty) continue;
    final isMath = chunk.kind == TranscriptChunkKind.math;
    final height = isMath ? 72.0 : 64.0;
    final rect = BlockRect(
      48,
      y.clamp(24.0, page.height - height - 24),
      width,
      height,
    );
    y = rect.bottom + 12;
    final extra = <String, Object?>{'source': 'transcription'};
    blocks.add(
      isMath
          ? MathBlock(
              id: Ids.next(),
              page: editor.pageNumber,
              rect: rect,
              latex: chunk.content,
              model: result.model,
              extra: extra,
            )
          : TextBlock(
              id: Ids.next(),
              page: editor.pageNumber,
              rect: rect,
              markdown: chunk.content,
              extra: extra,
            ),
    );
  }
  controller.upsertBlocks(blocks);
}

List<double>? _selectedBounds(NotePage page, Set<String> selectedIds) {
  var minX = double.infinity;
  var minY = double.infinity;
  var maxY = -double.infinity;
  for (final stroke in page.strokes) {
    if (!selectedIds.contains(stroke.id) || stroke.isEmpty) continue;
    final bounds = stroke.bounds;
    if (bounds[0] < minX) minX = bounds[0];
    if (bounds[1] < minY) minY = bounds[1];
    if (bounds[3] > maxY) maxY = bounds[3];
  }
  if (minX == double.infinity) return null;
  return [minX, minY, page.width, maxY];
}

/// Streaming progress + final review is handled in [TranscribeSheet]; this
/// dialog only runs the request.
class TranscribeDialog extends ConsumerStatefulWidget {
  const TranscribeDialog({
    super.key,
    required this.config,
    required this.apiKey,
    required this.prompt,
    required this.imageFuture,
    this.instruction = 'Transcribe the handwriting in this image.',
    this.onDraft,
  });

  final AiConfig config;
  final String apiKey;
  final String prompt;
  final Future<Uint8List> Function() imageFuture;
  final String instruction;
  final ValueChanged<String>? onDraft;

  @override
  ConsumerState<TranscribeDialog> createState() => _TranscribeDialogState();
}

class _TranscribeDialogState extends ConsumerState<TranscribeDialog> {
  final StringBuffer _draft = StringBuffer();
  String? _error;
  bool _cancelled = false;
  StreamSubscription<String>? _subscription;
  final Transcriber _transcriber = Transcriber();

  @override
  void initState() {
    super.initState();
    _run();
  }

  Future<void> _run() async {
    try {
      final png = await widget.imageFuture();
      if (_cancelled) return;
      final completer = Completer<TranscriptionResult>();
      final buffered = StringBuffer();
      _subscription = _transcriber
          .stream(
            config: widget.config,
            apiKey: widget.apiKey,
            png: png,
            prompt: widget.prompt,
            instruction: widget.instruction,
          )
          .listen(
            (delta) {
              buffered.write(delta);
              if (mounted) {
                setState(() {
                  _draft
                    ..clear()
                    ..write(buffered);
                });
                widget.onDraft?.call(buffered.toString());
              }
            },
            onError: (Object error) {
              if (!completer.isCompleted) completer.completeError(error);
            },
            onDone: () {
              if (completer.isCompleted) return;
              final cleaned = TranscriptNormalizer.clean(buffered.toString());
              completer.complete(
                TranscriptionResult(
                  raw: buffered.toString(),
                  cleaned: cleaned,
                  chunks: TranscriptNormalizer.split(cleaned),
                  issues: const [],
                  repaired: false,
                  model: widget.config.effectiveModel,
                ),
              );
            },
            cancelOnError: true,
          );
      final result = await completer.future;
      if (_cancelled || !mounted) return;
      if (result.cleaned.trim().isEmpty) {
        setState(() => _error = 'The model returned nothing.');
        return;
      }
      Navigator.pop(context, result);
    } on AiFailure catch (e) {
      if (mounted) setState(() => _error = e.message);
    } on Exception catch (e) {
      if (mounted) {
        setState(() => _error = e is EndpointError ? e.message : '$e');
      }
    }
  }

  @override
  void dispose() {
    _cancelled = true;
    _subscription?.cancel();
    _transcriber.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final l10n = AppLocalizations.of(context);
    final scheme = Theme.of(context).colorScheme;
    return AlertDialog(
      title: Text(l10n.transcribe),
      content: SizedBox(
        width: 420,
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            if (_error == null) ...[
              Row(
                children: [
                  const SizedBox(
                    width: 16,
                    height: 16,
                    child: CircularProgressIndicator(strokeWidth: 2),
                  ),
                  const SizedBox(width: 12),
                  Text(l10n.transcribing),
                ],
              ),
              const SizedBox(height: 14),
              Container(
                constraints: const BoxConstraints(maxHeight: 220),
                width: double.infinity,
                padding: const EdgeInsets.all(12),
                decoration: BoxDecoration(
                  color: scheme.surfaceContainerHighest.withValues(alpha: 0.4),
                  borderRadius: BorderRadius.circular(10),
                ),
                child: SingleChildScrollView(
                  child: Text(
                    _draft.isEmpty ? '…' : _draft.toString(),
                    style: const TextStyle(
                      fontFamily: 'JetBrainsMono',
                      fontSize: 12,
                    ),
                  ),
                ),
              ),
            ] else
              Container(
                padding: const EdgeInsets.all(12),
                decoration: BoxDecoration(
                  color: scheme.errorContainer.withValues(alpha: 0.4),
                  borderRadius: BorderRadius.circular(10),
                ),
                child: Text(_error!, style: TextStyle(color: scheme.onSurface)),
              ),
          ],
        ),
      ),
      actions: [
        if (_error != null)
          TextButton(
            onPressed: () => Navigator.pop(context),
            child: Text(l10n.close),
          )
        else
          TextButton(
            onPressed: () => Navigator.pop(context),
            child: Text(l10n.cancel),
          ),
      ],
    );
  }
}
