import 'dart:async';
import 'dart:io';
import 'dart:math' as math;
import 'dart:ui' as ui;

import 'package:flutter/foundation.dart' show ValueListenable;
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:intl/intl.dart';
import 'package:path/path.dart' as p;

import '../../core/ai/pen_talk.dart';
import 'streaming_answer_body.dart';
import '../../core/history/note_history.dart';
import '../../core/math/math_templates.dart';
import '../../core/model/block.dart';
import '../../core/model/ids.dart';
import '../../core/model/stroke.dart';
import '../../ink/input/editor_tool.dart';
import '../../ink/render/ink_canvas.dart';
import '../../ink/render/ink_painter.dart';
import '../../l10n/app_localizations.dart';
import '../../ui/components/ink_icons.dart';
import '../library/library_controller.dart';
import '../library/library_screen.dart';
import '../settings/settings_controller.dart';
import 'canvas_block_overlay.dart';
import 'canvas_note.dart';
import 'editor_controller.dart';
import 'editor_toolbar.dart';
import 'export_service.dart';
import 'math_edit_sheet.dart';
import 'pen_talk_controller.dart';
import 'pen_talk_interaction_view.dart';
import 'pen_talk_providers.dart';
import 'pen_talk_sheet.dart';
import 'stylus_ring_menu.dart';
import 'text_edit_sheet.dart';
import 'transcribe_flow.dart';
import 'whole_note_export.dart';

class EditorScreen extends ConsumerStatefulWidget {
  const EditorScreen({super.key, required this.relativePath});

  final String relativePath;

  @override
  ConsumerState<EditorScreen> createState() => _EditorScreenState();
}

class _EditorScreenState extends ConsumerState<EditorScreen> {
  final GlobalKey<InkCanvasState> _canvasKey = GlobalKey<InkCanvasState>();
  final GlobalKey<StylusRingMenuState> _stylusRingKey =
      GlobalKey<StylusRingMenuState>();
  Set<String> get _selection =>
      _controller.current?.selectedStrokeIds ?? const {};
  List<NoteBlock>? _statusBlocks;
  int? _statusPage;
  var _turnStatus = (count: 0, lastStopped: false);
  final TextEditingController _title = TextEditingController();
  bool _titleBound = false;
  Offset? _stylusRingPosition;

  late final PenTalkController _penTalk;

  /// Both docks can be folded away; nothing else in the page is a bar.
  bool _railVisible = true;
  bool _topDockAtBottom = false;

  late final AppLifecycleListener _lifecycle;

  void _onPenTalkChanged() {
    if (mounted) setState(() {});
  }

  PenTalkStrings _penTalkStrings() {
    final l10n = AppLocalizations.of(context);
    return (
      queued: l10n.penTalkQueued,
      drawSomething: l10n.drawSomething,
      aiNotConfigured: l10n.aiNotConfigured,
      empty: l10n.penTalkEmpty,
      interrupted: l10n.penTalkInterrupted,
    );
  }

  @override
  void initState() {
    super.initState();
    _penTalk = PenTalkController(
      editorController: () => _controller,
      readSettings: () => ref.read(settingsProvider.future),
      readApiKey: () => ref.read(secureKeyStoreProvider).read(),
      acquireSession: () => ref.read(penTalkSessionProvider),
      strings: _penTalkStrings,
      onNotice: (message) {
        if (!mounted) return;
        ScaffoldMessenger.of(
          context,
        ).showSnackBar(SnackBar(content: Text(message)));
      },
    )..addListener(_onPenTalkChanged);
    // There is no "close note" button any more, so leaving the app is the
    // moment to make sure the last stroke and the shelf preview are on disk.
    _lifecycle = AppLifecycleListener(
      onPause: () {
        unawaited(_controller.saveNow());
        unawaited(_refreshPreview());
      },
    );
  }

  @override
  void dispose() {
    _lifecycle.dispose();
    _penTalk
      ..removeListener(_onPenTalkChanged)
      ..dispose();
    _title.dispose();
    super.dispose();
  }

  EditorController get _controller =>
      ref.read(editorProvider(widget.relativePath).notifier);

  Future<void> _addMathBlock(Offset? scenePoint, {String initial = ''}) async {
    final editor = _controller.current;
    if (editor == null) return;
    final templates = await _mathTemplates();
    if (!mounted) return;
    final latex = await MathEditSheet.show(
      context,
      initialLatex: initial,
      title: AppLocalizations.of(context).formula,
      templates: templates,
    );
    if (latex == null || latex.trim().isEmpty) return;
    final rect = _blockRectFor(editor, scenePoint);
    _controller.upsertBlock(
      MathBlock(
        id: Ids.next(),
        page: editor.pageNumber,
        rect: rect,
        latex: latex.trim(),
        model: null,
      ),
    );
  }

