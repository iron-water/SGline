import 'editor_tool.dart';

/// Resolves the tool for one stylus pointer sequence.
///
/// A barrel button is a modifier, not a persistent toolbar selection. The
/// original tool is remembered per pointer so a button release restores the
/// exact pen or highlighter that was active before the S Pen button was used.
class TemporaryEraserController {
  final Map<int, EditorTool> _originalTools = {};
  EditorTool? _armedTool;

  /// Arms eraser mode for the next stylus contact. This is used by the native
  /// S Pen button bridge because the button can be pressed while hovering.
  void armForNextContact(EditorTool selected) {
    _armedTool ??= selected;
  }

  EditorTool toolFor({
    required int pointer,
    required EditorTool selected,
    required bool barrelPressed,
    required bool stylus,
  }) {
    if (!stylus) return selected;
    if (barrelPressed || _armedTool != null) {
      _originalTools.putIfAbsent(pointer, () => _armedTool ?? selected);
      _armedTool = null;
      return EditorTool.eraser;
    }
    // Once the tip touches the page, keep eraser mode until that pointer goes
    // up. Releasing the S Pen button must not interrupt an erase stroke.
    return _originalTools[pointer] == null ? selected : EditorTool.eraser;
  }

  void clearArmed() => _armedTool = null;

  void clear(int pointer) => _originalTools.remove(pointer);

  void reset() {
    _originalTools.clear();
    _armedTool = null;
  }
}
