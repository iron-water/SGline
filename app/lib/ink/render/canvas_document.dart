import 'package:flutter/widgets.dart';

import '../../core/model/block.dart';
import '../../core/model/note.dart';
import '../../core/model/page.dart';
import '../../core/model/page_grid.dart';
import '../../core/model/stroke.dart';
import '../input/editor_tool.dart';

/// Read-only document snapshot consumed by [InkCanvas].
///
/// Sinking this contract into `ink/render` keeps the low-level ink subsystem
/// strictly below `features/editor` (MIT Axiomatic Design lower-triangular
/// boundary).
abstract interface class InkCanvasStateView {
  NoteDoc get doc;
  NotePage get page;
  int get activePage;
  int get pageNumber;
  ToolState get tool;
  Set<String> get selectedStrokeIds;
}

/// Command surface required by [InkCanvas] to mutate ink, selection and page
/// navigation without knowing about Riverpod or editor feature controllers.
abstract interface class InkCanvasController {
  InkCanvasStateView? get current;
  PageGrid get pageGrid;
  GridPosition? pagePosition(NotePage page);
  int? pageAt(int x, int y);
  void selectPage(int index);
  bool navigatePage(int dx, int dy, {bool create = true});

  /// Clips [stroke] to the finite A4 page bounds, appends it as one undo step,
  /// and returns the persisted (possibly clipped) stroke.
  InkStroke addStroke(InkStroke stroke);

  /// Replaces the active page's strokes only if every modified stroke stays
  /// inside the finite A4 bounds. Returns true when the move was accepted.
  bool replaceStrokesInBounds(List<InkStroke> strokes, String label);

  void removeStrokes(Set<String> ids, {List<InkStroke> add = const []});
  void select(Set<String> ids);
  void clearSelection();
}

/// Builds a feature-owned widget for a [NoteBlock] placed on the canvas.
typedef InkBlockBuilder =
    Widget Function(
      BuildContext context,
      NoteBlock block,
      bool isDark,
      String storageId,
    );