  Future<void> _addTextBlock(Offset? scenePoint) async {
    final editor = _controller.current;
    if (editor == null) return;
    final markdown = await TextEditSheet.show(context, initialMarkdown: '');
    if (markdown == null || markdown.trim().isEmpty) return;
    final rect = _blockRectFor(editor, scenePoint);
    _controller.upsertBlock(
      TextBlock(
        id: Ids.next(),
        page: editor.pageNumber,
        rect: rect,
        markdown: markdown.trim(),
      ),
    );
  }

  /// Math templates live in the vault; built-ins alone when it is not ready.
  Future<MathTemplateStore?> _mathTemplates() async {
    try {
      final vault = await ref.read(vaultProvider.future);
      return await MathTemplateStore.loadForVault(vault?.root.path);
    } on Exception {
      return null;
    }
  }

  BlockRect _blockRectFor(EditorState editor, Offset? scenePoint) {
    final page = editor.page;
    // Stack new blocks under whatever is already on the page. Placing every
    // typed block at a fixed y made the second note cover the first one.
    var bottom = 0.0;
    for (final block in editor.doc.blocksOn(editor.pageNumber)) {
      if (block.rect.bottom > bottom) bottom = block.rect.bottom;
    }
    final inkBottom = page.inkBounds?[3] ?? 0;
    if (inkBottom > bottom) bottom = inkBottom;
    final fallback = math.max(120.0, bottom + 24);
    final y = (scenePoint?.dy ?? fallback).clamp(24.0, fallback);
    return BlockRect(48, y, page.width - 96, 120);
  }

  Future<void> _editBlock(NoteBlock block) async {
    switch (block) {
      case MathBlock():
        final templates = await _mathTemplates();
        if (!mounted) return;
        final edited = await MathEditSheet.show(
          context,
          initialLatex: block.latex,
          title: AppLocalizations.of(context).formula,
          templates: templates,
        );
        if (edited == null) return;
        if (edited.trim().isEmpty) {
          _controller.deleteBlock(block.id);
        } else {
          _controller.upsertBlock(block.copyWith(source: edited.trim()));
        }
      case TextBlock():
        final edited = await TextEditSheet.show(
          context,
          initialMarkdown: block.markdown,
        );
        if (edited == null) return;
        if (edited.trim().isEmpty) {
          _controller.deleteBlock(block.id);
        } else {
          _controller.upsertBlock(block.copyWith(source: edited));
        }
      case ConceptBlock():
        break;
    }
  }

  // ---- pen talk ----------------------------------------------------------

  Future<void> _askSelection() async {
    final ids = Set<String>.from(_selection);
    if (ids.isEmpty) {
      await _askPage();
      return;
    }
    final mode = await showPenTalkModeSheet(
      context,
      hasSelection: true,
      selectionCount: ids.length,
    );
    if (mode == null || !mounted) return;
    await _penTalk.ask(ids: ids, mode: mode, auto: false);
  }

  Future<void> _askPage() async {
    final mode = await showPenTalkModeSheet(
      context,
      hasSelection: false,
      selectionCount: 0,
    );
    if (mode == null || !mounted) return;
    await _penTalk.ask(ids: const {}, mode: mode, auto: false);
  }

