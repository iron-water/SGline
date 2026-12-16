import 'package:flutter/material.dart';
import 'package:flutter_math_fork/flutter_math.dart';

import '../../core/ai/transcript.dart';
import '../../ui/components/ink_icons.dart';
import 'note_markdown.dart';

/// Renders LaTeX, degrading gracefully to a calm card with the source when the
/// expression cannot be parsed (never a red error dump in the note).
class MathRender extends StatefulWidget {
  const MathRender({
    super.key,
    required this.latex,
    this.display = true,
    this.fontSize = 20,
    this.color,
    this.scrollable = true,
  });

  final String latex;
  final bool display;
  final double fontSize;
  final Color? color;
  final bool scrollable;

  @override
  State<MathRender> createState() => _MathRenderState();
}

class _MathRenderState extends State<MathRender> {
  String? _source;
  bool? _display;
  double? _fontSize;
  Color? _color;
  Widget? _math;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final source = widget.latex.trim();
    if (source.isEmpty) {
      return Text(
        '—',
        style: TextStyle(
          color: scheme.onSurfaceVariant,
          fontSize: widget.fontSize,
        ),
      );
    }
    final color = widget.color ?? scheme.onSurface;
    if (_math == null ||
        _source != source ||
        _display != widget.display ||
        _fontSize != widget.fontSize ||
        _color != color) {
      _source = source;
      _display = widget.display;
      _fontSize = widget.fontSize;
      _color = color;
      // Math.tex parses eagerly. Retaining the widget prevents each canvas
      // pan/stroke rebuild from reparsing and rebuilding unchanged formulae.
      _math = Math.tex(
        source,
        mathStyle: widget.display ? MathStyle.display : MathStyle.text,
        textStyle: TextStyle(fontSize: widget.fontSize, color: color),
        onErrorFallback: (error) => _CannotRender(message: error.message),
      );
    }
    if (!widget.display || !widget.scrollable) {
      // Inline formulae may be wider than the surrounding line. Scale only
      // oversized inline content instead of overflowing the paragraph.
      return FittedBox(fit: BoxFit.scaleDown, child: _math!);
    }
    // Preserve the size and full content of long display equations; users
    // can scroll horizontally rather than losing the right-hand side.
    return SingleChildScrollView(
      scrollDirection: Axis.horizontal,
      child: _math!,
    );
  }
}

class _CannotRender extends StatelessWidget {
  const _CannotRender({required this.message});

  final String message;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
      decoration: BoxDecoration(
        color: scheme.errorContainer.withValues(alpha: 0.35),
        borderRadius: BorderRadius.circular(8),
        border: Border.all(color: scheme.error.withValues(alpha: 0.35)),
      ),
      child: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          Icon(InkIcons.warning, size: 15, color: scheme.error),
          const SizedBox(width: 8),
          Flexible(
            child: Text(
              message,
              maxLines: 2,
              overflow: TextOverflow.ellipsis,
              style: TextStyle(fontSize: 12, color: scheme.error),
            ),
          ),
        ],
      ),
    );
  }
}

/// Read-only card for a display formula inside the note flow.
class MathBlockCard extends StatelessWidget {
  const MathBlockCard({
    super.key,
    required this.latex,
    required this.onEdit,
    this.fontSize = 20,
  });

  final String latex;
  final VoidCallback onEdit;
  final double fontSize;

  @override
  Widget build(BuildContext context) {
    return Material(
      color: Colors.transparent,
      child: InkWell(
        borderRadius: BorderRadius.circular(8),
        onTap: onEdit,
        child: Padding(
          padding: const EdgeInsets.symmetric(horizontal: 4, vertical: 6),
          child: Align(
            alignment: Alignment.centerLeft,
            child: MathRender(latex: latex, display: true, fontSize: fontSize),
          ),
        ),
      ),
    );
  }
}

/// Note text: Markdown with inline and display LaTeX. See [NoteMarkdown].
class RichNoteText extends StatelessWidget {
  const RichNoteText({
    super.key,
    required this.markdown,
    this.style,
    this.fontSize = 16,
    this.onEditMath,
    this.streaming = false,
  });

  final String markdown;
  final TextStyle? style;
  final double fontSize;
  final void Function(String latex)? onEditMath;

  /// The text is still arriving: show an unclosed `$` as source.
  final bool streaming;

  @override
  Widget build(BuildContext context) => NoteMarkdown(
    source: markdown,
    style: style,
    fontSize: fontSize,
    onEditMath: onEditMath,
    streaming: streaming,
  );
}

/// Advisory validation shown under the formula editor.
class LatexIssues extends StatelessWidget {
  const LatexIssues({super.key, required this.issues});

  final List<String> issues;

  @override
  Widget build(BuildContext context) {
    if (issues.isEmpty) return const SizedBox.shrink();
    final scheme = Theme.of(context).colorScheme;
    return Padding(
      padding: const EdgeInsets.only(top: 8),
      child: Row(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Icon(InkIcons.warning, size: 15, color: scheme.tertiary),
          const SizedBox(width: 8),
          Expanded(
            child: Text(
              issues.take(2).join(' · '),
              style: TextStyle(fontSize: 12, color: scheme.onSurfaceVariant),
            ),
          ),
        ],
      ),
    );
  }
}

List<String> validateLatex(String source) => LatexSanity.problems(source);
