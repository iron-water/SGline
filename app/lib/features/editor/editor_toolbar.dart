import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../../ink/input/editor_tool.dart';
import '../../l10n/app_localizations.dart';
import '../../ui/components/ink_icons.dart';
import '../editor/editor_controller.dart';

/// The top dock: one floating bar, identical design language to the side dock.
///
/// It can sit at the top or the bottom edge of the paper (a two-finger vertical
/// swipe flips it) and it never grows a second row of controls. While the AI is
/// writing, the actions fold into stop; nothing else is added.
class CanvasHeader extends StatelessWidget {
  const CanvasHeader({
    super.key,
    required this.title,
    required this.saveState,
    required this.canUndo,
    required this.canRedo,
    required this.onUndo,
    required this.onRedo,
    required this.onTitleChanged,
    required this.onExport,
    required this.onDeleteNote,
    required this.onOpenLibrary,
    required this.onOpenSettings,
    required this.onAskPage,
    required this.onTranscribePage,
    required this.onClearPenTalk,
    required this.penTalkTurns,
    required this.showGuides,
    required this.onToggleGuides,
    required this.busy,
    required this.onStop,
    required this.penTalkOn,
    required this.onTogglePenTalk,
    required this.onFitPage,
  });

  final TextEditingController title;
  final SaveState saveState;
  final bool canUndo;
  final bool canRedo;
  final VoidCallback onUndo;
  final VoidCallback onRedo;
  final void Function(String) onTitleChanged;
  final void Function(String) onExport;
  final VoidCallback onDeleteNote;
  final VoidCallback onOpenLibrary;
  final VoidCallback onOpenSettings;
  final Future<void> Function() onAskPage;
  final Future<void> Function() onTranscribePage;
  final Future<void> Function() onClearPenTalk;
  final int penTalkTurns;
  final bool showGuides;
  final VoidCallback onToggleGuides;

  /// The AI is writing right now; the dock offers stop instead of the menu.
  final bool busy;
  final VoidCallback onStop;
  final bool penTalkOn;
  final VoidCallback onTogglePenTalk;

  final VoidCallback onFitPage;