  Future<void> _clearPenTalk() async {
    final editor = _controller.current;
    if (editor == null) return;
    final turns = PenTalkHistory.turnsFromBlocks(
      editor.doc.blocks,
      page: editor.pageNumber,
    );
    if (turns.isEmpty) return;
    final l10n = AppLocalizations.of(context);
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: Text(l10n.penTalkClear),
        content: Text(l10n.penTalkClearConfirm),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(dialogContext, false),
            child: Text(l10n.cancel),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(dialogContext, true),
            child: Text(l10n.penTalkClearAction),
          ),
        ],
      ),
    );
    if (confirmed != true || !mounted) return;
    // Drop an answer still in flight (and any queued ask); otherwise it would
    // repopulate the page just after the user cleared it.
    if (_penTalk.busy) {
      _penTalk.discardInFlight();
    } else {
      _penTalk.clearStatus(clearStrokes: true);
    }
    // Recompute: an answer may have landed while the confirmation was open.
    final latest = _controller.current;
    if (latest == null) return;
    final liveTurns = PenTalkHistory.turnsFromBlocks(
      latest.doc.blocks,
      page: latest.pageNumber,
    );
    _controller.deleteBlocks({for (final t in liveTurns) ...t.blockIds});
    _penTalk.clearStatus(clearLastAsk: true, clearStrokes: true);
    ScaffoldMessenger.of(context)
        .showSnackBar(SnackBar(content: Text(l10n.penTalkCleared)));
  }

  /// A suggested follow-up button inside an answer: ask it as a text
  /// follow-up of that answer's turn, exactly like the long-press menu does.
  Future<void> _askAboutAnswer(NoteBlock block, String question) async {
    final editor = _controller.current;
    if (editor == null || editor.pageNumber != block.page) return;
    final turn = PenTalkHistory.turnsFromBlocks(
      editor.doc.blocks,
      page: block.page,
    ).where((turn) => turn.blockIds.contains(block.id)).firstOrNull;
    if (turn == null) return;
    await _penTalk.ask(
      ids: turn.blockIds,
      mode: turn.mode,
      auto: false,
      textQuestion: question,
    );
  }

  Future<void> _showPenTalkBlockMenu(NoteBlock block) async {
    if (block.extra['source'] != PenTalkHistory.source) return;
    final l10n = AppLocalizations.of(context);
    final currentEditor = _controller.current;
    if (currentEditor == null) return;
    final turns = PenTalkHistory.turnsFromBlocks(
      currentEditor.doc.blocks,
      page: block.page,
    );
    final isLastTurn =
        turns.isNotEmpty && turns.last.blockIds.contains(block.id);
    final canRetry =
        isLastTurn && turns.last.stopped && _penTalk.canRetry;
    final action = await showModalBottomSheet<String>(
      context: context,
      useSafeArea: true,
      showDragHandle: true,
      // Three ListTiles plus the drag handle exceed the default half-height
      // sheet on a landscape phone; let it grow and scroll.
      isScrollControlled: true,
      builder: (sheetContext) => SingleChildScrollView(
        padding: const EdgeInsets.fromLTRB(12, 0, 12, 16),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            if (block.extra['role'] == PenTalkHistory.roleAssistant &&
                block.extra['stopped'] != true &&
                block.extra['interrupted'] != true)
              ListTile(
                key: const ValueKey('pen-talk-text-follow-up'),
                leading: const Icon(Icons.keyboard),
                title: Text(l10n.penTalkTextFollowUp),
                onTap: () => Navigator.pop(sheetContext, 'text-follow-up'),
              ),
            ListTile(
              leading: const Icon(InkIcons.copy),
              title: Text(l10n.copy),
              onTap: () => Navigator.pop(sheetContext, 'copy'),
            ),
            ListTile(
              leading: const Icon(InkIcons.pen),
              title: Text(l10n.penTalkEditReply),
              onTap: () => Navigator.pop(sheetContext, 'edit'),
            ),
            if (canRetry)
              ListTile(
                leading: const Icon(InkIcons.refresh),
                title: Text(l10n.penTalkRetryLast),
                onTap: () => Navigator.pop(sheetContext, 'retry'),
              ),
            ListTile(
              leading: const Icon(InkIcons.trash),
              title: Text(l10n.penTalkDeleteTurn),
              onTap: () => Navigator.pop(sheetContext, 'delete'),
            ),
          ],
        ),
      ),
    );
    if (!mounted || action == null) return;
    switch (action) {
      case 'text-follow-up':
        final question = await showPenTalkTextFollowUpDialog(context);
        if (!mounted ||
            question == null ||
            _controller.current?.pageNumber != block.page) {
          return;
        }
        final selectedTurn = turns
            .where((turn) => turn.blockIds.contains(block.id))
            .firstOrNull;
        if (selectedTurn == null) return;
        await _penTalk.ask(
          ids: selectedTurn.blockIds,
          mode: selectedTurn.mode,
          auto: false,
          textQuestion: question,
        );
      case 'copy':
        final text = switch (block) {
          MathBlock(:final latex) => '\$\$\n$latex\n\$\$',
          _ => block.source,
        };
        await Clipboard.setData(ClipboardData(text: text));
        if (!mounted) return;
        ScaffoldMessenger.of(context)
            .showSnackBar(SnackBar(content: Text(l10n.penTalkCopied)));
      case 'edit':
        await _editBlock(block);
      case 'retry':
        await _penTalk.retry();
      case 'delete':
        final editor = _controller.current;
        if (editor == null) return;
        final rawTurn = block.extra['turn'];
        final turn = rawTurn is num
            ? rawTurn.toInt()
            : int.tryParse('$rawTurn');
        final turns = PenTalkHistory.turnsFromBlocks(
          editor.doc.blocks,
          page: block.page,
        );
        for (final candidate in turns) {
          if (candidate.index == turn) {
            _controller.deleteBlocks(candidate.blockIds);
            break;
          }
        }
    }
  }

  /// Transcription and pen talk both drive the AI transport; stop the live
  /// conversation before opening the modal review flow.
  void _haltPenTalkForTranscribe() => _penTalk.suspendForTranscribe();

  Future<void> _resumePenTalkAfterTranscribe() async {
    _penTalk.resumeAfterTranscribe();
  }

  Future<void> _transcribeSelection() async {
    final editor = _controller.current;
    if (editor == null) return;
    _haltPenTalkForTranscribe();
    try {
      await runTranscribeFlow(
        context: context,
        ref: ref,
        controller: _controller,
        page: editor.page,
        selectedIds: Set<String>.from(_selection),
      );
    } finally {
      await _resumePenTalkAfterTranscribe();
    }
  }

  Future<void> _transcribePage() async {
    final editor = _controller.current;
    if (editor == null) return;
    _haltPenTalkForTranscribe();
    try {
      await runTranscribeFlow(
        context: context,
        ref: ref,
        controller: _controller,
        page: editor.page,
        selectedIds: const {},
      );
    } finally {
      await _resumePenTalkAfterTranscribe();
    }
  }

  /// Version history: commit now, list versions, restore one. Backend is git
  /// on desktop, snapshots where git is unavailable (Android).
  Future<void> _showHistory() async {
    final l10n = AppLocalizations.of(context);
    final vault = await ref.read(vaultProvider.future);
    if (vault == null) return;
    final noteDir = Directory(
      p.joinAll([vault.root.path, ...widget.relativePath.split('/')]),
    );
    if (!await noteDir.exists()) return;
    final history = await createNoteHistory(noteDir.path);
    if (!mounted) return;

    NoteVersion? restored;
    restored = await showDialog<NoteVersion>(
      context: context,
      builder: (dialogContext) {
        final messageController = TextEditingController();
        var versions = <NoteVersion>[];
        var loading = true;
        Future<void> reload(StateSetter setState) async {
          setState(() => loading = true);
          versions = await history.list();
          if (dialogContext.mounted) setState(() => loading = false);
        }

        return AlertDialog(
          title: Text(l10n.historyTitle),
          content: SizedBox(
            width: 420,
            child: StatefulBuilder(
              builder: (context, setState) {
                if (loading && versions.isEmpty) {
                  unawaited(reload(setState));
                }
                return Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      l10n.historyBackend(history.label),
                      style: Theme.of(context).textTheme.bodySmall,
                    ),
                    const SizedBox(height: 8),
                    Row(
                      children: [
                        Expanded(
                          child: TextField(
                            controller: messageController,
                            decoration: InputDecoration(
                              labelText: l10n.historyMessage,
                              isDense: true,
                            ),
                          ),
                        ),
                        const SizedBox(width: 8),
                        FilledButton.tonal(
                          onPressed: () async {
                            await history.commit(
                              messageController.text.trim().isEmpty
                                  ? l10n.historyDefaultMessage
                                  : messageController.text.trim(),
                            );
                            messageController.clear();
                            await reload(setState);
                          },
                          child: Text(l10n.historyCommit),
                        ),
                      ],
                    ),
                    const SizedBox(height: 12),
                    Flexible(
                      child: loading
                          ? const Padding(
                              padding: EdgeInsets.all(16),
                              child: Center(child: CircularProgressIndicator()),
                            )
                          : versions.isEmpty
                          ? Text(l10n.historyEmpty)
                          : ListView.builder(
                              shrinkWrap: true,
                              itemCount: versions.length,
                              itemBuilder: (listContext, index) {
                                final version = versions[index];
                                return ListTile(
                                  dense: true,
                                  leading: const Icon(Icons.history, size: 18),
                                  title: Text(
                                    version.message,
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                  ),
                                  subtitle: Text(
                                    DateFormat.yMd().add_Hm().format(
                                      version.time.toLocal(),
                                    ),
                                  ),
                                  trailing: TextButton(
                                    onPressed: () =>
                                        Navigator.pop(dialogContext, version),
                                    child: Text(l10n.historyRestore),
                                  ),
                                );
                              },
                            ),
                    ),
                  ],
                );
              },
            ),
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.pop(dialogContext),
              child: Text(l10n.close),
            ),
          ],
        );
      },
    );
    if (restored == null) return;
    // A stale answer must not be inserted into the restored version.
    _penTalk.discardInFlight(clearStrokes: false, clearLastAsk: true);
    await history.restore(restored.id);
    if (!mounted) return;
    // Reload the note from disk so the canvas reflects the restored content.
    final doc = await vault.read(widget.relativePath);
    _controller.replaceAll(doc);
    if (!mounted) return;
    _penTalk.clearStatus();
    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(content: Text(l10n.historyRestored(restored.message))),
    );
  }

  Future<void> _export(String kind) async {
    final editor = _controller.current;
    if (editor == null) return;
    if (kind == 'history') {
      await _controller.saveNow();
      if (!mounted) return;
      await _showHistory();
      return;
    }
    if (kind == 'wholeNote') {
      await _controller.saveNow();
      if (!mounted) return;
      await runWholeNoteMarkdownExport(
        context: context,
        ref: ref,
        doc: editor.doc,
      );
      return;
    }
    final messenger = ScaffoldMessenger.of(context);
    final l10n = AppLocalizations.of(context);
    try {
      final path = await ExportService.export(
        kind: kind,
        doc: editor.doc,
        page: editor.page,
        pageNumber: editor.pageNumber,
      );
      if (path == null) return;
      messenger.showSnackBar(SnackBar(content: Text(path)));
    } on Exception catch (e) {
      messenger.showSnackBar(SnackBar(content: Text(l10n.errorSaveNote('$e'))));
    }
  }

  Future<void> _refreshPreview() async {
    final editor = _controller.current;
    if (editor == null) return;
    try {
      final page = editor.page;
      final scale = math.min(0.8, 1400 / math.max(page.width, page.height));
      final image = await InkRasterizer.renderPage(page, scale: scale);
      final bytes = await ExportService.imageToPng(image);
      image.dispose();
      if (!mounted ||
          _controller.current?.doc.id != editor.doc.id ||
          _controller.current?.page.id != page.id) {
        return;
      }
      await ref
          .read(libraryProvider.notifier)
          .updatePreview(widget.relativePath, bytes);
    } on Exception {
      // Thumbnails are non-essential; never block editing for one.
    }
  }

  /// Deletes the note that is currently on the canvas. The canvas immediately
  /// moves on to another note (or a fresh one), so the app never shows an empty
  /// state that you have to climb out of.
  Future<void> _deleteNote() async {
    final l10n = AppLocalizations.of(context);
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: Text(l10n.deleteNote),
        content: Text(
          l10n.deleteNoteConfirm(
            _controller.current?.doc.title ?? widget.relativePath,
          ),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(dialogContext, false),
            child: Text(l10n.cancel),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(dialogContext, true),
            child: Text(l10n.delete),
          ),
        ],
      ),
    );
    if (confirmed != true) return;
    // A pen-talk answer that lands after the trash would recreate the folder.
    _penTalk.discardInFlight();
    // Drop unsaved writes first: the folder is about to be trashed and a
    // late save would recreate it.
    _controller.abandon();
    await ref.read(libraryProvider.notifier).deleteNote(widget.relativePath);
    if (!mounted) return;
    await ref.read(settingsProvider.notifier).setLastNote(null);
    // The boot provider is a snapshot (it does not watch settings), so drop its
    // cached answer — otherwise the canvas would keep pointing at the note we
    // just trashed.
    ref.invalidate(canvasNoteProvider);
  }

  @override
  Widget build(BuildContext context) {
    final l10n = AppLocalizations.of(context);
    final async = ref.watch(editorProvider(widget.relativePath));
    final controller = ref.read(editorProvider(widget.relativePath).notifier);

    final settings = ref.watch(settingsProvider).value;
    ref.listen(settingsProvider.select((s) => s.value?.penOnly), (
      previous,
      next,
    ) {
      if (next != null) controller.setPenOnly(next);
    });

    return async.when(
      loading: () => const Center(child: CircularProgressIndicator()),
      error: (error, _) => Center(
        child: Padding(
          padding: const EdgeInsets.all(32),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              const Icon(InkIcons.warning, size: 36),
              const SizedBox(height: 12),
              Text(l10n.errorLoadNote('$error'), textAlign: TextAlign.center),
              const SizedBox(height: 16),
              FilledButton(
                onPressed: () => ref.invalidate(canvasNoteProvider),
                child: Text(l10n.retry),
              ),
            ],
          ),
        ),
      ),
      data: (editor) {
        if (!_titleBound || _title.text != editor.doc.title) {
          _title.text = editor.doc.title;
          _titleBound = true;
        }
        final showGuides = settings?.showCanvasGuides ?? true;
        if (!identical(_statusBlocks, editor.doc.blocks) ||
            _statusPage != editor.pageNumber) {
          _statusBlocks = editor.doc.blocks;
          _statusPage = editor.pageNumber;
          _turnStatus = PenTalkHistory.status(
            editor.doc.blocks,
            editor.pageNumber,
          );
        }
        final canRetryPenTalk = _penTalk.canRetry;
        return SafeArea(
          child: _EditorBody(
            editor: editor,
            controller: controller,
            canvasKey: _canvasKey,
            stylusRingKey: _stylusRingKey,
            title: _title,
            selection: editor.selectedStrokeIds,
            showGuides: showGuides,
            onToggleGuides: () => ref
                .read(settingsProvider.notifier)
                .setShowCanvasGuides(!showGuides),
            onAddText: () => _addTextBlock(null),
            onAddMath: () => _addMathBlock(null),
            onStrokeCompleted: _penTalk.onLiveStroke,
            onEditBlock: _editBlock,
            onExport: _export,
            onDeleteNote: _deleteNote,
            onOpenLibrary: () => showLibrarySheet(context),
            onStopPenTalk: _penTalk.stop,
            onTogglePenTalk: _penTalk.toggleLive,
            onRetryPenTalk: _penTalk.retry,
            onAskPage: _askPage,
            onAskSelection: _askSelection,
            onTranscribeSelection: _transcribeSelection,
            onTranscribePage: _transcribePage,
            onClearPenTalk: _clearPenTalk,
            onDeleteLastPenTalkTurn: _penTalk.deleteLastTurn,
            onPenTalkBlockLongPress: _showPenTalkBlockMenu,
            onAnswerAsk: _askAboutAnswer,
            railVisible: _railVisible,
            onToggleRail: (visible) => setState(() => _railVisible = visible),
            topDockAtBottom: _topDockAtBottom,
            onFlipTopDock: () =>
                setState(() => _topDockAtBottom = !_topDockAtBottom),
            onOpenAiSettings: () => GoRouter.of(context).push('/settings'),
            penTalkOn: _penTalk.isLive,
            penTalkBusy: _penTalk.busy,
            penTalkPaused: _penTalk.paused,
            penTalkError: _penTalk.error,
            penTalkDraft: _penTalk.draft,
            penTalkTurns: _turnStatus.count,
            penTalkLastStopped: _turnStatus.lastStopped,
            canRetryPenTalk: canRetryPenTalk,
            stylusRingPosition: _stylusRingPosition,
            onStylusRingRequested: (position) =>
                setState(() => _stylusRingPosition = position),
            onStylusRingDismissed: () =>
                setState(() => _stylusRingPosition = null),
          ),
        );
      },
    );
  }
}

