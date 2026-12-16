import 'dart:async';
import 'dart:io';

import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../core/format/note_codec.dart';
import '../../core/history/edit_history.dart';
import '../../core/model/block.dart';
import '../../core/model/ids.dart';
import '../../core/model/note.dart';
import '../../core/model/page.dart';
import '../../core/model/page_grid.dart';
import '../../core/model/stroke.dart';
import '../../core/vault/vault.dart';
import '../../ink/input/editor_tool.dart';
import '../../ink/render/canvas_document.dart';
import '../settings/settings_controller.dart';

enum SaveState { clean, dirty, saving, failed }

class EditorState implements InkCanvasStateView {
  const EditorState({
    required this.doc,
    required this.vault,
    this.activePage = 0,
    this.saveState = SaveState.clean,
    this.error,
    this.tool = const ToolState(),
    this.selectedStrokeIds = const {},
  });

  @override
  final NoteDoc doc;
  final Vault vault;

  /// Zero-based active page index.
  @override
  final int activePage;
  final SaveState saveState;
  final String? error;
  @override
  final ToolState tool;
  @override
  final Set<String> selectedStrokeIds;

  @override
  NotePage get page => doc.pages[activePage.clamp(0, doc.pages.length - 1)];
  @override
  int get pageNumber => activePage.clamp(0, doc.pages.length - 1) + 1;

  EditorState copyWith({
    NoteDoc? doc,
    int? activePage,
    SaveState? saveState,
    String? error,
    bool clearError = false,
    ToolState? tool,
    Set<String>? selectedStrokeIds,
  }) => EditorState(
    doc: doc ?? this.doc,
    vault: vault,
    activePage: activePage ?? this.activePage,
    saveState: saveState ?? this.saveState,
    error: clearError ? null : (error ?? this.error),
    tool: tool ?? this.tool,
    selectedStrokeIds: selectedStrokeIds ?? this.selectedStrokeIds,
  );
}

