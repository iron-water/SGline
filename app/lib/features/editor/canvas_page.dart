import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../l10n/app_localizations.dart';
import '../../ui/components/ink_icons.dart';
import '../settings/settings_controller.dart';
import 'canvas_note.dart';
import 'editor_screen.dart';

/// The primary page: paper, always ready.
///
/// There is no note list in front of it and no window around it — opening the
/// app puts the pen on a note. Picking a different note happens in the
/// bookshelf sheet, which simply changes [canvasNoteProvider] and lets this
/// page swap the sheet of paper under the same canvas.
class CanvasPage extends ConsumerWidget {
  const CanvasPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final l10n = AppLocalizations.of(context);
    // Picking a note in the bookshelf just changes this value; the canvas
    // swaps the paper without a route change.
    final selected = ref.watch(
      settingsProvider.select((s) => s.value?.lastNotePath),
    );
    if (selected != null && selected.isNotEmpty) {
      return EditorScreen(key: ValueKey(selected), relativePath: selected);
    }
    final note = ref.watch(canvasNoteProvider);
    return note.when(
      data: (path) => EditorScreen(key: ValueKey(path), relativePath: path),
      loading: () => _CanvasPlaceholder(label: l10n.canvasPreparing),
      error: (error, _) => _CanvasPlaceholder(
        label: l10n.errorLoadNote('$error'),
        action: l10n.retry,
        onAction: () => ref.invalidate(canvasNoteProvider),
      ),
    );
  }
}

class _CanvasPlaceholder extends StatelessWidget {
  const _CanvasPlaceholder({required this.label, this.action, this.onAction});

  final String label;
  final String? action;
  final VoidCallback? onAction;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return ColoredBox(
      color: scheme.surface,
      child: Center(
        child: Padding(
          padding: const EdgeInsets.all(32),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              Icon(
                InkIcons.pen,
                size: 34,
                color: scheme.primary.withValues(alpha: 0.75),
              ),
              const SizedBox(height: 14),
              Text(
                label,
                textAlign: TextAlign.center,
                style: TextStyle(color: scheme.onSurfaceVariant),
              ),
              if (action != null) ...[
                const SizedBox(height: 18),
                FilledButton(onPressed: onAction, child: Text(action!)),
              ],
            ],
          ),
        ),
      ),
    );
  }
}
