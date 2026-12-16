import 'package:flutter/material.dart';

import '../../core/ai/answer_blocks.dart';
import 'answer_components.dart';
import 'compute_scope.dart';
import 'math_block_view.dart';
import 'note_markdown.dart';

/// Renders a streaming answer block by block.
///
/// [AnswerBlockParser] returns closed blocks as the same objects on every
/// update, so their widgets are built once and retained; only the open tail
/// is parsed and rebuilt. An unfinished formula or code fence is shown as
/// muted source, never as a broken render that flashes into place.
class StreamingAnswerBody extends StatefulWidget {
  const StreamingAnswerBody({super.key, required this.text, this.done = false});
  final String text;

  /// The stream has ended: render every block as final.
  final bool done;

  @override
  State<StreamingAnswerBody> createState() => _StreamingAnswerBodyState();
}

class _StreamingAnswerBodyState extends State<StreamingAnswerBody> {
  final _parser = AnswerBlockParser();
  final Map<AnswerBlock, Widget> _cache = Map.identity();

  /// Variables and calculations of this answer. A compute block runs as soon
  /// as its fence closes, while the rest of the answer keeps streaming.
  final _scope = ComputeScope();

  @override
  void dispose() {
    _scope.dispose();
    super.dispose();
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    _cache.clear();
  }

  @override
  Widget build(BuildContext context) {
    final blocks = _parser.update(widget.text, done: widget.done);
    _scope.sync(blocks);
    final live = Set<AnswerBlock>.identity()..addAll(blocks);
    _cache.removeWhere((block, _) => !live.contains(block));
    final children = <Widget>[];
    for (final block in blocks) {
      Widget build() => Padding(
        padding: const EdgeInsets.only(bottom: 6),
        child: RepaintBoundary(child: _block(context, block)),
      );
      children.add(block.closed ? _cache.putIfAbsent(block, build) : build());
    }
    return AnswerHost(
      scope: _scope,
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: children,
      ),
    );
  }

  Widget _block(BuildContext context, AnswerBlock block) {
    final muted = Theme.of(context).colorScheme.onSurfaceVariant;
    switch (block.kind) {
      case AnswerBlockKind.prose:
        return RichNoteText(
          markdown: block.content,
          fontSize: 15,
          streaming: !block.closed,
        );
      case AnswerBlockKind.math:
        if (block.closed) return MathRender(latex: block.content, fontSize: 18);
        return Text(
          '\$\$ ${block.content}',
          style: NoteCodeBlock.mono.copyWith(
            fontSize: 14,
            color: muted.withValues(alpha: 0.7),
          ),
        );
      case AnswerBlockKind.code:
        // Half-written code is never shown or run: a placeholder until the
        // fence closes, then the live card.
        if (block.isCompute || block.isUi) {
          if (block.closed && block.lang != 'sgline-interaction') {
            return AnswerFence(lang: block.lang, content: block.content);
          }
          final what = block.isCompute ? '计算' : '交互组件';
          return NoteCodeBlock(
            code: '',
            label: block.closed ? what : '正在生成$what…',
            fontSize: 15,
            pending: !block.closed,
          );
        }
        return NoteCodeBlock(
          code: block.content,
          label: block.lang.isEmpty ? null : block.lang,
          fontSize: 15,
          pending: !block.closed,
        );
    }
  }
}