class EditorController extends AsyncNotifier<EditorState>
    implements InkCanvasController {
  EditorController(this.relativePath);

  final String relativePath;
  final EditHistory<NoteDoc> _history = EditHistory();
  Timer? _saveTimer;
  bool _disposed = false;
  bool _lifecycleAttached = false;
  bool _abandoned = false;
  Future<void>? _saveInFlight;

  bool get _active => !_disposed && ref.mounted;

  void _ensureLifecycle() {
    if (_lifecycleAttached || !_active) return;
    _lifecycleAttached = true;
    ref.onDispose(() {
      _saveTimer?.cancel();
      final value = _latest;
      _disposed = true;
      if (value != null && value.saveState == SaveState.dirty && !_abandoned) {
        unawaited(_startSave());
      }
    });
  }

  /// The last value published to [state]. Riverpod 3 forbids reading `state`
  /// inside `onDispose`, so disposal uses this snapshot instead.
  EditorState? _latest;

  /// The last document successfully read from or written to disk, used by
  /// [Vault.write] to skip rewriting unchanged `.ink.json` sidecars.
  NoteDoc? _lastSavedDoc;

  @override
  Future<EditorState> build() async {
    _ensureLifecycle();
    final vault = await ref.read(vaultProvider.future);
    if (vault == null) throw StateError('No vault is open.');
    final doc = await vault.read(relativePath);
    _lastSavedDoc = doc;
    final settings = await ref.read(settingsProvider.future);
    final initial = EditorState(
      doc: doc,
      vault: vault,
      tool: ToolState(penOnly: settings.penOnly),
    );
    _latest = initial;
    return initial;
  }

  /// Read-only snapshot for widgets (Riverpod keeps `state` protected).
  @override
  EditorState? get current => _active ? state.value : null;

  /// Replaces the whole document (e.g. after a history restore). The doc was
  /// already written to disk, so this only resyncs memory and resets undo.
  void replaceAll(NoteDoc doc) {
    final value = _value;
    if (value == null) return;
    _history.clear();
    _lastSavedDoc = doc;
    _set(
      EditorState(
        doc: doc,
        vault: value.vault,
        tool: value.tool,
        saveState: SaveState.clean,
      ),
    );
  }

  EditorState? get _value => _active ? state.value : null;
  bool get canUndo => _history.canUndo;
  bool get canRedo => _history.canRedo;
  String? get undoLabel => _history.undoLabel;
  String? get redoLabel => _history.redoLabel;

  void _set(EditorState next) {
    _ensureLifecycle();
    _latest = next;
    if (!_active) return;
    state = AsyncData(next);
  }

  /// Applies a document change as one undoable step.
  void mutate(
    NoteDoc Function(NoteDoc doc) change, {
    required String label,
    bool coalesce = false,
    bool keepSelection = false,
  }) {
    final current = _value;
    if (current == null) return;
    final before = current.doc;
    final changed = change(before);
    if (identical(before, changed)) return;
    final after = changed.copyWith(updated: DateTime.now());
    _history.push(
      before: before,
      after: after,
      label: label,
      coalesce: coalesce,
    );
    _set(
      current.copyWith(
        doc: after,
        saveState: SaveState.dirty,
        selectedStrokeIds: keepSelection ? current.selectedStrokeIds : const {},
        clearError: true,
      ),
    );
    _scheduleSave();
  }

  void undo() {
    final current = _value;
    if (current == null) return;
    final restored = _history.undo(current.doc);
    if (restored == null) return;
    _set(
      current.copyWith(
        doc: restored,
        activePage: current.activePage.clamp(0, restored.pages.length - 1),
        saveState: SaveState.dirty,
        selectedStrokeIds: const {},
      ),
    );
    _scheduleSave();
  }

  void redo() {
    final current = _value;
    if (current == null) return;
    final restored = _history.redo(current.doc);
    if (restored == null) return;
    _set(
      current.copyWith(
        doc: restored,
        activePage: current.activePage.clamp(0, restored.pages.length - 1),
        saveState: SaveState.dirty,
        selectedStrokeIds: const {},
      ),
    );
    _scheduleSave();
  }

  // ---- pages -------------------------------------------------------------

  static const _pageGridKey = 'page_grid';

  PageGrid? _grid;
  @override
  PageGrid get pageGrid {
    final doc = _value!.doc;
    final raw = doc.extra[_pageGridKey];
    final existing = _grid;
    if (existing != null &&
        identical(existing.pages, doc.pages) &&
        identical(existing.raw, raw)) {
      return existing;
    }
    return _grid = PageGrid(doc.pages, raw);
  }

  Map<String, GridPosition> get pagePositions =>
      _value == null ? const {} : pageGrid.positions;
  @override
  GridPosition? pagePosition(NotePage page) => pagePositions[page.id];

  /// Returns the page index at an absolute grid coordinate, or null.
  @override
  int? pageAt(int x, int y) => _value == null ? null : pageGrid.at(x, y);

  @override
  void selectPage(int index) {
    final current = _value;
    if (current == null || index < 0 || index >= current.doc.pages.length) {
      return;
    }
    _set(current.copyWith(activePage: index, selectedStrokeIds: const {}));
  }

  /// Moves to a neighbouring sheet; creation happens only on an explicit
  /// cardinal navigation request, never from drawing or streamed content.
  @override
  bool navigatePage(int dx, int dy, {bool create = true}) {
    final current = _value;
    if (current == null || dx.abs() + dy.abs() != 1) return false;
    final positions = pagePositions;
    final origin = positions[current.page.id]!;
    final x = origin.x + dx;
    final y = origin.y + dy;
    final existing = pageAt(x, y);
    if (existing != null) {
      selectPage(existing);
      return true;
    }
    if (!create) return false;
    final id = Ids.next();
    final page = NotePage(
      id: id,
      strokes: const [],
      paper: current.page.paper,
      // Legacy documents can contain arbitrary sidecar paths. A fresh unique
      // path avoids deleting/overwriting a previous page's ink on save.
      inkPath: 'ink/page-$id.ink.json',
    );
    mutate(
      (doc) => doc
          .addPage(page)
          .copyWith(
            extra: {
              ...doc.extra,
              _pageGridKey: {
                for (final entry in positions.entries)
                  entry.key: {'x': entry.value.x, 'y': entry.value.y},
                page.id: {'x': x, 'y': y},
              },
            },
          ),
      label: 'Add page',
    );
    selectPage(current.doc.pages.length);
    return true;
  }

  /// Stops this editor from writing again. Used right before the note folder
  /// is trashed, where a late autosave would recreate it.
  void abandon() {
    _saveTimer?.cancel();
    _abandoned = true;
    final current = _value;
    if (current != null) _set(current.copyWith(saveState: SaveState.clean));
  }

  void setPaper(PaperKind paper) {
    final current = _value;
    if (current == null) return;
    final page = current.page;
    mutate(
      (doc) => doc.replacePage(page.copyWith(paper: paper)),
      label: 'Paper',
    );
  }

  // ---- ink ---------------------------------------------------------------

  /// Clips [stroke] to the finite A4 sheet, appends it as a single undo step,
  /// and returns the persisted stroke.
  @override
  InkStroke addStroke(InkStroke stroke) {
    final page = _value?.page;
    if (page == null) return stroke;
    final clipped = _clipStroke(stroke);
    _appendClipped(page, [clipped]);
    return clipped;
  }

  /// Commits a lasso movement without moving ink outside the finite A4 sheet.
  @override
  bool replaceStrokesInBounds(List<InkStroke> strokes, String label) {
    final current = _value;
    if (current == null) return false;
    final page = current.page;
    final originals = {for (final stroke in page.strokes) stroke.id: stroke};
    // Reject the entire movement if a changed stroke crosses the boundary;
    // this preserves its geometry and any existing out-of-bounds legacy ink.
    for (final stroke in strokes) {
      final original = originals[stroke.id];
      if (identical(stroke, original)) continue;
      if (stroke.points.any(
        (p) => p.x < 0 || p.y < 0 || p.x > a4Width || p.y > a4Height,
      )) {
        return false;
      }
    }
    replaceStrokes(strokes, label);
    return true;
  }

  InkStroke _clipStroke(InkStroke stroke) {
    if (stroke.points.every(
      (p) => p.x >= 0 && p.y >= 0 && p.x <= a4Width && p.y <= a4Height,
    )) {
      return stroke;
    }
    return stroke.withPoints([
      for (final point in stroke.points)
        InkPoint(
          point.x.clamp(0.0, a4Width),
          point.y.clamp(0.0, a4Height),
          point.pressure,
          point.tilt,
        ),
    ]);
  }

  void addStrokes(List<InkStroke> strokes) {
    if (strokes.isEmpty) return;
    final current = _value;
    if (current == null) return;
    _appendClipped(current.page, strokes.map(_clipStroke).toList());
  }

  void _appendClipped(NotePage page, List<InkStroke> strokes) {
    mutate(
      (doc) => doc.replacePage(
        page.copyWith(strokes: [...page.strokes, ...strokes]),
      ),
      label: strokes.length == 1
          ? 'Add stroke'
          : 'Add ${strokes.length} strokes',
    );
  }

  @override
  void removeStrokes(Set<String> ids, {List<InkStroke> add = const []}) {
    if (ids.isEmpty && add.isEmpty) return;
    final current = _value;
    if (current == null) return;
    final page = current.page;
    mutate(
      (doc) => doc.replacePage(
        page.copyWith(
          strokes: [
            for (final s in page.strokes)
              if (!ids.contains(s.id)) s,
            ...add,
          ],
        ),
      ),
      label: ids.length <= 1 ? 'Erase stroke' : 'Erase ${ids.length} strokes',
    );
  }

  void replaceStrokes(List<InkStroke> strokes, String label) {
    final current = _value;
    if (current == null) return;
    final page = current.page;
    mutate(
      (doc) => doc.replacePage(page.copyWith(strokes: strokes)),
      label: label,
    );
  }

  @override
  void select(Set<String> ids) {
    final current = _value;
    if (current == null) return;
    _set(current.copyWith(selectedStrokeIds: Set.unmodifiable(ids)));
  }

  @override
  void clearSelection() {
    final current = _value;
    if (current == null || current.selectedStrokeIds.isEmpty) return;
    _set(current.copyWith(selectedStrokeIds: const {}));
  }

  /// Commits a lasso transform as one step.
  void transformSelection({
    required Set<String> ids,
    required List<InkStroke> transformed,
  }) {
    if (ids.isEmpty) return;
    final current = _value;
    if (current == null) return;
    final page = current.page;
    mutate(
      (doc) => doc.replacePage(
        page.copyWith(
          strokes: [
            for (final s in page.strokes)
              if (!ids.contains(s.id)) s,
            ...transformed,
          ],
        ),
      ),
      label: 'Move selection',
    );
  }

  void deleteSelection() {
    final ids = _value?.selectedStrokeIds ?? const <String>{};
    if (ids.isEmpty) return;
    removeStrokes(ids);
    clearSelection();
  }

  // ---- blocks ------------------------------------------------------------

  void upsertBlock(NoteBlock block) {
    final current = _value;
    if (current == null) return;
    final exists = current.doc.blocks.any((b) => b.id == block.id);
    mutate(
      (doc) => exists ? doc.replaceBlock(block) : doc.addBlock(block),
      label: exists ? 'Edit ${block.kind.name}' : 'Add ${block.kind.name}',
    );
  }

  /// Preserves complete answer contents without implicitly creating a page.
  /// Appends [blocks] without expanding or adding pages.
  void insertBlocks(List<NoteBlock> blocks, {String label = 'Add answer'}) {
    if (blocks.isEmpty) return;
    mutate(
      (doc) => doc.copyWith(blocks: [...doc.blocks, ...blocks]),
      label: label,
    );
  }

  /// Adds a complete streamed answer as one undoable document change.
  void upsertBlocks(List<NoteBlock> blocks, {String label = 'Add answer'}) {
    if (blocks.isEmpty) return;
    mutate((doc) {
      final incoming = {for (final b in blocks) b.id: b};
      final existing = {for (final b in doc.blocks) b.id};
      return doc.copyWith(
        blocks: [
          for (final b in doc.blocks) incoming[b.id] ?? b,
          for (final b in incoming.values)
            if (!existing.contains(b.id)) b,
        ],
      );
    }, label: label);
  }

  void deleteBlock(String id) =>
      mutate((doc) => doc.removeBlock(id), label: 'Delete block');

  void deleteBlocks(Set<String> ids) => mutate(
    (doc) => doc.copyWith(
      blocks: [
        for (final b in doc.blocks)
          if (!ids.contains(b.id)) b,
      ],
    ),
    label: 'Delete blocks',
  );

  void setTitle(String title) => mutate(
    (doc) => doc.copyWith(title: title),
    label: 'Rename',
    coalesce: true,
  );

  void setTool(EditorTool tool) {
    final current = _value;
    if (current == null) return;
    _set(
      current.copyWith(
        tool: current.tool.copyWith(tool: tool),
        selectedStrokeIds: const {},
      ),
    );
  }

  void setColor(String color) {
    final current = _value;
    if (current == null) return;
    final tool = current.tool;
    _set(
      current.copyWith(
        tool: tool.tool == EditorTool.highlighter
            ? tool.copyWith(highlighterColor: color)
            : tool.copyWith(color: color),
      ),
    );
  }

  void setWidth(double width) {
    final current = _value;
    if (current == null) return;
    final tool = current.tool;
    _set(
      current.copyWith(
        tool: tool.tool == EditorTool.highlighter
            ? tool.copyWith(highlighterWidth: width)
            : tool.copyWith(width: width),
      ),
    );
  }

  void setPenOnly(bool value) {
    final current = _value;
    if (current == null) return;
    _set(current.copyWith(tool: current.tool.copyWith(penOnly: value)));
  }

  // ---- persistence -------------------------------------------------------

  void _scheduleSave() {
    _ensureLifecycle();
    _saveTimer?.cancel();
    _saveTimer = Timer(const Duration(milliseconds: 800), () {
      if (!_active) return;
      final value = _value;
      if (value != null && value.saveState == SaveState.dirty) {
        unawaited(_startSave());
      }
    });
  }

  Future<void> saveNow() async {
    _saveTimer?.cancel();
    if (_latest != null &&
        !_abandoned &&
        _latest!.saveState != SaveState.clean) {
      await _startSave();
    }
  }

  Future<void> _startSave() {
    final existing = _saveInFlight;
    if (existing != null) return existing;
    final completer = Completer<void>();
    _saveInFlight = completer.future;
    () async {
      try {
        while (!_abandoned) {
          final snapshot = _latest;
          if (snapshot == null) break;
          if (_active) _set(snapshot.copyWith(saveState: SaveState.saving));
          try {
            final saved = await snapshot.vault.write(
              snapshot.doc,
              previous: _lastSavedDoc,
            );
            _lastSavedDoc = saved;
            final current = _latest;
            if (current == null || _abandoned) break;
            if (identical(current.doc, snapshot.doc)) {
              if (_active) {
                _set(
                  current.copyWith(
                    doc: saved,
                    saveState: SaveState.clean,
                    clearError: true,
                  ),
                );
              }
              break;
            }
            // Edits made during I/O must be saved as a newer snapshot, never
            // replaced by pages returned from the older one.
          } on FileSystemException catch (e) {
            _fail(e.message);
            break;
          } on VaultException catch (e) {
            _fail(e.message);
            break;
          } on NoteFormatException catch (e) {
            _fail(e.message);
            break;
          } catch (e) {
            _fail('$e');
            break;
          }
        }
      } finally {
        _saveInFlight = null;
        completer.complete();
      }
    }();
    return completer.future;
  }

  void _fail(String message) {
    if (!_active) return;
    final current = _value;
    if (current == null) return;
    _set(current.copyWith(saveState: SaveState.failed, error: message));
  }

  /// "Save a copy" after an external edit.
  Future<String> saveCopy() async {
    final current = _value;
    if (current == null) throw StateError('Editor not loaded');
    final folder = await current.vault.allocateFolder(
      '${current.doc.title} copy',
    );
    final copy = current.doc.copyWith(relativePath: folder, id: Ids.next());
    await current.vault.write(copy);
    return folder;
  }
}

final editorProvider = AsyncNotifierProvider.family
    .autoDispose<EditorController, EditorState, String>(EditorController.new);
