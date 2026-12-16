import 'package:flutter/material.dart';
import 'package:markdown/markdown.dart' as md;

import '../../core/ai/answer_blocks.dart';
import 'answer_components.dart';
import 'compute_scope.dart';
import 'math_block_view.dart';

/// Markdown with LaTeX, as notes and AI answers use it.
///
/// GitHub-flavoured Markdown (headings, emphasis, lists, task lists, quotes,
/// tables, code, links) plus `$…$` / `\(…\)` inline and `$$…$$` display math.
/// Raw HTML is shown as text and links never navigate. Single newlines are
/// kept as line breaks, as Obsidian shows them. With [streaming], a trailing
/// unclosed `$` is drawn as muted source instead of flashing broken math.
class NoteMarkdown extends StatelessWidget {
  const NoteMarkdown({
    super.key,
    required this.source,
    this.style,
    this.fontSize = 16,
    this.onEditMath,
    this.streaming = false,
  });

  final String source;
  final TextStyle? style;
  final double fontSize;
  final void Function(String latex)? onEditMath;
  final bool streaming;

  /// Private-use marker for an unclosed `$` while streaming.
  static const _pending = '\uE000';

  @override
  Widget build(BuildContext context) {
    // Calculations and components need a scope; a note block on the paper
    // gets its answer's scope from above, anything else hosts its own.
    if (source.contains('```sgline-') && AnswerHost.maybeOf(context) == null) {
      return _SelfHosted(source: source, child: this);
    }
    final base = (style ?? DefaultTextStyle.of(context).style).copyWith(
      fontSize: fontSize,
    );
    var text = _normalize(source);
    if (streaming) text = _markPendingMath(text);
    final nodes = md.Document(
      extensionSet: md.ExtensionSet.gitHubFlavored,
      encodeHtml: false,
      inlineSyntaxes: [_DisplayMath(), _InlineMath(), _PendingMath()],
    ).parse(text);
    final blocks = _Builder(context, base, fontSize, onEditMath).blocks(nodes);
    if (blocks.isEmpty) return const SizedBox.shrink();
    if (blocks.length == 1) return blocks.single;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      mainAxisSize: MainAxisSize.min,
      children: [
        for (var i = 0; i < blocks.length; i++) ...[
          if (i > 0) SizedBox(height: fontSize * 0.5),
          blocks[i],
        ],
      ],
    );
  }

  /// Providers fall back to LaTeX's own delimiters; use dollars throughout.
  static String _normalize(String s) => s
      .replaceAllMapped(
        RegExp(r'\\\[([\s\S]*?)\\\]'),
        (m) => '\$\$${m.group(1)!.trim()}\$\$',
      )
      .replaceAllMapped(
        RegExp(r'\\\(([\s\S]*?)\\\)'),
        (m) => '\$${m.group(1)!.trim()}\$',
      );

  /// Replaces an unmatched final `$` (outside code spans) with a marker the
  /// [_PendingMath] syntax renders as muted source.
  static String _markPendingMath(String s) {
    final dollars = <int>[];
    var inCode = false;
    for (var i = 0; i < s.length; i++) {
      final c = s[i];
      if (c == '\\') {
        i++;
        continue;
      }
      if (c == '`') inCode = !inCode;
      if (c == r'$' && !inCode) {
        if (i + 1 < s.length && s[i + 1] == r'$') {
          dollars.add(i);
          i++;
        }
        dollars.add(i);
      }
    }
    if (dollars.length.isEven) return s;
    final last = dollars.last;
    return '${s.substring(0, last)}$_pending${s.substring(last + 1)}';
  }
}

class _InlineMath extends md.InlineSyntax {
  _InlineMath() : super(r'\$([^$\n]+?)\$', startCharacter: 0x24);
  @override
  bool onMatch(md.InlineParser parser, Match match) {
    parser.addNode(md.Element.text('math', match[1]!));
    return true;
  }
}

