import 'package:flutter/material.dart';

import '../../core/ai/pen_talk.dart';
import '../../l10n/app_localizations.dart';
import '../../ui/components/ink_icons.dart';

/// Asks how the AI should reply before an explicit (non-live) pen-talk turn.
///
/// The sheet is also where the user sees what will be sent: the lassoed
/// handwriting or the whole page. It returns null when dismissed.
Future<PenTalkMode?> showPenTalkModeSheet(
  BuildContext context, {
  required bool hasSelection,
  required int selectionCount,
}) {
  final l10n = AppLocalizations.of(context);
  return showModalBottomSheet<PenTalkMode>(
    context: context,
    useSafeArea: true,
    showDragHandle: true,
    // The four mode cards need more than the default half-screen height on a
    // phone, and the sheet must scroll on very short windows.
    isScrollControlled: true,
    builder: (sheetContext) {
      final scheme = Theme.of(sheetContext).colorScheme;
      return SingleChildScrollView(
        padding: const EdgeInsets.fromLTRB(20, 0, 20, 20),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Icon(InkIcons.sparkle, color: scheme.primary),
                const SizedBox(width: 10),
                Expanded(
                  child: Text(
                    l10n.penTalkModeTitle,
                    style: Theme.of(sheetContext).textTheme.titleMedium
                        ?.copyWith(fontWeight: FontWeight.w700),
                  ),
                ),
              ],
            ),
            const SizedBox(height: 6),
            Text(
              hasSelection
                  ? l10n.penTalkScopeSelection(selectionCount)
                  : l10n.penTalkScopePage,
              style: TextStyle(
                fontSize: 12.5,
                color: scheme.onSurfaceVariant,
                height: 1.4,
              ),
            ),
            const SizedBox(height: 14),
            _ModeTile(
              icon: InkIcons.math,
              title: l10n.penTalkModeSolve,
              subtitle: l10n.penTalkModeSolveHint,
              onTap: () => Navigator.pop(sheetContext, PenTalkMode.solve),
            ),
            _ModeTile(
              icon: InkIcons.lightbulb,
              title: l10n.penTalkModeHint,
              subtitle: l10n.penTalkModeHintHint,
              onTap: () => Navigator.pop(sheetContext, PenTalkMode.hint),
            ),
            _ModeTile(
              icon: InkIcons.checklist,
              title: l10n.penTalkModeCheck,
              subtitle: l10n.penTalkModeCheckHint,
              onTap: () => Navigator.pop(sheetContext, PenTalkMode.check),
            ),
            _ModeTile(
              icon: InkIcons.book,
              title: l10n.penTalkModeExplain,
              subtitle: l10n.penTalkModeExplainHint,
              onTap: () => Navigator.pop(sheetContext, PenTalkMode.explain),
            ),
            const SizedBox(height: 4),
            Align(
              alignment: Alignment.centerRight,
              child: TextButton(
                onPressed: () => Navigator.pop(sheetContext),
                child: Text(l10n.cancel),
              ),
            ),
          ],
        ),
      );
    },
  );
}

class _ModeTile extends StatelessWidget {
  const _ModeTile({
    required this.icon,
    required this.title,
    required this.subtitle,
    required this.onTap,
  });

  final IconData icon;
  final String title;
  final String subtitle;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Padding(
      padding: const EdgeInsets.only(bottom: 6),
      child: Material(
        color: scheme.surfaceContainerHighest.withValues(alpha: 0.34),
        borderRadius: BorderRadius.circular(14),
        child: InkWell(
          borderRadius: BorderRadius.circular(14),
          onTap: onTap,
          child: Padding(
            padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 11),
            child: Row(
              children: [
                Container(
                  width: 38,
                  height: 38,
                  decoration: BoxDecoration(
                    color: scheme.primaryContainer.withValues(alpha: 0.55),
                    shape: BoxShape.circle,
                  ),
                  child: Icon(icon, size: 19, color: scheme.primary),
                ),
                const SizedBox(width: 12),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        title,
                        style: const TextStyle(
                          fontWeight: FontWeight.w700,
                          fontSize: 14,
                        ),
                      ),
                      const SizedBox(height: 2),
                      Text(
                        subtitle,
                        style: TextStyle(
                          fontSize: 12,
                          height: 1.35,
                          color: scheme.onSurfaceVariant,
                        ),
                      ),
                    ],
                  ),
                ),
                Icon(
                  InkIcons.arrowRight,
                  size: 17,
                  color: scheme.onSurfaceVariant,
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }
}
