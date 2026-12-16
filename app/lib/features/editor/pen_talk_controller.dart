import 'dart:async';
import 'dart:ui' show Rect;

import 'package:flutter/foundation.dart';

import '../../core/ai/pen_talk.dart';
import '../../core/ai/stream_preview_buffer.dart';
import '../../core/ai/transcript.dart';
import '../../core/model/block.dart';
import '../../core/model/note.dart';
import '../../core/model/page.dart';
import '../../core/model/stroke.dart';
import '../../ink/input/editor_tool.dart';
import '../../ink/render/transcribe_crop.dart';
import '../settings/app_settings.dart';
import 'editor_controller.dart';
import 'pen_talk_flow.dart';
import 'pen_talk_layout.dart';

/// Localised status strings injected by the editor view so [PenTalkController]
/// never retains a [BuildContext] across async awaits.
typedef PenTalkStrings = ({
  String queued,
  String drawSomething,
  String aiNotConfigured,
  String empty,
  String interrupted,
});

/// Owns the pen-talk conversation session, live-mode debounce, request queue
/// and coalesced streaming draft for one open editor instance.
class PenTalkController extends ChangeNotifier {
  PenTalkController({
    required this._editorController,
    required this._readSettings,
    required this._readApiKey,
    required this._acquireSession,
    required this._strings,
    required this._onNotice,
  });

  final EditorController Function() _editorController;
  final Future<AppSettings> Function() _readSettings;
  final Future<String?> Function() _readApiKey;
  final PenTalkSession Function() _acquireSession;
  final PenTalkStrings Function() _strings;
  final void Function(String message) _onNotice;

  bool _on = false;
  bool _busy = false;
  bool _paused = false;
  bool _discardResult = false;
  bool _suspended = false;
  bool _stopRequested = false;
  bool _disposed = false;
  String? _error;

  final ValueNotifier<String> _draft = ValueNotifier<String>('');
  late final StreamPreviewBuffer _previewBuffer = StreamPreviewBuffer((value) {
    if (!_disposed) _draft.value = value;
  });

  final Set<String> _strokeIds = {};
  Timer? _liveDebounce;
  PenTalkSession? _sessionInstance;
  DateTime _lastAutoAsk = DateTime.fromMillisecondsSinceEpoch(0);
  final List<({Set<String> ids, PenTalkMode mode, String? textQuestion})>
  _queue = [];
  ({Set<String> ids, PenTalkMode mode, String? textQuestion})? _lastAsk;

  bool get isLive => _on;
  bool get busy => _busy;
  bool get paused => _paused;
  String? get error => _error;
  bool get canRetry => _lastAsk != null;
  ValueListenable<String> get draft => _draft;

  PenTalkSession get _session => _sessionInstance ??= _acquireSession();

  void _emit() {
    if (!_disposed) notifyListeners();
  }

  /// Turns live pen talk on or off. Turning it off cancels any in-flight turn;
  /// already streamed text is preserved as a stopped turn.
  void toggleLive() {
    final turnOff = _on;
    if (turnOff) {
      _liveDebounce?.cancel();
      _strokeIds.clear();
      _queue.clear();
      if (_busy) stop();
    }
    _on = !turnOff;
    if (!turnOff) {
      _paused = false;
      _error = null;
    }
    _emit();
  }

  void onLiveStroke(InkStroke stroke) {
    if (!_on) return;
    final editor = _editorController().current;
    if (editor == null) return;
    // Only the pen makes a question. Highlighter strokes, erasing and lasso
    // never start a turn.
    if (editor.tool.tool != EditorTool.pen) return;
    if (stroke.points.length < 2) return;
    _strokeIds.add(stroke.id);
    _liveDebounce?.cancel();
    _liveDebounce = Timer(
      const Duration(milliseconds: 1200),
      () => unawaited(_flushAuto()),
    );
  }