/// The canvas fills the page; every control floats above it.
///
/// This is the whole point of the layout: the paper is the page, not a widget
/// inside a window. There is no top bar, no back button and no page chrome —
/// just a title capsule and a small action capsule that stay out of the way.
class _EditorBody extends StatelessWidget {
  const _EditorBody({
    required this.editor,
    required this.controller,
    required this.canvasKey,
    required this.stylusRingKey,
    required this.title,
    required this.selection,
    required this.showGuides,
    required this.onToggleGuides,
    required this.onAddText,
    required this.onAddMath,
    required this.onStrokeCompleted,
    required this.onEditBlock,
    required this.onExport,
    required this.onDeleteNote,
    required this.onOpenLibrary,
    required this.onStopPenTalk,
    required this.onTogglePenTalk,
    required this.onRetryPenTalk,
    required this.onAskPage,
    required this.onAskSelection,
    required this.onTranscribeSelection,
    required this.onTranscribePage,
    required this.onClearPenTalk,
    required this.onDeleteLastPenTalkTurn,
    required this.onPenTalkBlockLongPress,
    required this.onAnswerAsk,
    required this.railVisible,
    required this.onToggleRail,
    required this.topDockAtBottom,
    required this.onFlipTopDock,
    required this.onOpenAiSettings,
    required this.penTalkOn,
    required this.penTalkBusy,
    required this.penTalkPaused,
    required this.penTalkDraft,
    required this.penTalkTurns,
    required this.penTalkLastStopped,
    required this.canRetryPenTalk,
    required this.stylusRingPosition,
    required this.onStylusRingRequested,
    required this.onStylusRingDismissed,
    this.penTalkError,
  });