  @override
  Widget build(BuildContext context) {
    final l10n = AppLocalizations.of(context);
    final scheme = Theme.of(context).colorScheme;
    return Row(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Expanded(
          child: Align(
            alignment: Alignment.centerLeft,
            child: ConstrainedBox(
              constraints: const BoxConstraints(maxWidth: 330),
              child: _Dock(
                child: Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Padding(
                      padding: const EdgeInsets.only(left: 12, right: 2),
                      child: Icon(
                        InkIcons.pen,
                        size: 16,
                        color: scheme.primary.withValues(alpha: 0.8),
                      ),
                    ),
                    Flexible(
                      child: TextField(
                        controller: title,
                        textAlignVertical: TextAlignVertical.center,
                        style: Theme.of(context).textTheme.titleMedium
                            ?.copyWith(fontWeight: FontWeight.w600),
                        decoration: const InputDecoration(
                          border: InputBorder.none,
                          isDense: true,
                          filled: false,
                          contentPadding: EdgeInsets.symmetric(
                            horizontal: 8,
                            vertical: 10,
                          ),
                        ),
                        onChanged: onTitleChanged,
                      ),
                    ),
                    _SaveDot(state: saveState),
                    const SizedBox(width: 8),
                  ],
                ),
              ),
            ),
          ),
        ),
        const SizedBox(width: 10),
        _Dock(
          child: Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              _DockButton(
                tooltip: penTalkOn ? l10n.penTalkOff : l10n.penTalkOn,
                icon: InkIcons.sparkle,
                selected: penTalkOn,
                onTap: onTogglePenTalk,
              ),
              if (busy)
                IconButton(
                  tooltip: l10n.penTalkStop,
                  icon: Icon(InkIcons.stop, size: 19, color: scheme.error),
                  onPressed: onStop,
                )
              else ...[
                _DockButton(
                  tooltip: l10n.undo,
                  icon: InkIcons.undo,
                  onTap: canUndo ? onUndo : null,
                ),
                _DockButton(
                  tooltip: l10n.redo,
                  icon: InkIcons.redo,
                  onTap: canRedo ? onRedo : null,
                ),
                _DockButton(
                  tooltip: l10n.showGuideLines,
                  icon: InkIcons.guides,
                  selected: showGuides,
                  onTap: onToggleGuides,
                ),
                _DockButton(
                  tooltip: Localizations.localeOf(context).languageCode == 'zh'
                      ? '适合页面'
                      : 'Fit page',
                  icon: InkIcons.pages,
                  onTap: onFitPage,
                ),
                PopupMenuButton<String>(
                  tooltip: l10n.more,
                  icon: Icon(
                    InkIcons.more,
                    size: 20,
                    color: scheme.onSurfaceVariant,
                  ),
                  onSelected: (value) {
                    if (value == 'delete') onDeleteNote();
                    if (value == 'library') onOpenLibrary();
                    if (value == 'settings') onOpenSettings();
                    if (value == 'guides') onToggleGuides();
                    if (value == 'ask') onAskPage();
                    if (value == 'clearPenTalk') onClearPenTalk();
                    if (value == 'transcribe') onTranscribePage();
                    if (value.startsWith('export:')) {
                      onExport(value.substring(7));
                    }
                  },
                  itemBuilder: (context) => [
                    PopupMenuItem(
                      value: 'library',
                      child: Text(l10n.libraryTitle),
                    ),
                    PopupMenuItem(
                      value: 'settings',
                      child: Text(l10n.settings),
                    ),
                    const PopupMenuDivider(),
                    PopupMenuItem(
                      value: 'ask',
                      child: Text(l10n.penTalkAskPage),
                    ),
                    PopupMenuItem(
                      value: 'transcribe',
                      child: Text(l10n.penTalkTranscribePage),
                    ),
                    PopupMenuItem(
                      value: 'clearPenTalk',
                      enabled: penTalkTurns > 0,
                      child: Text(l10n.penTalkClear),
                    ),
                    const PopupMenuDivider(),
                    PopupMenuItem(
                      value: 'export:svg',
                      child: Text(l10n.exportSvg),
                    ),
                    PopupMenuItem(
                      value: 'export:png',
                      child: Text(l10n.exportPng),
                    ),
                    PopupMenuItem(
                      value: 'export:pdf',
                      child: Text(l10n.exportPdf),
                    ),
                    PopupMenuItem(
                      value: 'export:markdown',
                      child: Text(l10n.exportMarkdown),
                    ),
                    PopupMenuItem(
                      value: 'guides',
                      child: Text(l10n.showGuideLines),
                    ),
                    const PopupMenuDivider(),
                    PopupMenuItem(
                      value: 'delete',
                      child: Text(l10n.deleteNote),
                    ),
                  ],
                ),
              ],
            ],
          ),
        ),
      ],
    );
  }
}

/// Shared chrome for both docks: same radius, same fill, same elevation.
class _Dock extends StatelessWidget {
  const _Dock({required this.child});

  final Widget child;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Material(
      color: scheme.surface.withValues(alpha: 0.9),
      elevation: 3,
      shadowColor: Colors.black.withValues(alpha: 0.14),
      borderRadius: BorderRadius.circular(24),
      clipBehavior: Clip.antiAlias,
      child: ConstrainedBox(
        constraints: const BoxConstraints(minHeight: 46),
        child: child,
      ),
    );
  }
}

class _DockButton extends StatelessWidget {
  const _DockButton({
    required this.tooltip,
    required this.icon,
    this.onTap,
    this.selected = false,
  });

  final String tooltip;
  final IconData icon;
  final VoidCallback? onTap;
  final bool selected;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final color = onTap == null
        ? scheme.onSurfaceVariant.withValues(alpha: 0.32)
        : (selected ? scheme.primary : scheme.onSurfaceVariant);
    final content = Icon(icon, size: 20, color: color);
    return Tooltip(
      message: tooltip,
      child: Material(
        color: selected
            ? scheme.primaryContainer.withValues(alpha: 0.4)
            : Colors.transparent,
        borderRadius: BorderRadius.circular(16),
        child: InkWell(
          borderRadius: BorderRadius.circular(16),
          onTap: onTap,
          child: SizedBox(width: 42, height: 46, child: Center(child: content)),
        ),
      ),
    );
  }
}

