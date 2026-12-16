import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../../core/ai/transcriber.dart';
import '../../core/ai/transcript.dart';
import '../../l10n/app_localizations.dart';
import '../../ui/components/ink_icons.dart';
import 'math_block_view.dart';

/// Review sheet after a transcription: inspect the result, copy it, insert it
/// below the ink, or replace the ink with the result.
class TranscribeSheet extends StatelessWidget {
  const TranscribeSheet({
    super.key,
    required this.result,
    required this.inkSelected,
  });

  final TranscriptionResult result;
  final bool inkSelected;

  @override
  Widget build(BuildContext context) {
    final l10n = AppLocalizations.of(context);
    final scheme = Theme.of(context).colorScheme;
    final chunks = result.chunks;

    return DraggableScrollableSheet(
      expand: false,
      initialChildSize: 0.7,
      minChildSize: 0.4,
      maxChildSize: 0.95,
      builder: (context, scrollController) => Column(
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
                    l10n.aiTool,
                    style: Theme.of(context).textTheme.titleMedium,
                  ),
                ),
                IconButton(
                  tooltip: l10n.copy,
                  icon: const Icon(InkIcons.copy, size: 18),
                  onPressed: () async {
                    await Clipboard.setData(
                      ClipboardData(text: result.cleaned),
                    );
                    if (!context.mounted) return;
                    Navigator.pop(context, TranscribeAction.copy);
                  },
                ),
              ],
            ),
          ),
          Expanded(
            child: ListView(
              controller: scrollController,
              padding: const EdgeInsets.fromLTRB(20, 4, 20, 16),
              children: [
                Container(
                  padding: const EdgeInsets.all(14),
                  decoration: BoxDecoration(
                    color: scheme.surfaceContainerHighest.withValues(
                      alpha: 0.35,
                    ),
                    borderRadius: BorderRadius.circular(12),
                  ),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      for (final chunk in chunks)
                        Padding(
                          padding: const EdgeInsets.symmetric(vertical: 4),
                          child: chunk.kind == TranscriptChunkKind.math
                              ? MathRender(latex: chunk.content, fontSize: 19)
                              : RichNoteText(
                                  markdown: chunk.content,
                                  fontSize: 15,
                                ),
                        ),
                    ],
                  ),
                ),
                if (result.issues.isNotEmpty) ...[
                  const SizedBox(height: 10),
                  LatexIssues(issues: result.issues),
                ],
                const SizedBox(height: 10),
                Text(
                  '${result.model}${result.repaired ? ' · repaired' : ''}',
                  style: TextStyle(
                    fontSize: 11.5,
                    color: scheme.onSurfaceVariant,
                  ),
                ),
              ],
            ),
          ),
          const Divider(height: 1),
          Padding(
            padding: EdgeInsets.fromLTRB(
              20,
              12,
              20,
              12 + MediaQuery.paddingOf(context).bottom,
            ),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                Row(
                  children: [
                    if (inkSelected)
                      Expanded(
                        child: OutlinedButton.icon(
                          onPressed: () =>
                              Navigator.pop(context, TranscribeAction.replace),
                          icon: const Icon(InkIcons.eraser, size: 17),
                          label: Text(l10n.replaceInk),
                        ),
                      ),
                    if (inkSelected) const SizedBox(width: 12),
                    Expanded(
                      flex: 2,
                      child: FilledButton.icon(
                        onPressed: () =>
                            Navigator.pop(context, TranscribeAction.insert),
                        icon: const Icon(InkIcons.arrowDown, size: 17),
                        label: Text(l10n.insertBelow),
                      ),
                    ),
                  ],
                ),
                const SizedBox(height: 8),
                Row(
                  children: [
                    Expanded(
                      child: TextButton.icon(
                        onPressed: () =>
                            Navigator.pop(context, TranscribeAction.copy),
                        icon: const Icon(InkIcons.copy, size: 16),
                        label: Text(l10n.copyMarkdown),
                      ),
                    ),
                    Expanded(
                      child: TextButton.icon(
                        onPressed: () => Navigator.pop(
                          context,
                          TranscribeAction.saveMarkdown,
                        ),
                        icon: const Icon(InkIcons.export, size: 16),
                        label: Text(l10n.saveMarkdownFile),
                      ),
                    ),
                  ],
                ),
              ],
            ),
          ),
        ],
      ),
    );
  }
}

enum TranscribeAction { insert, replace, copy, saveMarkdown }