  Future<void> _flushAuto() async {
    if (_disposed || !_on || _paused || _suspended || _busy) return;
    if (_strokeIds.isEmpty) return;
    final editor = _editorController().current;
    if (editor == null) return;
    if (!penTalkHasEnoughInk(editor.page, _strokeIds)) {
      // Keep the ids: the next stroke may complete the mark.
      return;
    }
    final elapsed = DateTime.now().difference(_lastAutoAsk);
    if (elapsed < const Duration(milliseconds: 1500)) {
      _liveDebounce?.cancel();
      _liveDebounce = Timer(
        const Duration(milliseconds: 1500) - elapsed,
        () => unawaited(_flushAuto()),
      );
      return;
    }
    final settings = await _readSettings();
    if (_disposed || !_on || _paused || _suspended || _busy) return;
    final ids = Set<String>.from(_strokeIds);
    _strokeIds.clear();
    _lastAutoAsk = DateTime.now();
    await ask(ids: ids, mode: settings.penTalkMode, auto: true);
  }

  Future<void> ask({
    required Set<String> ids,
    required PenTalkMode mode,
    required bool auto,
    String? textQuestion,
  }) async {
    if (_disposed) return;
    final textOnly = textQuestion != null;
    if (textOnly &&
        (textQuestion.trim().isEmpty || textQuestion.length > 2000)) {
      return;
    }
    final strings = _strings();
    if (_busy) {
      if (auto) {
        _strokeIds.addAll(ids);
      } else {
        _queue.add((
          ids: Set<String>.from(ids),
          mode: mode,
          textQuestion: textQuestion,
        ));
        _onNotice(strings.queued);
      }
      return;
    }
    if (auto && (!_on || _paused || _suspended)) return;
    _discardResult = false;
    _stopRequested = false;
    final controller = _editorController();
    final editor = controller.current;
    if (editor == null) return;
    final page = editor.page;
    final pageNumber = editor.pageNumber;
    if (textOnly &&
        !editor.doc
            .blocksOn(pageNumber)
            .any(
              (block) =>
                  ids.contains(block.id) &&
                  block.extra['role'] == PenTalkHistory.roleAssistant,
            )) {
      _schedulePending();
      return;
    }
    if (!textOnly && page.strokes.isEmpty) {
      _error = strings.drawSomething;
      _emit();
      _schedulePending();
      return;
    }
    if (!textOnly &&
        ids.isNotEmpty &&
        !page.strokes.any((s) => ids.contains(s.id))) {
      _error = strings.drawSomething;
      _emit();
      _schedulePending();
      return;
    }
    final inkIds = ids.isEmpty
        ? {for (final stroke in page.strokes) stroke.id}
        : ids;
    if (!textOnly && !penTalkHasEnoughInk(page, inkIds)) {
      _error = strings.drawSomething;
      _emit();
      _schedulePending();
      return;
    }
    final crop = textOnly ? null : TranscribeCrop.forPage(page, ids);
    if (!textOnly && crop == null) {
      _error = strings.drawSomething;
      _emit();
      _schedulePending();
      return;
    }
    final questionIds = ids.isEmpty
        ? {for (final stroke in page.strokes) stroke.id}
        : Set<String>.from(ids);
    final typedIds = ids.isEmpty
        ? {
            for (final block in editor.doc.blocksOn(pageNumber))
              if (block.extra['role'] != PenTalkHistory.roleAssistant &&
                  block is! ConceptBlock)
                block.id,
          }
        : null;
    final anchor = textOnly
        ? editor.doc
              .blocksOn(pageNumber)
              .where((b) => ids.contains(b.id))
              .fold<Rect>(
                Rect.zero,
                (bounds, b) => bounds.expandToInclude(
                  Rect.fromLTWH(
                    b.rect.x,
                    b.rect.y,
                    b.rect.width,
                    b.rect.height,
                  ),
                ),
              )
        : answerAnchor(
            page,
            questionIds,
            editor.doc,
            pageNumber,
            typedIds: typedIds,
          );
    final inkRects = penTalkInkRects(page);
    final turnsBefore = PenTalkHistory.turnsFromBlocks(
      editor.doc.blocks,
      page: pageNumber,
    );

    // Busy is set synchronously before any await so a second pen-up cannot
    // start a parallel request.
    _busy = true;
    _error = null;
    if (!auto) _paused = false;
    _lastAsk = (
      ids: Set<String>.from(ids),
      mode: mode,
      textQuestion: textQuestion,
    );
    _previewBuffer.clear();
    _draft.value = '';
    _emit();

    bool liveStillWanted() =>
        !_stopRequested && (!auto || (_on && !_paused && !_suspended));

    final AppSettings settings;
    final String? key;
    final String prompt;
    final PenTalkImages? images;
    try {
      settings = await _readSettings();
      key = await _readApiKey();
      if (_disposed) return;
      if (!liveStillWanted()) {
        _busy = false;
        _emit();
        _schedulePending();
        return;
      }
      final ready =
          (!settings.ai.provider.needsKey || (key != null && key.isNotEmpty)) &&
          settings.ai.effectiveBaseUrl.trim().isNotEmpty;
      if (!ready) {
        _busy = false;
        _error = strings.aiNotConfigured;
        _paused = true;
        _emit();
        _schedulePending();
        return;
      }
      prompt = await loadPenTalkPrompt(settings.ai);
      final live = _editorController().current;
      if (_disposed || live == null || live.page.id != page.id) {
        if (!_disposed) {
          _queue.clear();
          _strokeIds.clear();
          _busy = false;
          _emit();
        }
        return;
      }
      if (!liveStillWanted()) {
        _busy = false;
        _emit();
        _schedulePending();
        return;
      }
      if (!textOnly &&
          ids.isNotEmpty &&
          !live.page.strokes.any((s) => ids.contains(s.id))) {
        _busy = false;
        _error = strings.drawSomething;
        _emit();
        _schedulePending();
        return;
      }
      images = textOnly
          ? null
          : await renderPenTalkImages(
              live.page,
              ids,
              includePageContext: auto && turnsBefore.isNotEmpty,
            );
      if (!textOnly && images == null) {
        if (_disposed) return;
        _busy = false;
        _error = strings.empty;
        _emit();
        _schedulePending();
        return;
      }
      if (_disposed) return;
      if (!liveStillWanted()) {
        _busy = false;
        _emit();
        _schedulePending();
        return;
      }
    } on Object catch (error) {
      _fail(error);
      return;
    }
    if (_disposed || _editorController().current?.page.id != page.id) {
      if (!_disposed) {
        _queue.clear();
        _strokeIds.clear();
        _busy = false;
        _emit();
      }
      return;
    }
    if (!liveStillWanted()) {
      _busy = false;
      _emit();
      _schedulePending();
      return;
    }

    final session = _session;
    final activeController = _editorController();
    final currentDoc = activeController.current?.doc;
    final typedContext = textOnly || currentDoc == null || ids.isNotEmpty
        ? null
        : typedPageContext(currentDoc, pageNumber, mode);
    int? textTurn;
    if (textOnly) {
      textTurn = PenTalkHistory.nextTurn(
        activeController.current!.doc.blocks,
        page: pageNumber,
      );
      final questionPlacement = PenTalkLayout.place(
        page: page,
        pageNumber: pageNumber,
        anchor: anchor,
        existing: activeController.current!.doc.blocksOn(pageNumber),
        ink: inkRects,
        chunks: [TranscriptChunk.text(textQuestion)],
        turn: textTurn,
        mode: mode,
        model: settings.ai.effectiveModel,
      );
      final questionBlock = questionPlacement.blocks.single as TextBlock;
      activeController.insertBlocks([
        TextBlock(
          id: questionBlock.id,
          page: questionBlock.page,
          rect: questionBlock.rect,
          markdown: questionBlock.markdown,
          fontSize: questionBlock.fontSize,
          extra: {
            ...questionBlock.extra,
            'role': 'user',
            'inputPath': 'text',
          },
        ),
      ], label: 'Add text follow-up');
    }

    final PenTalkResult result;
    try {
      result = await session.run(
        config: settings.ai,
        apiKey: key ?? '',
        png: textOnly ? Uint8List(0) : images!.crop,
        pagePng: textOnly ? null : images!.page,
        prompt: prompt,
        instruction: textOnly
            ? PenTalkPrompt.textFollowUp(
                textQuestion,
                language: settings.penTalkLanguage,
                detail: settings.penTalkDetail,
              )
            : [
                PenTalkPrompt.instruction(
                  mode: mode,
                  detail: settings.penTalkDetail,
                  language: settings.penTalkLanguage,
                  hasPageContext: images!.page != null,
                  isWholePage: ids.isEmpty,
                ),
                ?typedContext,
              ].join('\n\n'),
        history: textOnly
            ? PenTalkHistory.messages(
                turnsBefore
                    .where((turn) => turn.blockIds.any(ids.contains))
                    .toList(),
              )
            : !auto && ids.isNotEmpty
            ? const []
            : PenTalkHistory.messages(turnsBefore),
        onDelta: _onDraft,
      );
    } on Object catch (error) {
      _fail(error);
      return;
    }
    _previewBuffer.clear();
    if (_disposed) return;

    final latestController = _editorController();
    final latest = latestController.current;
    if (latest == null || latest.page.id != page.id) {
      _busy = false;
      _draft.value = '';
      _queue.clear();
      _strokeIds.clear();
      _discardResult = false;
      _emit();
      return;
    }
    if (_discardResult) {
      _discardResult = false;
      _busy = false;
      _draft.value = '';
      _emit();
      _schedulePending();
      return;
    }
    if (result.failed && result.cleaned.trim().isEmpty) {
      _busy = false;
      _error = result.error;
      _paused = true;
      _draft.value = '';
      _emit();
      _schedulePending();
      return;
    }
    if (result.cleaned.trim().isEmpty) {
      _busy = false;
      _draft.value = '';
      if (!result.stopped) {
        _error = strings.empty;
        _paused = auto;
      }
      _emit();
      _schedulePending();
      return;
    }
    final turn =
        textTurn ??
        PenTalkHistory.nextTurn(latest.doc.blocks, page: pageNumber);
    final placement = PenTalkLayout.place(
      page: latest.page,
      pageNumber: pageNumber,
      anchor:
          !textOnly &&
              latest.page.strokes.any((s) => questionIds.contains(s.id))
          ? answerAnchor(
              latest.page,
              questionIds,
              latest.doc,
              pageNumber,
              typedIds: typedIds,
            )
          : anchor,
      existing: latest.doc.blocksOn(pageNumber),
      ink: penTalkInkRects(latest.page),
      chunks: result.chunks,
      interaction: result.interaction,
      turn: turn,
      mode: mode,
      model: result.model,
      stopped: result.stopped,
      interrupted: result.failed,
    );
    if (placement.isEmpty) {
      _busy = false;
      _draft.value = '';
      _error = strings.empty;
      _paused = auto;
      _emit();
      _schedulePending();
      return;
    }
    latestController.insertBlocks(
      placement.blocks,
      label: result.stopped ? 'Add stopped answer' : 'Add answer',
    );
    _busy = false;
    _paused = result.failed;
    _error = result.failed ? '${strings.interrupted}\n${result.error}' : null;
    _draft.value = '';
    _emit();
    _schedulePending();
  }

