import 'dart:math' as math;
import 'dart:ui' show Image, ImageByteFormat;

import 'package:flutter/services.dart';

import '../../core/ai/ai_config.dart';
import '../../core/model/page.dart';
import '../../ink/render/ink_painter.dart';
import '../../ink/render/transcribe_crop.dart';

/// Pen talk gets its own system prompt. Falling back to the OCR prompt made
/// the model transcribe the question instead of answering it.
Future<String> loadPenTalkPrompt(AiConfig config) async {
  final custom = config.systemPrompt.trim();
  if (custom.isNotEmpty) return custom;
  final base = await rootBundle.loadString('assets/prompts/pen_talk_v1.txt');
  return '$base\n\n$penTalkComponentGuide';
}

/// Teaches the model the interactive blocks the answer renderer understands
/// (see core/compute/answer_ui.dart). Everything is optional data.
const penTalkComponentGuide = r'''
Interactive blocks (optional, at most 3 per reply, only when they genuinely help understanding; the prose must stand alone without them):

A component is a fenced block ```sgline-ui containing one JSON object, then a closing ``` line. Types:
- plot: {"type":"plot","expr":"a*x^2","x":[-3,3],"controls":[{"type":"slider","var":"a","min":0.2,"max":3,"step":0.1,"value":1,"label":"a"}]}. "expr" is a formula in x (or a list of up to 4) using + - * / ^ ( ), numbers, slider variables and sin cos tan asin acos atan sinh cosh tanh exp ln log sqrt cbrt abs floor ceil round sign min max pow pi e. Optional "y":[min,max] and "title". Instead of "expr", "source" may name a compute block returning {"points":[[x,y],...]} or {"series":[{"label":"...","points":[[x,y],...]}]}.
- slider: {"type":"slider","var":"n","min":1,"max":12,"step":1,"value":6,"label":"n"}. Its variable is shared by every formula and compute block in the reply.
- reveal: {"type":"reveal","steps":[{"label":"Hint","body":"Markdown with $math$"},{"label":"Solution","body":"..."}]} for hints and step-by-step solutions the student opens one at a time.
- choice: {"type":"choice","question":"...","choices":["...","..."],"answer":0,"explanation":"..."} with 2-5 short choices and a zero-based answer.
- buttons: {"type":"buttons","items":[{"label":"Another example","ask":"Give one more worked example with n = 8"}]} with up to 4 suggested follow-up questions.
- result: {"type":"result","source":"subs","label":"Subgroup orders"} shows a computed number, text, key/value object or table (an array of rows; a first row of strings is the header).

A calculation is a fenced block ```sgline-compute containing a JavaScript function body, then a closing ``` line. The optional first line "// @id name" names it for "source" (otherwise a component uses the nearest calculation before it). Slider variables are its parameters. It must return JSON data and must not draw. It runs offline in a sandbox with no DOM, network, timers or Date, in under 200 ms and 16 MB. Use it only for what a formula cannot express (enumerating, iterating, simulating, checking); never invent results the calculation should produce.

Never put anything other than these JSON objects or JavaScript inside these fences, and do not describe the JSON in the prose.''';

/// What the model sees for one turn: the region to answer, plus an optional
/// whole-page thumbnail for earlier handwriting that the selection crop leaves
/// out.
class PenTalkImages {
  const PenTalkImages({
    required this.crop,
    required this.cropBounds,
    this.page,
  });

  final Uint8List crop;
  final Rect cropBounds;

  /// Whole-page context, only when a selection narrows the crop and there is
  /// earlier pen talk to continue from.
  final Uint8List? page;
}

Future<PenTalkImages?> renderPenTalkImages(
  NotePage page,
  Set<String> selectedIds, {
  required bool includePageContext,
}) async {
  final cropBounds = TranscribeCrop.forPage(page, selectedIds);
  if (cropBounds == null) return null;
  final wholePage = selectedIds.isEmpty;
  final cropScale = TranscribeCrop.scaleFor(cropBounds, wholePage: wholePage);
  final cropImage = await InkRasterizer.renderRegion(
    page,
    cropBounds,
    scale: cropScale,
    // A lasso question sends only the strokes the user selected, not every
    // neighbour that happens to fall inside the padded crop.
    onlyStrokeIds: selectedIds.isEmpty ? null : selectedIds,
  );
  final crop = await _png(cropImage);
  Uint8List? context;
  if (includePageContext && !wholePage) {
    // Keep the context thumbnail small even when the canvas spans several A4
    // sheets; it is only there to anchor earlier turns.
    final contextScale = math.min(
      0.75,
      1400 / math.max(page.width, page.height),
    );
    final pageImage = await InkRasterizer.renderPage(page, scale: contextScale);
    context = await _png(pageImage);
  }
  return PenTalkImages(crop: crop, cropBounds: cropBounds, page: context);
}

/// Where the answer should start: under the selected question (or under the
/// newest strokes for a live turn). Unrelated ink lower on the endless canvas
/// does not drag the answer away; [PenTalkLayout] moves it only when a chunk
/// would actually cover that ink.
Rect penTalkAnchor(NotePage page, Set<String> selectedIds) {
  if (selectedIds.isNotEmpty) {
    return InkRasterizer.regionFor(page, selectedIds);
  }
  final bounds = page.inkBounds;
  final bottom = bounds?[3] ?? 120.0;
  return Rect.fromLTRB(0, bottom, page.width, bottom);
}

/// Bounds of every non-empty stroke on the page, for placement avoidance.
List<Rect> penTalkInkRects(NotePage page) => [
  for (final stroke in page.strokes)
    if (!stroke.isEmpty)
      Rect.fromLTRB(
        stroke.bounds[0],
        stroke.bounds[1],
        stroke.bounds[2],
        stroke.bounds[3],
      ),
];

/// Ignores dots and single accidental taps so live mode does not spend a
/// request on noise. Two strokes, or one reasonably long mark, count as text.
bool penTalkHasEnoughInk(NotePage page, Set<String> ids) {
  var count = 0;
  var minX = double.infinity;
  var minY = double.infinity;
  var maxX = -double.infinity;
  var maxY = -double.infinity;
  for (final stroke in page.strokes) {
    if (!ids.contains(stroke.id) || stroke.isEmpty) continue;
    count++;
    final b = stroke.bounds;
    if (b[0] < minX) minX = b[0];
    if (b[1] < minY) minY = b[1];
    if (b[2] > maxX) maxX = b[2];
    if (b[3] > maxY) maxY = b[3];
  }
  if (count == 0) return false;
  if (count >= 2) return true;
  // One mark can be a question mark or a short "why?"; a dot is neither.
  return maxX - minX >= 16 || maxY - minY >= 16;
}

Future<Uint8List> _png(Image image) async {
  final data = await image.toByteData(format: ImageByteFormat.png);
  image.dispose();
  return data!.buffer.asUint8List();
}
