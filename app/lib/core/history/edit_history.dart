/// Undoable unit of work. Commands are applied by the controller that owns the
/// document; the history only stores them.
abstract class EditCommand {
  const EditCommand();

  /// Short user-facing label (`Add stroke`, `Erase 3 strokes`, `Edit formula`).
  String get label;

  /// When false the command is merged into the previous one within
  /// [EditHistoryGrouping.window] instead of pushing a new undo step.
  bool get coalescible => false;
}

/// Snapshot-based history over an immutable document type.
///
/// The editor works on immutable copies, so a command is recorded as the pair
/// (before, after). This keeps every editor action — ink, text, block moves,
/// page changes — in one undo stack with no per-command inverse logic.
class EditHistory<T> {
  EditHistory({this.capacity = 200});

  final int capacity;
  final List<_Entry<T>> _undo = [];
  final List<_Entry<T>> _redo = [];
  DateTime? _lastStamp;
  String? _lastLabel;

  bool get canUndo => _undo.isNotEmpty;
  bool get canRedo => _redo.isNotEmpty;

  String? get undoLabel => _undo.isEmpty ? null : _undo.last.label;
  String? get redoLabel => _redo.isEmpty ? null : _redo.last.label;

  int get undoCount => _undo.length;
  int get redoCount => _redo.length;

  /// Records a transition from [before] to [after].
  void push({
    required T before,
    required T after,
    required String label,
    bool coalesce = false,
    Duration window = const Duration(milliseconds: 400),
  }) {
    if (identical(before, after)) return;
    final now = DateTime.now();
    final mergeWithPrevious =
        coalesce &&
        _lastLabel == label &&
        _lastStamp != null &&
        now.difference(_lastStamp!) < window &&
        _undo.isNotEmpty;
    if (mergeWithPrevious) {
      // Keep the older `before`, take the newer `after`.
      _undo[_undo.length - 1] = _Entry(_undo.last.before, after, label);
    } else {
      _undo.add(_Entry(before, after, label));
      if (_undo.length > capacity) _undo.removeAt(0);
    }
    _redo.clear();
    _lastStamp = now;
    _lastLabel = label;
  }

  /// Marks a save point so callers can detect "no unsaved changes".
  bool get isDirty => _undo.isNotEmpty;

  T? undo(T current) {
    if (_undo.isEmpty) return null;
    final entry = _undo.removeLast();
    _redo.add(entry);
    _lastStamp = null;
    _lastLabel = null;
    return entry.before;
  }

  T? redo(T current) {
    if (_redo.isEmpty) return null;
    final entry = _redo.removeLast();
    _undo.add(entry);
    _lastStamp = null;
    _lastLabel = null;
    return entry.after;
  }

  void clear() {
    _undo.clear();
    _redo.clear();
    _lastStamp = null;
    _lastLabel = null;
  }
}

class _Entry<T> {
  const _Entry(this.before, this.after, this.label);

  final T before;
  final T after;
  final String label;
}