  void _onDraft(String draft) {
    if (_disposed) return;
    _previewBuffer.add(draft);
  }

  void _schedulePending() {
    if (_disposed || _busy) return;
    if (_queue.isNotEmpty) {
      final queued = _queue.removeAt(0);
      unawaited(
        ask(
          ids: queued.ids,
          mode: queued.mode,
          auto: false,
          textQuestion: queued.textQuestion,
        ),
      );
      return;
    }
    if (!_on || _paused) return;
    if (_strokeIds.isEmpty) return;
    _liveDebounce?.cancel();
    _liveDebounce = Timer(
      const Duration(milliseconds: 350),
      () => unawaited(_flushAuto()),
    );
  }

  void stop() {
    if (!_busy) return;
    _stopRequested = true;
    _sessionInstance?.cancel();
  }

  void _fail(Object error) {
    _previewBuffer.clear();
    if (_disposed) return;
    _busy = false;
    _error = '$error';
    _paused = true;
    _draft.value = '';
    _emit();
    _schedulePending();
  }

  Future<void> retry() async {
    final askTarget = _lastAsk;
    _error = null;
    _paused = false;
    _emit();
    if (askTarget == null) {
      _schedulePending();
      return;
    }
    await ask(
      ids: askTarget.ids,
      mode: askTarget.mode,
      auto: false,
      textQuestion: askTarget.textQuestion,
    );
  }