  final EditorState editor;
  final EditorController controller;
  final GlobalKey<InkCanvasState> canvasKey;
  final GlobalKey<StylusRingMenuState> stylusRingKey;
  final TextEditingController title;
  final Set<String> selection;
  final bool showGuides;
  final VoidCallback onToggleGuides;
  final VoidCallback onAddText;
  final VoidCallback onAddMath;
  final ValueChanged<InkStroke>? onStrokeCompleted;
  final void Function(NoteBlock) onEditBlock;
  final void Function(String kind) onExport;
  final VoidCallback onDeleteNote;
  final VoidCallback onOpenLibrary;
  final VoidCallback onStopPenTalk;
  final VoidCallback onTogglePenTalk;
  final Future<void> Function() onRetryPenTalk;
  final Future<void> Function() onAskPage;
  final Future<void> Function() onAskSelection;
  final Future<void> Function() onTranscribeSelection;
  final Future<void> Function() onTranscribePage;
  final Future<void> Function() onClearPenTalk;
  final VoidCallback onDeleteLastPenTalkTurn;
  final void Function(NoteBlock) onPenTalkBlockLongPress;
  final void Function(NoteBlock block, String question) onAnswerAsk;

  /// The two docks' fold state.
  final bool railVisible;
  final ValueChanged<bool> onToggleRail;
  final bool topDockAtBottom;
  final VoidCallback onFlipTopDock;
  final VoidCallback onOpenAiSettings;
  final bool penTalkOn;
  final bool penTalkBusy;
  final bool penTalkPaused;
  final String? penTalkError;
  final ValueListenable<String> penTalkDraft;
  final int penTalkTurns;
  final bool penTalkLastStopped;
  final bool canRetryPenTalk;
  final Offset? stylusRingPosition;
  final ValueChanged<Offset> onStylusRingRequested;
  final VoidCallback onStylusRingDismissed;

