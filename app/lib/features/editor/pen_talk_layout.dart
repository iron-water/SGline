import 'dart:math' as math;
import 'dart:ui' show Rect;

import '../../core/ai/answer_blocks.dart';
import '../../core/ai/pen_talk_interaction.dart';
import '../../core/ai/pen_talk.dart';
import '../../core/ai/transcript.dart';
import '../../core/compute/answer_ui.dart';
import '../../core/model/block.dart';
import '../../core/model/ids.dart';
import '../../core/model/page.dart';

/// Where a streamed answer should be written and how tall it will be.
class PenTalkPlacement {
  const PenTalkPlacement({
    required this.blocks,
    required this.bounds,
    this.overflowsPage = false,
  });

  final List<NoteBlock> blocks;

  /// `[left, top, right, bottom]` in page points.
  final List<double> bounds;

  /// True when the placed blocks extend past the finite sheet's bottom edge
  /// (`bounds[3] > page.height`). Callers never grow the A4 page automatically;
  /// overflow remains readable via the full-page answer reader.
  final bool overflowsPage;

  Rect get rect => Rect.fromLTRB(bounds[0], bounds[1], bounds[2], bounds[3]);

  bool get isEmpty => blocks.isEmpty;
}

/// Places pen-talk answers below their question and keeps them clear of
/// existing blocks. Height is estimated from the text because the canvas sizes
/// block cards to their content; answers never expand a finite A4 page.
abstract final class PenTalkLayout {
  static const double margin = 48;
  static const double gap = 24;
  static const double blockGap = 10;
  static const double minTop = 24;

  /// First free y below [anchor] that does not start under an existing block
  /// or a stroke. [probeHeight] is the first card's estimated height.
  static double answerTop(
    NotePage page,
    Rect anchor,
    Iterable<NoteBlock> existing, {
    Iterable<Rect> ink = const [],
    double probeHeight = 120,
  }) {
    var top = math.max(minTop, anchor.bottom + gap);
    var moved = true;
    var guard = 0;
    while (moved && guard++ < 32) {
      moved = false;
      for (final block in existing) {
        final rect = block.rect;
        // Blocks that live outside the answer column cannot collide.
        if (rect.right <= margin || rect.x >= page.width - margin) continue;
        // Only a block that starts around (or above) the answer and reaches
        // into it pushes the answer down. The 120 pt band covers a typical
        // first paragraph; later chunks get their own collision check.
        if (rect.bottom > top - 8 && rect.y < top + 120) {
          top = rect.bottom + 12;
          moved = true;
        }
      }
      for (final rect in ink) {
        if (rect.right <= margin || rect.left >= page.width - margin) continue;
        if (rect.bottom > top + 1 && rect.top < top + probeHeight) {
          top = rect.bottom + 12;
          moved = true;
        }
      }
    }
    return top;
  }

  static PenTalkPlacement place({
    required NotePage page,
    required int pageNumber,
    required Rect anchor,
    required Iterable<NoteBlock> existing,
    required List<TranscriptChunk> chunks,
    required int turn,
    required PenTalkMode mode,
    required String model,
    bool stopped = false,
    bool interrupted = false,
    Iterable<Rect> ink = const [],
    PenTalkInteraction? interaction,
  }) {
    final width = page.width - margin * 2;
    final top = answerTop(
      page,
      anchor,
      existing,
      ink: ink,
      probeHeight: chunks.isEmpty
          ? 96
          : estimateHeight(chunks.first, width) + 22,
    );
    var y = top;
    var first = true;
    final blocks = <NoteBlock>[];
    final occupied = [...existing];
    for (final chunk in chunks) {
      if (chunk.isEmpty) continue;
      // The first card carries the "笔谈 · turn N" header above its body.
      final height = estimateHeight(chunk, width) + (first ? 22 : 0);
      final rect = _avoidObstacles(
        Rect.fromLTWH(margin, y, width, height),
        occupied,
        ink,
        page.width,
      );
      final blockRect = BlockRect(rect.left, rect.top, rect.width, rect.height);
      final extra = <String, Object?>{
        'role': PenTalkHistory.roleAssistant,
        'source': PenTalkHistory.source,
        'turn': turn,
        'mode': mode.name,
        // `model` is already a MathBlock field; use a distinct extra key so
        // text blocks keep the model name too.
        'aiModel': model,
        if (first) 'turnStart': true,
        if (stopped) 'stopped': true,
        if (interrupted) 'interrupted': true,
      };
      if (chunk.kind == TranscriptChunkKind.math) {
        blocks.add(
          MathBlock(
            id: Ids.next(),
            page: pageNumber,
            rect: blockRect,
            latex: chunk.content,
            model: model,
            extra: extra,
          ),
        );
      } else {
        blocks.add(
          TextBlock(
            id: Ids.next(),
            page: pageNumber,
            rect: blockRect,
            markdown: escapeHtmlCommentsOutsideFences(chunk.content),
            fontSize: 16,
            extra: extra,
          ),
        );
      }
      occupied.add(blocks.last);
      y = rect.bottom + blockGap;
      first = false;
    }
    if (interaction != null && blocks.isNotEmpty) {
      final prompt = TranscriptChunk(
        TranscriptChunkKind.text,
        interaction.question,
      );
      final height =
          estimateHeight(prompt, width) +
          160 +
          interaction.choices.fold<double>(
            0,
            (height, choice) =>
                height +
                math.max(
                  50,
                  estimateHeight(
                        TranscriptChunk.text(choice),
                        math.max(80, width - 72),
                      ) +
                      24,
                ),
          ) +
          estimateHeight(TranscriptChunk.text(interaction.explanation), width);
      final rect = _avoidObstacles(
        Rect.fromLTWH(margin, y, width, height),
        occupied,
        ink,
        page.width,
      );
      blocks.add(
        TextBlock(
          id: Ids.next(),
          page: pageNumber,
          rect: BlockRect(rect.left, rect.top, rect.width, rect.height),
          markdown:
              '${interaction.question}\n\n${interaction.choices.map((choice) => '- $choice').join('\n')}',
          extra: {
            'role': PenTalkHistory.roleAssistant,
            'source': PenTalkHistory.source,
            'turn': turn,
            'mode': mode.name,
            'aiModel': model,
            'interaction': interaction.toJson(),
          },
        ),
      );
    }
    final bottom = blocks.isEmpty ? top : blocks.last.rect.bottom;
    return PenTalkPlacement(
      blocks: blocks,
      bounds: [margin, top, page.width - margin, bottom],
      overflowsPage: blocks.isNotEmpty && bottom > page.height,
    );
  }

