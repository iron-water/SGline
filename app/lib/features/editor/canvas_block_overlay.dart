import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../core/ai/answer_blocks.dart';
import '../../core/ai/pen_talk_interaction.dart';
import '../../core/model/block.dart';
import '../../core/model/stroke.dart';
import '../../ink/input/stylus_button_bridge.dart';
import '../../ink/render/ink_canvas.dart';
import '../../l10n/app_localizations.dart';
import '../../ui/theme/palette.dart';
import '../settings/settings_controller.dart';
import 'compute_scope.dart';
import 'editor_controller.dart';
import 'math_block_view.dart';
import 'pen_talk_interaction_view.dart';

/// Owns one [ComputeScope] per interactive pen-talk turn (or standalone block)
/// on the active page. Lives in `features/editor` so the pure `ink` layer never
/// imports AI or QuickJS packages.
class PageComputeScopes {
  final _scopes = <String, ComputeScope>{};
  List<NoteBlock>? _lastBlocks;
  int? _lastPage;

  static bool hasComponents(NoteBlock block) =>
      block is TextBlock && block.markdown.contains('```sgline-');

  static String _scopeKey(NoteBlock block) {
    final turn = block.extra['turn'];
    return block.extra['source'] == 'pen-talk' && turn is int
        ? 'turn:${block.page}:$turn'
        : 'block:${block.id}';
  }

  /// Rescans only when the block list identity or page number changes.
  void sync(List<NoteBlock> blocks, int pageNumber) {
    if (identical(blocks, _lastBlocks) && pageNumber == _lastPage) return;
    _lastBlocks = blocks;
    _lastPage = pageNumber;
    final sources = <String, List<String>>{};
    final withComponents = <String>{};
    for (final block in blocks) {
      if (block.page != pageNumber || block is! TextBlock) continue;
      final key = _scopeKey(block);
      (sources[key] ??= []).add(block.markdown);
      if (hasComponents(block)) withComponents.add(key);
    }
    _scopes.removeWhere((key, scope) {
      if (withComponents.contains(key)) return false;
      scope.dispose();
      return true;
    });
    for (final key in withComponents) {
      _scopes
          .putIfAbsent(key, ComputeScope.new)
          .sync(AnswerBlockParser.parse(sources[key]!.join('\n\n')));
    }
  }

  ComputeScope? scopeFor(NoteBlock block) => _scopes[_scopeKey(block)];

  void dispose() {
    for (final scope in _scopes.values) {
      scope.dispose();
    }
    _scopes.clear();
  }
}

/// Editor composition of the pure [InkCanvas] with paper theme settings,
/// interactive Markdown/LaTeX/compute block overlays and the full-page answer
/// reader sheet.
class EditorCanvas extends ConsumerStatefulWidget {
  const EditorCanvas({
    super.key,
    this.canvasKey,
    required this.controller,
    required this.onRequestBlock,
    required this.onEditBlock,
    this.onSelectionChanged,
    required this.onStylusRingRequested,
    required this.onStylusRingDismissed,
    required this.menuOpen,
    this.showGuides = true,
    this.onStylusRingButton,
    this.onStrokeCompleted,
    this.pageOverlay,
    this.screenOverlay,
    this.pageNavigationLocked = false,
    this.onToolConsumed,
    this.onBlockLongPress,
    this.onAnswerAsk,
    this.highlightBlockId,
    this.onViewportChanged,
    this.onSideDockToggle,
    this.onTopDockFlip,
  });