  @override
  Widget build(BuildContext context) {
    final width = MediaQuery.sizeOf(context).width;
    final wide = width >= 720;
    const chromeTop = 66.0;

    return Stack(
      children: [
        Positioned.fill(
          child: EditorCanvas(
            canvasKey: canvasKey,
            controller: controller,
            showGuides: showGuides,
            onStylusRingRequested: onStylusRingRequested,
            onStylusRingDismissed: onStylusRingDismissed,
            menuOpen: stylusRingPosition != null,
            onStylusRingButton: stylusRingPosition == null
                ? null
                : (event) =>
                      stylusRingKey.currentState?.handleNativeButton(event),
            onStrokeCompleted: onStrokeCompleted,
            pageNavigationLocked: penTalkBusy,
            screenOverlay:
                penTalkBusy ||
                    penTalkError != null ||
                    (penTalkOn && penTalkTurns == 0)
                ? _PenTalkOverlay(
                    draft: penTalkDraft,
                    busy: penTalkBusy,
                    error: penTalkError,
                  )
                : null,
            onEditBlock: onEditBlock,
            onBlockLongPress: onPenTalkBlockLongPress,
            onAnswerAsk: onAnswerAsk,
            onRequestBlock: (point) {
              final tool = editor.tool.tool;
              if (tool == EditorTool.math) onAddMath();
              if (tool == EditorTool.text) onAddText();
            },
            onSideDockToggle: onToggleRail,
            onTopDockFlip: onFlipTopDock,
          ),
        ),
        if (wide && railVisible)
          Positioned(
            left: 10,
            top: chromeTop,
            bottom: 16,
            child: Center(
              child: EditorToolRail(
                tool: editor.tool,
                onTool: controller.setTool,
                onColor: controller.setColor,
                onWidth: controller.setWidth,
                onAddText: onAddText,
                onAddMath: onAddMath,
                onZoomIn: () => canvasKey.currentState?.zoomBy(1.25),
                onZoomOut: () => canvasKey.currentState?.zoomBy(0.8),
                onFitPage: () => canvasKey.currentState?.fitPage(),
              ),
            ),
          ),
        Positioned(
          top: topDockAtBottom ? null : 8,
          bottom: topDockAtBottom ? 8 : null,
          left: 12,
          // Leave the primary dock on the right edge clear.
          right: 72,
          child: CanvasHeader(
            title: title,
            saveState: editor.saveState,
            // Undoing an added page would otherwise bypass the busy-page lock.
            canUndo: !penTalkBusy && controller.canUndo,
            canRedo: !penTalkBusy && controller.canRedo,
            onUndo: controller.undo,
            onRedo: controller.redo,
            onTitleChanged: controller.setTitle,
            onExport: onExport,
            onDeleteNote: onDeleteNote,
            onOpenLibrary: onOpenLibrary,
            onOpenSettings: onOpenAiSettings,
            onAskPage: onAskPage,
            onTranscribePage: onTranscribePage,
            onClearPenTalk: onClearPenTalk,
            penTalkTurns: penTalkTurns,
            showGuides: showGuides,
            onToggleGuides: onToggleGuides,
            busy: penTalkBusy,
            onStop: onStopPenTalk,
            penTalkOn: penTalkOn,
            onTogglePenTalk: onTogglePenTalk,
            onFitPage: () => canvasKey.currentState?.fitPage(),
          ),
        ),
        if (penTalkOn ||
            penTalkPaused ||
            (penTalkLastStopped && canRetryPenTalk))
          Positioned(
            top: topDockAtBottom ? null : chromeTop,
            bottom: topDockAtBottom ? chromeTop : null,
            left: 80,
            child: Material(
              color: Theme.of(context).colorScheme.surfaceContainerHighest,
              borderRadius: BorderRadius.circular(16),
              child: Padding(
                padding: const EdgeInsets.symmetric(horizontal: 12),
                child: Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Text(
                      penTalkBusy
                          ? AppLocalizations.of(context).penTalkWriting
                          : penTalkPaused
                          ? AppLocalizations.of(context).penTalkPaused
                          : penTalkLastStopped
                          ? AppLocalizations.of(context).penTalkStoppedStatus
                          : AppLocalizations.of(context).penTalkEnabled,
                    ),
                    if (!penTalkBusy &&
                        canRetryPenTalk &&
                        (penTalkPaused || penTalkLastStopped))
                      TextButton(
                        onPressed: onRetryPenTalk,
                        child: Text(
                          AppLocalizations.of(context).penTalkRetryLast,
                        ),
                      ),
                    if (penTalkPaused)
                      TextButton(
                        onPressed: onOpenAiSettings,
                        child: Text(
                          AppLocalizations.of(context).openAiSettings,
                        ),
                      ),
                  ],
                ),
              ),
            ),
          ),
        if (stylusRingPosition != null)
          Positioned.fill(
            child: StylusRingMenu(
              key: stylusRingKey,
              center: stylusRingPosition!,
              tool: editor.tool,
              onTool: controller.setTool,
              onColor: controller.setColor,
              onWidth: controller.setWidth,
              onClose: onStylusRingDismissed,
            ),
          ),
        if (selection.isNotEmpty)
          Positioned(
            top: chromeTop + 6,
            right: 72,
            child: _SelectionActions(
              count: selection.length,
              onDelete: controller.deleteSelection,
              onAsk: onAskSelection,
              onTranscribe: onTranscribeSelection,
              onClear: controller.clearSelection,
            ),
          ),
      ],
    );
  }
}