  /// Drops any in-flight or queued pen-talk work so stale output cannot land
  /// after clearing answers, restoring history or trashing the note.
  void discardInFlight({
    bool clearStrokes = true,
    bool clearLastAsk = false,
  }) {
    _queue.clear();
    if (clearStrokes) _strokeIds.clear();
    if (clearLastAsk) _lastAsk = null;
    _discardResult = true;
    _stopRequested = true;
    _sessionInstance?.cancel();
  }

  void clearStatus({bool clearLastAsk = false, bool clearStrokes = false}) {
    if (clearLastAsk) _lastAsk = null;
    if (clearStrokes) _strokeIds.clear();
    _error = null;
    _paused = false;
    _emit();
  }

  void deleteLastTurn() {
    final controller = _editorController();
    final editor = controller.current;
    if (editor == null) return;
    final turns = PenTalkHistory.turnsFromBlocks(
      editor.doc.blocks,
      page: editor.pageNumber,
    );
    if (turns.isEmpty) return;
    controller.deleteBlocks(turns.last.blockIds);
    _lastAsk = null;
    _error = null;
    _paused = false;
    _emit();
  }

  void suspendForTranscribe() {
    _suspended = true;
    _stopRequested = true;
    _liveDebounce?.cancel();
    _strokeIds.clear();
    _queue.clear();
    if (_busy) {
      _discardResult = true;
      _sessionInstance?.cancel();
    }
  }