class _DisplayMath extends md.InlineSyntax {
  _DisplayMath() : super(r'\$\$([\s\S]+?)\$\$', startCharacter: 0x24);
  @override
  bool onMatch(md.InlineParser parser, Match match) {
    parser.addNode(md.Element.text('mathDisplay', match[1]!.trim()));
    return true;
  }
}

class _PendingMath extends md.InlineSyntax {
  _PendingMath() : super('${NoteMarkdown._pending}([\\s\\S]*)');
  @override
  bool onMatch(md.InlineParser parser, Match match) {
    parser.addNode(md.Element.text('pendingMath', match[1]!));
    return true;
  }
}

/// Markdown AST -> widgets. Inline runs become one [RichText]; math is a
/// [WidgetSpan] so flutter_math never has to break lines.
class _Builder {
  _Builder(this.context, this.base, this.fontSize, this.onEditMath)
    : scheme = Theme.of(context).colorScheme;

  final BuildContext context;
  final TextStyle base;
  final double fontSize;
  final void Function(String latex)? onEditMath;
  final ColorScheme scheme;

  static const _blockTags = {
    'p', 'h1', 'h2', 'h3', 'h4', 'h5', 'h6', 'ul', 'ol', 'li', //
    'blockquote', 'pre', 'hr', 'table',
  };

  static const _mono = NoteCodeBlock.mono;

  List<Widget> blocks(List<md.Node> nodes, {TextStyle? style}) {
    final s = style ?? base;
    final out = <Widget>[];
    var inline = <md.Node>[];
    void flush() {
      if (inline.isEmpty) return;
      final spans = this.inline(inline, s);
      inline = [];
      if (spans.isNotEmpty) out.add(_rich(spans, s));
    }

    for (final node in nodes) {
      if (node is md.Element && _blockTags.contains(node.tag)) {
        flush();
        out.add(block(node, s));
      } else {
        inline.add(node);
      }
    }
    flush();
    return out;
  }