  final GlobalKey<InkCanvasState>? canvasKey;
  final EditorController controller;
  final void Function(Offset scenePoint) onRequestBlock;
  final void Function(NoteBlock block) onEditBlock;
  final void Function(NoteBlock block)? onBlockLongPress;
  final void Function(NoteBlock block, String question)? onAnswerAsk;
  final ValueChanged<Set<String>>? onSelectionChanged;
  final ValueChanged<Offset> onStylusRingRequested;
  final VoidCallback onStylusRingDismissed;
  final bool menuOpen;
  final bool showGuides;
  final ValueChanged<OffsetEvent>? onStylusRingButton;
  final ValueChanged<InkStroke>? onStrokeCompleted;
  final Widget? pageOverlay;
  final Widget? screenOverlay;
  final bool pageNavigationLocked;
  final VoidCallback? onToolConsumed;
  final String? highlightBlockId;
  final ValueChanged<int>? onViewportChanged;
  final ValueChanged<bool>? onSideDockToggle;
  final VoidCallback? onTopDockFlip;

  @override
  ConsumerState<EditorCanvas> createState() => _EditorCanvasState();
}

class _EditorCanvasState extends ConsumerState<EditorCanvas> {
  final _scopes = PageComputeScopes();

  @override
  void dispose() {
    _scopes.dispose();
    super.dispose();
  }

  Widget _buildBlock(
    BuildContext context,
    NoteBlock block,
    bool isDark,
    String storageId, {
    bool canvasMode = true,
  }) {
    Widget child = BlockOverlay(
      block: block,
      isDark: isDark,
      onTap: () => widget.onEditBlock(block),
      onLongPress: () => widget.onBlockLongPress?.call(block),
      canvasMode: canvasMode,
      interactionStorageId: storageId,
    );
    final scope = _scopes.scopeFor(block);
    if (scope != null && PageComputeScopes.hasComponents(block)) {
      child = AnswerHost(
        scope: scope,
        onAsk: widget.onAnswerAsk == null
            ? null
            : (question) => widget.onAnswerAsk!(block, question),
        child: child,
      );
    }
    return child;
  }