  void resumeAfterTranscribe() {
    _suspended = false;
    if (!_disposed) _schedulePending();
  }

  /// Anchor below the newest handwriting or typed block.
  static Rect answerAnchor(
    NotePage page,
    Set<String> ids,
    NoteDoc doc,
    int pageNumber, {
    Set<String>? typedIds,
  }) {
    final inkAnchor = penTalkAnchor(page, ids);
    if (typedIds == null) return inkAnchor;
    var typedBottom = 0.0;
    for (final block in doc.blocksOn(pageNumber)) {
      if (!typedIds.contains(block.id)) continue;
      if (block.rect.bottom > typedBottom) typedBottom = block.rect.bottom;
    }
    if (typedBottom <= inkAnchor.bottom) return inkAnchor;
    return Rect.fromLTRB(0, typedBottom + 8, page.width, typedBottom + 8);
  }

  /// Text the page already carries as typed text/math blocks.
  static String? typedPageContext(
    NoteDoc doc,
    int pageNumber,
    PenTalkMode mode,
  ) {
    final texts = <String>[];
    for (final block in doc.blocksOn(pageNumber)) {
      if (block.extra['role'] == PenTalkHistory.roleAssistant) continue;
      final text = switch (block) {
        TextBlock(:final markdown) => markdown.trim(),
        MathBlock(:final latex) =>
          latex.trim().isEmpty ? '' : '\$\$${latex.trim()}\$\$',
        ConceptBlock() => '',
      };
      if (text.isEmpty) continue;
      texts.add(text);
    }
    if (texts.isEmpty) return null;
    final current = texts.last;
    final earlier = texts.length > 1
        ? texts.sublist(0, texts.length - 1).join('\n\n')
        : '';
    final clippedCurrent = current.length > 3000
        ? '${current.substring(0, 3000)}\n…'
        : current;
    final lead = switch (mode) {
      PenTalkMode.check =>
        'The page also carries typed text. The newest part below is the '
            "student's own work to be checked: point at the first incorrect "
            'step and say why it is wrong, then give the corrected result.',
      PenTalkMode.hint =>
        'The page also carries typed text. The newest part below is what the '
            'student wants a hint for. Do not reveal the answer.',
      PenTalkMode.explain =>
        'The page also carries typed text. The newest part below is what to '
            'explain the method or idea behind.',
      PenTalkMode.solve =>
        'The page also carries typed text. Answer THIS newest part directly '
            'and do not ask the user to confirm what they meant:',
    };
    final buffer = StringBuffer()
      ..writeln(lead)
      ..writeln()
      ..writeln(clippedCurrent);
    if (earlier.isNotEmpty) {
      final clippedEarlier = earlier.length > 2000
          ? '${earlier.substring(0, 2000)}\n…'
          : earlier;
      buffer
        ..writeln()
        ..writeln(
          'Earlier typed text on the page has already been answered. Use it as '
          'context only; do not answer it again:',
        )
        ..writeln()
        ..writeln(clippedEarlier);
    }
    return buffer.toString().trim();
  }

  @override
  void dispose() {
    _disposed = true;
    _liveDebounce?.cancel();
    // Cancel our turn but leave the provider-owned client alive for the next
    // note; the provider disposes it with the app scope.
    _sessionInstance?.cancel();
    _previewBuffer.dispose();
    _draft.dispose();
    super.dispose();
  }
}