class _PenTalkOverlay extends StatelessWidget {
  const _PenTalkOverlay({
    required this.draft,
    required this.busy,
    required this.error,
  });

  final ValueListenable<String> draft;
  final bool busy;
  final String? error;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final l10n = AppLocalizations.of(context);
    return SingleChildScrollView(
      key: const ValueKey('pen-talk-preview-scroll'),
      child: DecoratedBox(
        decoration: BoxDecoration(
          color: error != null
              ? scheme.errorContainer.withValues(alpha: 0.34)
              : scheme.primaryContainer.withValues(alpha: 0.30),
          border: Border(
            left: BorderSide(
              color: error != null ? scheme.error : scheme.primary,
              width: 3,
            ),
          ),
        ),
        child: Padding(
          padding: const EdgeInsets.fromLTRB(14, 10, 14, 12),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            mainAxisSize: MainAxisSize.min,
            children: [
              Row(
                children: [
                  Icon(
                    error != null ? InkIcons.warning : InkIcons.sparkle,
                    size: 16,
                    color: error != null ? scheme.error : scheme.primary,
                  ),
                  const SizedBox(width: 8),
                  Expanded(
                    child: Text(
                      error != null
                          ? l10n.penTalkErrorTitle
                          : busy
                          ? l10n.penTalkWriting
                          : l10n.penTalkTitle,
                      style: TextStyle(
                        color: error != null ? scheme.error : scheme.primary,
                        fontWeight: FontWeight.w700,
                        fontSize: 13,
                      ),
                    ),
                  ),
                ],
              ),
              if (error != null) ...[
                const SizedBox(height: 6),
                Text(
                  error!,
                  style: TextStyle(
                    color: scheme.onSurface,
                    fontSize: 12.5,
                    height: 1.4,
                  ),
                ),
                const SizedBox(height: 4),
                Text(
                  l10n.penTalkRetryFromBar,
                  style: TextStyle(
                    color: scheme.onSurfaceVariant,
                    fontSize: 11.5,
                    height: 1.4,
                  ),
                ),
              ] else
                ValueListenableBuilder<String>(
                  valueListenable: draft,
                  builder: (context, value, _) {
                    if (value.trim().isEmpty) {
                      return Padding(
                        padding: const EdgeInsets.only(top: 6),
                        child: Text(
                          busy ? l10n.penTalkReading : l10n.penTalkHint,
                          style: TextStyle(
                            color: scheme.onSurfaceVariant,
                            fontSize: 12.5,
                            height: 1.4,
                          ),
                        ),
                      );
                    }
                    return Padding(
                      padding: const EdgeInsets.only(top: 6),
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          StreamingAnswerBody(text: value),
                          if (busy)
                            Align(
                              alignment: Alignment.centerLeft,
                              child: SizedBox(
                                width: 14,
                                height: 14,
                                child: CircularProgressIndicator(
                                  strokeWidth: 2,
                                  color: scheme.primary,
                                ),
                              ),
                            ),
                        ],
                      ),
                    );
                  },
                ),
            ],
          ),
        ),
      ),
    );
  }
}