  void _openReader(List<NoteBlock> blocks, int pageNumber, String docId) {
    showPageAnswersSheet(
      context,
      blocks: blocks,
      pageNumber: pageNumber,
      docId: docId,
      buildBlock: (ctx, block, isDark, storageId) => _buildBlock(
        ctx,
        block,
        isDark,
        storageId,
        canvasMode: false,
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    EditorState? editor;
    try {
      editor = widget.controller.current;
    } on StateError {
      editor = null;
    }
    if (editor != null) {
      _scopes.sync(editor.doc.blocks, editor.pageNumber);
    }
    final isDark = Theme.of(context).brightness == Brightness.dark;
    final settings = ref.watch(settingsProvider).value;
    final toneKey = settings?.paperTone ?? 'cream';
    final tone = isDark
        ? Palette.paperTones['slate']!
        : Palette.paperTones[toneKey] ?? Palette.paperTones['cream']!;
    final hairline = isDark
        ? Palette.paperGridColors['slate']!
        : Palette.paperGridColors[toneKey] ?? Palette.paperGridColors['cream']!;

    return InkCanvas(
      key: widget.canvasKey,
      controller: widget.controller,
      paperTone: tone,
      paperGridColor: hairline,
      blockBuilder: (ctx, block, dark, storageId) =>
          _buildBlock(ctx, block, dark, storageId),
      blockCacheToken: _scopes.scopeFor,
      onReadPageAnswers: _openReader,
      onRequestBlock: widget.onRequestBlock,
      onEditBlock: widget.onEditBlock,
      onSelectionChanged: widget.onSelectionChanged,
      onStylusRingRequested: widget.onStylusRingRequested,
      onStylusRingDismissed: widget.onStylusRingDismissed,
      menuOpen: widget.menuOpen,
      showGuides: widget.showGuides,
      onStylusRingButton: widget.onStylusRingButton,
      onStrokeCompleted: widget.onStrokeCompleted,
      pageOverlay: widget.pageOverlay,
      screenOverlay: widget.screenOverlay,
      pageNavigationLocked: widget.pageNavigationLocked,
      onToolConsumed: widget.onToolConsumed,
      highlightBlockId: widget.highlightBlockId,
      onViewportChanged: widget.onViewportChanged,
      onSideDockToggle: widget.onSideDockToggle,
      onTopDockFlip: widget.onTopDockFlip,
    );
  }
}

/// Modal reader showing every block on the current sheet without expanding the
/// A4 canvas.
void showPageAnswersSheet(
  BuildContext context, {
  required List<NoteBlock> blocks,
  required int pageNumber,
  required String docId,
  required Widget Function(
    BuildContext context,
    NoteBlock block,
    bool isDark,
    String storageId,
  )
  buildBlock,
}) {
  showModalBottomSheet<void>(
    context: context,
    isScrollControlled: true,
    useSafeArea: true,
    builder: (context) => SizedBox(
      height: MediaQuery.sizeOf(context).height * .85,
      child: Column(
        children: [
          ListTile(
            title: Text('第 $pageNumber 页 · 完整内容'),
            subtitle: const Text('长回答在此阅读，不自动扩页。长按可追问或编辑。'),
            trailing: IconButton(
              icon: const Icon(Icons.close),
              onPressed: () => Navigator.pop(context),
            ),
          ),
          Expanded(
            child: ListView.separated(
              padding: const EdgeInsets.all(24),
              itemCount: blocks.length,
              separatorBuilder: (_, _) => const SizedBox(height: 18),
              itemBuilder: (context, index) {
                final block = blocks[index];
                return buildBlock(
                  context,
                  block,
                  Theme.of(context).brightness == Brightness.dark,
                  '$docId:${block.page}:${block.id}',
                );
              },
            ),
          ),
        ],
      ),
    ),
  );
}

/// Renders one [NoteBlock] on the paper or inside the full-page answer reader.
class BlockOverlay extends StatelessWidget {
  const BlockOverlay({
    super.key,
    required this.block,
    required this.isDark,
    required this.onTap,
    this.onLongPress,
    this.canvasMode = false,
    this.interactionStorageId,
  });

  final NoteBlock block;
  final bool isDark;
  final VoidCallback onTap;
  final VoidCallback? onLongPress;
  final bool canvasMode;
  final String? interactionStorageId;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final isPenTalk =
        block.extra['role'] == 'assistant' &&
        block.extra['source'] == 'pen-talk';
    final isTurnStart = isPenTalk && block.extra['turnStart'] == true;
    final status = !isTurnStart
        ? null
        : block.extra['interrupted'] == true
        ? AppLocalizations.of(context).penTalkInterrupted
        : block.extra['stopped'] == true
        ? AppLocalizations.of(context).penTalkStoppedStatus
        : null;
    final interaction = PenTalkInteraction.fromJson(block.extra['interaction']);
    return GestureDetector(
      onTap: interaction == null ? onTap : null,
      onLongPress: onLongPress,
      child: Container(
        constraints: const BoxConstraints(minHeight: 30),
        padding: EdgeInsets.fromLTRB(isPenTalk ? 2 : 8, 2, 8, 2),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          mainAxisSize: MainAxisSize.min,
          children: [
            if (status != null)
              Text(
                status,
                style: TextStyle(fontSize: 11, color: scheme.onSurfaceVariant),
              ),
            if (interaction != null)
              PenTalkInteractionView(
                key: ValueKey('interaction-${block.id}'),
                interaction: interaction,
                storageId: interactionStorageId,
              )
            else
              switch (block) {
                MathBlock(:final latex, :final fontSize) => MathRender(
                  latex: latex,
                  display: true,
                  fontSize: fontSize,
                  scrollable: !canvasMode,
                ),
                TextBlock(:final markdown, :final fontSize) => RichNoteText(
                  markdown: markdown,
                  fontSize: fontSize,
                  style: TextStyle(color: scheme.onSurface),
                ),
                ConceptBlock(:final label, :final conceptId) => Text(
                  label.isEmpty ? conceptId : label,
                  style: TextStyle(fontSize: 13, color: scheme.primary),
                ),
              },
          ],
        ),
      ),
    );
  }
}