class _SaveDot extends StatelessWidget {
  const _SaveDot({required this.state});

  final SaveState state;

  @override
  Widget build(BuildContext context) {
    final l10n = AppLocalizations.of(context);
    final scheme = Theme.of(context).colorScheme;
    final (color, label) = switch (state) {
      SaveState.clean => (scheme.secondary, l10n.saved),
      SaveState.dirty => (scheme.tertiary, l10n.unsavedChanges),
      SaveState.saving => (scheme.primary, l10n.saving),
      SaveState.failed => (scheme.error, l10n.errorSaveNote('')),
    };
    return Tooltip(
      message: label,
      child: AnimatedContainer(
        duration: const Duration(milliseconds: 200),
        width: 8,
        height: 8,
        decoration: BoxDecoration(color: color, shape: BoxShape.circle),
      ),
    );
  }
}

/// The side dock: writing tools and zoom controls.
///
/// It deliberately holds no navigation, no page switching and no AI toggle —
/// those belong to the top dock or to gestures.
class EditorToolRail extends StatelessWidget {
  const EditorToolRail({
    super.key,
    required this.tool,
    required this.onTool,
    required this.onColor,
    required this.onWidth,
    required this.onAddText,
    required this.onAddMath,
    required this.onZoomIn,
    required this.onZoomOut,
    required this.onFitPage,
  });

  final ToolState tool;
  final void Function(EditorTool) onTool;
  final void Function(String) onColor;
  final void Function(double) onWidth;
  final VoidCallback onAddText;
  final VoidCallback onAddMath;

  final VoidCallback onZoomIn;
  final VoidCallback onZoomOut;
  final VoidCallback onFitPage;

  @override
  Widget build(BuildContext context) {
    final l10n = AppLocalizations.of(context);
    final scheme = Theme.of(context).colorScheme;
    return _Dock(
      child: Container(
        width: 60,
        padding: const EdgeInsets.symmetric(vertical: 8),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            _ToolButton(
              icon: InkIcons.pen,
              label: l10n.pen,
              selected: tool.tool == EditorTool.pen,
              onTap: () => onTool(EditorTool.pen),
              child: _PenOptions(
                tool: tool,
                onColor: onColor,
                onWidth: onWidth,
              ),
            ),
            _ToolButton(
              icon: InkIcons.highlighter,
              label: l10n.highlighter,
              selected: tool.tool == EditorTool.highlighter,
              onTap: () => onTool(EditorTool.highlighter),
              child: _PenOptions(
                tool: tool,
                onColor: onColor,
                onWidth: onWidth,
                highlighter: true,
              ),
            ),
            _ToolButton(
              icon: InkIcons.eraser,
              label: l10n.eraser,
              selected: tool.tool == EditorTool.eraser,
              onTap: () => onTool(EditorTool.eraser),
            ),
            _ToolButton(
              icon: InkIcons.lasso,
              label: l10n.lassoAskAi,
              selected: tool.tool == EditorTool.lasso,
              onTap: () => onTool(EditorTool.lasso),
            ),
            _ToolButton(
              icon: InkIcons.text,
              label: l10n.textTool,
              selected: tool.tool == EditorTool.text,
              onTap: () {
                onTool(EditorTool.text);
                onAddText();
              },
            ),
            _ToolButton(
              icon: InkIcons.math,
              label: l10n.mathTool,
              selected: tool.tool == EditorTool.math,
              onTap: () {
                onTool(EditorTool.math);
                onAddMath();
              },
            ),
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 4),
              child: SizedBox(
                width: 24,
                child: Divider(height: 1, color: scheme.outlineVariant),
              ),
            ),
            _ToolButton(
              icon: Icons.zoom_in_rounded,
              label: l10n.zoomIn,
              selected: false,
              onTap: onZoomIn,
            ),
            _ToolButton(
              icon: Icons.zoom_out_rounded,
              label: l10n.zoomOut,
              selected: false,
              onTap: onZoomOut,
            ),
            _ToolButton(
              icon: InkIcons.pages,
              label: Localizations.localeOf(context).languageCode == 'zh'
                  ? '适合页面'
                  : 'Fit page',
              selected: false,
              onTap: onFitPage,
            ),
          ],
        ),
      ),
    );
  }
}