  Widget _stack(List<Widget> children, {double gap = 0.35}) {
    if (children.length == 1) return children.single;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      mainAxisSize: MainAxisSize.min,
      children: [
        for (var i = 0; i < children.length; i++) ...[
          if (i > 0) SizedBox(height: fontSize * gap),
          children[i],
        ],
      ],
    );
  }

  Widget block(md.Element e, TextStyle s) {
    final children = e.children ?? const <md.Node>[];
    switch (e.tag) {
      case 'p':
        return _rich(inline(children, s), s);
      case 'h1' || 'h2' || 'h3' || 'h4' || 'h5' || 'h6':
        final scale = const {'h1': 1.5, 'h2': 1.3, 'h3': 1.15}[e.tag] ?? 1.0;
        final h = s.copyWith(
          fontSize: (s.fontSize ?? fontSize) * scale,
          fontWeight: FontWeight.w700,
          height: 1.25,
        );
        return _rich(inline(children, h), h);
      case 'ul' || 'ol':
        final ordered = e.tag == 'ol';
        var n = int.tryParse(e.attributes['start'] ?? '') ?? 1;
        final items = <Widget>[];
        for (final item in children.whereType<md.Element>()) {
          final marker = ordered ? '${n++}.' : '•';
          items.add(_listItem(marker, item, s));
        }
        return _stack(items, gap: 0.25);
      case 'li':
        return _stack(blocks(children, style: s));
      case 'blockquote':
        return Container(
          padding: EdgeInsets.only(left: fontSize * 0.7),
          decoration: BoxDecoration(
            border: Border(
              left: BorderSide(color: scheme.outlineVariant, width: 3),
            ),
          ),
          child: _stack(
            blocks(children, style: s.copyWith(color: scheme.onSurfaceVariant)),
          ),
        );
      case 'pre':
        final code = e.textContent.replaceAll(RegExp(r'\n$'), '');
        final inner = children.whereType<md.Element>().firstOrNull;
        final lang = (inner?.attributes['class'] ?? '').replaceFirst(
          'language-',
          '',
        );
        if (lang == 'sgline-compute' || lang == 'sgline-ui') {
          return AnswerFence(lang: lang, content: code, fontSize: fontSize);
        }
        return NoteCodeBlock(
          code: code,
          label: lang.isEmpty ? null : lang,
          fontSize: fontSize,
          style: s,
        );
      case 'hr':
        return Divider(height: fontSize, color: scheme.outlineVariant);
      case 'table':
        return _table(e, s);
    }
    return _rich(inline(children, s), s);
  }

  Widget _listItem(String marker, md.Element item, TextStyle s) {
    var children = item.children ?? const <md.Node>[];
    // GFM task list: a leading checkbox input.
    if (children.firstOrNull case md.Element(tag: 'input') && final box) {
      marker = box.attributes['checked'] != null ? '☑' : '☐';
      children = children.skip(1).toList();
    }
    return Row(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        SizedBox(
          width: fontSize * 1.6,
          child: Text(marker, style: s, textAlign: TextAlign.right),
        ),
        SizedBox(width: fontSize * 0.4),
        Expanded(child: _stack(blocks(children, style: s))),
      ],
    );
  }

  Widget _table(md.Element table, TextStyle s) {
    final rows = <md.Element>[];
    void collect(md.Element e) {
      for (final c in (e.children ?? const <md.Node>[]).whereType<md.Element>()) {
        if (c.tag == 'tr') {
          rows.add(c);
        } else {
          collect(c);
        }
      }
    }

    collect(table);
    if (rows.isEmpty) return const SizedBox.shrink();
    final columns = rows
        .map((r) => (r.children ?? const []).whereType<md.Element>().length)
        .reduce((a, b) => a > b ? a : b);
    TextAlign align(md.Element cell) =>
        switch (cell.attributes['align'] ?? cell.attributes['style']) {
          final String a when a.contains('center') => TextAlign.center,
          final String a when a.contains('right') => TextAlign.right,
          _ => TextAlign.left,
        };
    return Table(
      border: TableBorder.all(color: scheme.outlineVariant, width: 0.8),
      defaultVerticalAlignment: TableCellVerticalAlignment.middle,
      children: [
        for (final row in rows)
          TableRow(
            decoration: row.children?.firstOrNull is md.Element &&
                    (row.children!.first as md.Element).tag == 'th'
                ? BoxDecoration(color: scheme.surfaceContainerHighest)
                : null,
            children: [
              for (var c = 0; c < columns; c++)
                Padding(
                  padding: EdgeInsets.symmetric(
                    horizontal: fontSize * 0.4,
                    vertical: fontSize * 0.25,
                  ),
                  child: () {
                    final cells = (row.children ?? const [])
                        .whereType<md.Element>()
                        .toList();
                    if (c >= cells.length) return const SizedBox.shrink();
                    final cell = cells[c];
                    final cs = cell.tag == 'th'
                        ? s.copyWith(fontWeight: FontWeight.w700)
                        : s;
                    return _rich(
                      inline(cell.children ?? const [], cs),
                      cs,
                      align: align(cell),
                    );
                  }(),
                ),
            ],
          ),
      ],
    );
  }

  Widget _rich(List<InlineSpan> spans, TextStyle s, {TextAlign? align}) =>
      RichText(
        textAlign: align ?? TextAlign.start,
        text: TextSpan(style: s, children: spans),
      );

  List<InlineSpan> inline(List<md.Node> nodes, TextStyle s) {
    final out = <InlineSpan>[];
    for (final node in nodes) {
      if (node is md.Text) {
        out.add(TextSpan(text: node.text));
        continue;
      }
      if (node is! md.Element) continue;
      final children = node.children ?? const <md.Node>[];
      switch (node.tag) {
        case 'strong':
          out.add(_styled(children, s.copyWith(fontWeight: FontWeight.w700)));
        case 'em':
          out.add(_styled(children, s.copyWith(fontStyle: FontStyle.italic)));
        case 'del':
          out.add(
            _styled(
              children,
              s.copyWith(decoration: TextDecoration.lineThrough),
            ),
          );
        case 'code':
          out.add(
            TextSpan(
              text: node.textContent,
              style: s
                  .merge(_mono)
                  .copyWith(
                    fontSize: (s.fontSize ?? fontSize) * 0.9,
                    backgroundColor: scheme.surfaceContainerHighest,
                  ),
            ),
          );
        case 'a':
          out.add(
            _styled(
              children,
              s.copyWith(
                color: scheme.primary,
                decoration: TextDecoration.underline,
              ),
            ),
          );
        case 'br':
          out.add(const TextSpan(text: '\n'));
        case 'img':
          // Images are stored in assets/ in a later step; until then show
          // the description instead of fetching anything.
          final alt = node.attributes['alt'] ?? '';
          out.add(
            TextSpan(
              text: '[🖼 ${alt.isEmpty ? 'image' : alt}]',
              style: s.copyWith(color: scheme.onSurfaceVariant),
            ),
          );
        case 'math' || 'mathDisplay':
          final latex = node.textContent;
          final display = node.tag == 'mathDisplay';
          out.add(
            WidgetSpan(
              alignment: PlaceholderAlignment.middle,
              child: GestureDetector(
                onTap: onEditMath == null ? null : () => onEditMath!(latex),
                child: MathRender(
                  latex: latex,
                  display: display,
                  fontSize: (s.fontSize ?? fontSize) * (display ? 1.15 : 1.05),
                  color: s.color,
                ),
              ),
            ),
          );
        case 'pendingMath':
          out.add(
            TextSpan(
              text: '\$${node.textContent}',
              style: s.merge(_mono).copyWith(
                color: scheme.onSurfaceVariant.withValues(alpha: 0.7),
              ),
            ),
          );
        case 'input':
          out.add(
            TextSpan(text: node.attributes['checked'] != null ? '☑ ' : '☐ '),
          );
        default:
          out.addAll(inline(children, s));
      }
    }
    return out;
  }

  TextSpan _styled(List<md.Node> children, TextStyle s) =>
      TextSpan(style: s, children: inline(children, s));
}