class _SelectionActions extends StatelessWidget {
  const _SelectionActions({
    required this.count,
    required this.onDelete,
    required this.onAsk,
    required this.onTranscribe,
    required this.onClear,
  });

  final int count;
  final VoidCallback onDelete;
  final VoidCallback onAsk;
  final VoidCallback onTranscribe;
  final VoidCallback onClear;

  @override
  Widget build(BuildContext context) {
    final l10n = AppLocalizations.of(context);
    final scheme = Theme.of(context).colorScheme;
    return Material(
      color: scheme.surfaceContainerHighest,
      borderRadius: BorderRadius.circular(20),
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 2),
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: 8),
              child: Text('$count', style: const TextStyle(fontSize: 12.5)),
            ),
            IconButton(
              tooltip: l10n.penTalkAskSelection,
              iconSize: 18,
              onPressed: onAsk,
              icon: const Icon(InkIcons.sparkle),
            ),
            IconButton(
              tooltip: l10n.transcribeSelection,
              iconSize: 18,
              onPressed: onTranscribe,
              icon: const Icon(InkIcons.scan),
            ),
            IconButton(
              tooltip: l10n.delete,
              iconSize: 18,
              onPressed: onDelete,
              icon: const Icon(InkIcons.trash),
            ),
            IconButton(
              tooltip: l10n.close,
              iconSize: 18,
              onPressed: onClear,
              icon: const Icon(InkIcons.close),
            ),
          ],
        ),
      ),
    );
  }
}

/// Utility used by the editor to turn a live ui.Image into PNG bytes.
Future<Uint8List> imageToPngBytes(ui.Image image) async {
  final data = await image.toByteData(format: ui.ImageByteFormat.png);
  return data!.buffer.asUint8List();
}