class _ToolButton extends StatelessWidget {
  const _ToolButton({
    required this.icon,
    required this.label,
    required this.selected,
    required this.onTap,
    this.child,
  });

  final IconData icon;
  final String label;
  final bool selected;
  final VoidCallback? onTap;
  final Widget? child;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final foreground = selected
        ? scheme.primary
        : (onTap == null
              ? scheme.onSurfaceVariant.withValues(alpha: 0.35)
              : scheme.onSurfaceVariant);
    final content = Icon(icon, size: 20, color: foreground);
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 1),
      child: Tooltip(
        message: label,
        child: Material(
          color: selected
              ? scheme.primaryContainer.withValues(alpha: 0.45)
              : Colors.transparent,
          borderRadius: BorderRadius.circular(16),
          child: InkWell(
            borderRadius: BorderRadius.circular(16),
            onTap: onTap == null
                ? null
                : () {
                    HapticFeedback.selectionClick();
                    onTap!();
                  },
            onLongPress: child == null
                ? null
                : () => showDialog<void>(
                    context: context,
                    builder: (dialogContext) => AlertDialog(
                      content: child,
                      actions: [
                        TextButton(
                          onPressed: () => Navigator.pop(dialogContext),
                          child: Text(AppLocalizations.of(context).done),
                        ),
                      ],
                    ),
                  ),
            child: Container(
              width: 44,
              height: 40,
              alignment: Alignment.center,
              child: content,
            ),
          ),
        ),
      ),
    );
  }
}

class _PenOptions extends StatelessWidget {
  const _PenOptions({
    required this.tool,
    required this.onColor,
    required this.onWidth,
    this.highlighter = false,
  });

  final ToolState tool;
  final void Function(String) onColor;
  final void Function(double) onWidth;
  final bool highlighter;

  @override
  Widget build(BuildContext context) {
    final active = highlighter ? tool.highlighterColor : tool.color;
    final width = highlighter ? tool.highlighterWidth : tool.width;
    return Column(
      mainAxisSize: MainAxisSize.min,
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Wrap(
          spacing: 10,
          runSpacing: 10,
          children: [
            for (final color in ToolState.palette)
              InkWell(
                borderRadius: BorderRadius.circular(20),
                onTap: () => onColor(color),
                child: Container(
                  width: 30,
                  height: 30,
                  decoration: BoxDecoration(
                    color: _color(color),
                    shape: BoxShape.circle,
                    border: Border.all(
                      color: color == active
                          ? Theme.of(context).colorScheme.primary
                          : Colors.transparent,
                      width: 2.5,
                    ),
                  ),
                ),
              ),
          ],
        ),
        const SizedBox(height: 16),
        Wrap(
          spacing: 12,
          children: [
            for (final w in ToolState.widths)
              InkWell(
                borderRadius: BorderRadius.circular(20),
                onTap: () => onWidth(w),
                child: Container(
                  width: 36,
                  height: 36,
                  alignment: Alignment.center,
                  decoration: BoxDecoration(
                    shape: BoxShape.circle,
                    color: (w - width).abs() < 0.01
                        ? Theme.of(context).colorScheme.primaryContainer
                        : Colors.transparent,
                  ),
                  child: Container(
                    width: w * 2.6,
                    height: w * 2.6,
                    decoration: BoxDecoration(
                      color: _color(active),
                      shape: BoxShape.circle,
                    ),
                  ),
                ),
              ),
          ],
        ),
      ],
    );
  }

  static Color _color(String hex) {
    final parsed =
        int.tryParse(hex.replaceFirst('#', ''), radix: 16) ?? 0x1B1A17;
    return Color(0xFF000000 | parsed);
  }
}