/// A fenced code block. Wrapped, not scrolled: a horizontal scroller on the
/// paper would fight the pen. [pending] marks a block still arriving.
class NoteCodeBlock extends StatelessWidget {
  const NoteCodeBlock({
    super.key,
    required this.code,
    this.label,
    this.fontSize = 16,
    this.style,
    this.pending = false,
  });

  final String code;
  final String? label;
  final double fontSize;
  final TextStyle? style;
  final bool pending;

  static const mono = TextStyle(
    fontFamily: 'monospace',
    fontFamilyFallback: ['Roboto Mono', 'Consolas', 'Menlo'],
  );

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final s = (style ?? DefaultTextStyle.of(context).style).copyWith(
      fontSize: fontSize,
    );
    return Container(
      width: double.infinity,
      padding: EdgeInsets.all(fontSize * 0.5),
      decoration: BoxDecoration(
        color: scheme.surfaceContainerHighest.withValues(alpha: 0.6),
        borderRadius: BorderRadius.circular(6),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        mainAxisSize: MainAxisSize.min,
        children: [
          if (label != null)
            Text(
              label!,
              style: TextStyle(
                fontSize: fontSize * 0.7,
                color: scheme.onSurfaceVariant,
              ),
            ),
          if (code.isNotEmpty)
            Text(
              code,
              style: s
                  .merge(mono)
                  .copyWith(
                    fontSize: fontSize * 0.85,
                    height: 1.35,
                    color: pending
                        ? scheme.onSurfaceVariant.withValues(alpha: 0.7)
                        : null,
                  ),
            ),
        ],
      ),
    );
  }
}

/// Hosts a private compute scope for Markdown shown outside an answer (the
/// text editor preview, the reading sheet).
class _SelfHosted extends StatefulWidget {
  const _SelfHosted({required this.source, required this.child});
  final String source;
  final Widget child;

  @override
  State<_SelfHosted> createState() => _SelfHostedState();
}

class _SelfHostedState extends State<_SelfHosted> {
  final _scope = ComputeScope();

  @override
  void dispose() {
    _scope.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    _scope.sync(AnswerBlockParser.parse(widget.source));
    return AnswerHost(scope: _scope, child: widget.child);
  }
}
