/// Splits a streaming AI answer into blocks while it is still arriving.
///
/// A block is *closed* once nothing that arrives later can change it: a prose
/// paragraph after its blank line, display math after its closing `$$`, a code
/// fence after its closing fence line. Closed blocks are returned as the same
/// objects on every update, so renderers can cache them; only the open tail is
/// parsed again. Code fences are opaque: `$$` or blank lines inside them are
/// code, never math or paragraph breaks.
library;

enum AnswerBlockKind { prose, math, code }

class AnswerBlock {
  AnswerBlock._(this.kind, this.content, this.closed, {this.lang = ''});

  final AnswerBlockKind kind;

  /// Markdown for prose, LaTeX for math, the fence body for code.
  final String content;

  /// Info string of a code fence (first word, lower case), otherwise empty.
  final String lang;

  /// Later text cannot change this block.
  final bool closed;

  /// A data script for the calculation sandbox.
  bool get isCompute => kind == AnswerBlockKind.code && lang == 'sgline-compute';

  /// A declarative component (plot, slider, reveal, ...).
  bool get isUi =>
      kind == AnswerBlockKind.code &&
      (lang == 'sgline-ui' || lang == 'sgline-interaction');

  bool get isMermaid => kind == AnswerBlockKind.code && lang == 'mermaid';

  @override
  String toString() =>
      'AnswerBlock(${kind.name}${lang.isEmpty ? '' : ':$lang'}, '
      '${closed ? 'closed' : 'open'}, ${content.length} chars)';
}

class AnswerBlockParser {
  final _closed = <AnswerBlock>[];
  var _consumed = '';

  /// Number of characters already turned into closed blocks.
  int get consumedLength => _consumed.length;

  /// All blocks for [text]. With [done], every block is closed: the stream
  /// has ended, so an unterminated fence or `$$` is final as it stands.
  List<AnswerBlock> update(String text, {bool done = false}) {
    if (!text.startsWith(_consumed)) {
      // Not a continuation (retry, replacement): start over.
      _closed.clear();
      _consumed = '';
    }
    final tail = <AnswerBlock>[];
    var i = _consumed.length;
    var settled = true;
    while (true) {
      i = _skipBlankLines(text, i);
      if (i >= text.length) break;
      final (block, end) = _next(text, i, done);
      if (settled && block.closed) {
        _closed.add(block);
        _consumed = text.substring(0, end);
      } else {
        settled = false;
        tail.add(block);
      }
      i = end;
    }
    return [..._closed, ...tail];
  }

  /// One-shot parse of complete text.
  static List<AnswerBlock> parse(String text) =>
      AnswerBlockParser().update(text, done: true);

  static int _skipBlankLines(String text, int i) {
    while (i < text.length) {
      final end = _lineEnd(text, i);
      if (end >= text.length) {
        // A final line without newline: blank only if all whitespace.
        return text.substring(i).trim().isEmpty ? text.length : i;
      }
      if (text.substring(i, end).trim().isNotEmpty) return i;
      i = end + 1;
    }
    return i;
  }

  static int _lineEnd(String text, int i) {
    final n = text.indexOf('\n', i);
    return n < 0 ? text.length : n;
  }

  static final _fenceOpen = RegExp(r'^ {0,3}(`{3,}|~{3,})\s*([^\s`]*)');

  (AnswerBlock, int) _next(String text, int i, bool done) {
    final lineEnd = _lineEnd(text, i);
    final line = text.substring(i, lineEnd);
    final trimmed = line.trimLeft();

    final fence = _fenceOpen.firstMatch(line);
    if (fence != null) return _code(text, i, lineEnd, fence, done);
    if (trimmed.startsWith(r'$$')) {
      return _math(text, i + line.indexOf(r'$$'), r'$$', r'$$', done);
    }
    if (trimmed.startsWith(r'\[')) {
      return _math(text, i + line.indexOf(r'\['), r'\[', r'\]', done);
    }
    return _prose(text, i, done);
  }

  (AnswerBlock, int) _code(
    String text,
    int start,
    int lineEnd,
    RegExpMatch open,
    bool done,
  ) {
    final marker = open.group(1)!;
    final lang = open.group(2)!.toLowerCase();
    // The info string is still arriving while the opening line is incomplete.
    if (lineEnd >= text.length) {
      return (
        AnswerBlock._(AnswerBlockKind.code, '', done, lang: lang),
        text.length,
      );
    }
    final close = RegExp(
      '^ {0,3}${RegExp.escape(marker[0])}{${marker.length},}\\s*\$',
    );
    var i = lineEnd + 1;
    final body = StringBuffer();
    while (i < text.length) {
      final end = _lineEnd(text, i);
      final line = text.substring(i, end);
      // A closing fence counts only once its line is complete (or the stream
      // is done): "```" could still grow into "```js", an opening fence.
      if ((end < text.length || done) && close.hasMatch(line)) {
        return (
          AnswerBlock._(
            AnswerBlockKind.code,
            _dropFinalNewline(body.toString()),
            true,
            lang: lang,
          ),
          end < text.length ? end + 1 : end,
        );
      }
      body.write(line);
      if (end < text.length) body.write('\n');
      i = end < text.length ? end + 1 : end;
    }
    return (
      AnswerBlock._(
        AnswerBlockKind.code,
        _dropFinalNewline(body.toString()),
        done,
        lang: lang,
      ),
      text.length,
    );
  }

  (AnswerBlock, int) _math(
    String text,
    int start,
    String open,
    String close,
    bool done,
  ) {
    final from = start + open.length;
    final end = text.indexOf(close, from);
    if (end < 0) {
      return (
        AnswerBlock._(AnswerBlockKind.math, text.substring(from).trim(), done),
        text.length,
      );
    }
    var next = end + close.length;
    // Swallow the rest of the closing line only when it is blank.
    final lineEnd = _lineEnd(text, next);
    if (text.substring(next, lineEnd).trim().isEmpty && lineEnd < text.length) {
      next = lineEnd + 1;
    }
    return (
      AnswerBlock._(AnswerBlockKind.math, text.substring(from, end).trim(), true),
      next,
    );
  }

  (AnswerBlock, int) _prose(String text, int start, bool done) {
    var i = start;
    while (i < text.length) {
      final end = _lineEnd(text, i);
      if (end >= text.length) {
        // Incomplete last line: the paragraph is still open.
        return (_proseBlock(text.substring(start), done), text.length);
      }
      final next = end + 1;
      if (next < text.length || done) {
        final following = next < text.length ? _lineEnd(text, next) : next;
        final nextLine = text.substring(next, following);
        final complete = following < text.length || done;
        // A blank line, or the start of a fence / display math, ends the
        // paragraph. Judge only complete lines.
        if (complete &&
            next < text.length &&
            (nextLine.trim().isEmpty || _startsBlock(nextLine))) {
          return (_proseBlock(text.substring(start, end), true), next);
        }
      }
      i = next;
    }
    return (_proseBlock(text.substring(start), done), text.length);
  }

  static bool _startsBlock(String line) {
    final t = line.trimLeft();
    return _fenceOpen.hasMatch(line) || t.startsWith(r'$$') || t.startsWith(r'\[');
  }

  static AnswerBlock _proseBlock(String content, bool closed) =>
      AnswerBlock._(AnswerBlockKind.prose, content.trimRight(), closed);

  static String _dropFinalNewline(String s) =>
      s.endsWith('\n') ? s.substring(0, s.length - 1) : s;
}