  static final _fenceOpen = RegExp(r'^ {0,3}(`{3,}|~{3,})');

  /// Escapes raw HTML comments outside fenced code blocks so prose never
  /// mimics `NoteCodec`'s `<!-- wt:... -->` anchors while preserving valid JS
  /// (e.g. `while (n --> 0)` or `'a --> b'`) inside `sgline-compute` fences.
  static String escapeHtmlCommentsOutsideFences(String text) {
    if (!text.contains('<!--') && !text.contains('-->')) return text;
    final lines = text.split('\n');
    final out = <String>[];
    String? fenceChar;
    var fenceLen = 0;
    for (final line in lines) {
      if (fenceChar != null) {
        final trimmed = line.trimLeft();
        final indent = line.length - trimmed.length;
        if (indent <= 3 &&
            trimmed.startsWith(fenceChar * fenceLen) &&
            trimmed.replaceAll(fenceChar, '').trim().isEmpty) {
          fenceChar = null;
          fenceLen = 0;
        }
        out.add(line);
        continue;
      }
      final match = _fenceOpen.firstMatch(line);
      if (match != null) {
        final marker = match.group(1)!;
        fenceChar = marker[0];
        fenceLen = marker.length;
        out.add(line);
        continue;
      }
      out.add(line.replaceAll('<!--', '&lt;!--').replaceAll('-->', '--&gt;'));
    }
    return out.join('\n');
  }

  /// Moves [candidate] down until it clears both blocks and strokes in the
  /// answer column. Something above the candidate's top is irrelevant; an
  /// obstacle below it pushes the whole chunk underneath.
  static Rect _avoidObstacles(
    Rect candidate,
    Iterable<NoteBlock> existing,
    Iterable<Rect> ink,
    double pageWidth,
  ) {
    var rect = candidate;
    var moved = true;
    var guard = 0;
    while (moved && guard++ < 32) {
      moved = false;
      for (final block in existing) {
        final b = block.rect;
        if (b.right <= margin || b.x >= pageWidth - margin) continue;
        if (rect.top < b.bottom - 1 && rect.bottom > b.y + 1) {
          rect = _pushBelow(rect, b.bottom);
          moved = true;
        }
      }
      for (final r in ink) {
        if (r.right <= margin || r.left >= pageWidth - margin) continue;
        if (rect.overlaps(r)) {
          rect = _pushBelow(rect, r.bottom);
          moved = true;
        }
      }
    }
    return rect;
  }

  static Rect _pushBelow(Rect rect, double bottom) => Rect.fromLTRB(
    rect.left,
    bottom + 12,
    rect.right,
    bottom + 12 + rect.height,
  );

  /// Rough card height at [width]. Text wraps at about 9 points per character;
  /// display math gets a fixed row height. Never zero, never unbounded.
  static double estimateHeight(TranscriptChunk chunk, double width) {
    if (chunk.kind == TranscriptChunkKind.math) {
      // A `\begin{aligned}` derivation can be several lines tall. Counting
      // row breaks is much safer than a fixed card height: an underestimated
      // formula lets the next paragraph (and the next turn) cover it.
      final rows = RegExp(r'\\\\').allMatches(chunk.content).length + 1;
      return (72 + rows * 34).clamp(84.0, 900.0).toDouble();
    }
    if (chunk.content.contains('```')) {
      // Code and components are much taller than their source lines: a
      // two-line plot spec draws a 250-point graph.
      var height = 0.0;
      for (final block in AnswerBlockParser.parse(chunk.content)) {
        height += switch (block.kind) {
          AnswerBlockKind.code when block.isCompute || block.isUi =>
            estimateComponentHeight(block.lang, block.content, width) + 8,
          AnswerBlockKind.code =>
            28.0 + 20 * ('\n'.allMatches(block.content).length + 1),
          AnswerBlockKind.math => estimateHeight(
            TranscriptChunk.math(block.content),
            width,
          ),
          AnswerBlockKind.prose => estimateHeight(
            TranscriptChunk.text(block.content),
            width,
          ),
        };
      }
      return height.clamp(44.0, 2400.0).toDouble();
    }
    final charsPerLine = math.max(16, (width / 8.6).floor());
    var lines = 0;
    for (final line in chunk.content.split('\n')) {
      lines += math.max(1, (_visualUnits(line) / charsPerLine).ceil());
    }
    return (24 + lines * 24).clamp(44.0, 1600.0).toDouble();
  }

  /// Latin characters count as one unit, CJK and other wide code points as
  /// two. Without this a Chinese paragraph estimates half its real height and
  /// the next answer can be placed on top of it.
  static int _visualUnits(String line) {
    var units = 0;
    for (final rune in line.runes) {
      units += rune >= 0x2E80 ? 2 : 1;
    }
    return units;
  }
}
