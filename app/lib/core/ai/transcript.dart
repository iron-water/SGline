/// Cleans a raw model reply into something safe to put in a note.
class TranscriptNormalizer {
  /// Removes code fences, leading prose and quoting that VLMs add despite the
  /// prompt. Idempotent.
  static String clean(String raw, {bool preserveProse = false}) {
    var text = raw.replaceAll('\r\n', '\n').trim();

    // Strip a single fenced block if the model wrapped everything. Not when
    // the text holds several fences (the first opens, the last closes
    // different blocks) or when the fence is content: code to run, a
    // component or a diagram.
    final wrapped = RegExp(
      r'^```([a-zA-Z0-9-]*)\s*\n([\s\S]*?)\n```\s*$',
    ).firstMatch(text);
    if (wrapped != null &&
        !wrapped.group(2)!.contains('```') &&
        !_contentFences.contains(wrapped.group(1)!.toLowerCase())) {
      text = wrapped.group(2)!.trim();
    }
    // Unwrap `\[ ... \]` used as the whole answer.
    final wholeBracket = RegExp(r'^\\\[\s*([\s\S]*?)\s*\\\]$').firstMatch(text);
    if (wholeBracket != null) text = '\$\$${wholeBracket.group(1)!.trim()}\$\$';
    // Providers often fall back to LaTeX's own delimiters. Normalise them so
    // the canvas can split display math and the inline renderer can find it.
    text = text.replaceAllMapped(
      RegExp(r'\\\[([\s\S]*?)\\\]'),
      (match) => '\$\$${match.group(1)!.trim()}\$\$',
    );
    text = text.replaceAllMapped(
      RegExp(r'\\\(([\s\S]*?)\\\)'),
      (match) => '\$${match.group(1)!.trim()}\$',
    );

    final lines = text.split('\n');
    final kept = <String>[];
    var started = false;
    for (final line in lines) {
      final trimmed = line.trim();
      if (!started) {
        if (trimmed.isEmpty) continue;
        if (!preserveProse && _looksLikePreamble(trimmed)) continue;
        started = true;
      }
      kept.add(line);
    }
    // Remove a trailing prose sign-off ("This is the transcription...").
    while (!preserveProse &&
        kept.isNotEmpty &&
        _looksLikeTrailer(kept.last.trim())) {
      kept.removeLast();
    }
    return kept.join('\n').trim();
  }

  static const _contentFences = {
    'sgline-compute',
    'sgline-ui',
    'sgline-interaction',
    'mermaid',
  };

  static bool _looksLikePreamble(String line) {
    final lower = line.toLowerCase();
    if (lower.startsWith('```')) return true;
    if (lower.startsWith('>')) return true;
    const prefixes = [
      'here is',
      "here's",
      'sure',
      'certainly',
      'the image shows',
      'the handwriting',
      'transcription:',
      'transcribed:',
      'of course',
    ];
    return prefixes.any(lower.startsWith);
  }

  static bool _looksLikeTrailer(String line) {
    if (line.isEmpty) return false;
    final lower = line.toLowerCase();
    const fragments = [
      'let me know',
      'hope this helps',
      'this is the transcription',
      'the transcription is',
      'if you need',
    ];
    return fragments.any(lower.contains);
  }

  /// Splits cleaned Markdown into insertable pieces. Display math (`$$…$$`) and
  /// aligned environments become [TranscriptChunk.math]; everything else is
  /// text (which may contain inline `$…$`).
  static List<TranscriptChunk> split(String cleaned) {
    final chunks = <TranscriptChunk>[];
    final buffer = StringBuffer();
    void flushText() {
      final text = buffer.toString().trim();
      if (text.isNotEmpty) chunks.add(TranscriptChunk.text(text));
      buffer.clear();
    }

    var i = 0;
    while (i < cleaned.length) {
      // A code fence is opaque: its `$$` is code, not display math.
      if ((i == 0 || cleaned[i - 1] == '\n') && cleaned.startsWith('```', i)) {
        final close = cleaned.indexOf('\n```', i + 3);
        final lineEnd = close < 0 ? -1 : cleaned.indexOf('\n', close + 4);
        final end = lineEnd < 0 ? cleaned.length : lineEnd;
        buffer.write(cleaned.substring(i, end));
        i = end;
        continue;
      }
      if (cleaned.startsWith(r'$$', i)) {
        final end = cleaned.indexOf(r'$$', i + 2);
        if (end < 0) {
          buffer.write(cleaned.substring(i));
          break;
        }
        flushText();
        final body = cleaned.substring(i + 2, end).trim();
        if (body.isNotEmpty) chunks.add(TranscriptChunk.math(body));
        i = end + 2;
        continue;
      }
      if (cleaned.startsWith(r'\[', i)) {
        final end = cleaned.indexOf(r'\]', i + 2);
        if (end > 0) {
          flushText();
          final body = cleaned.substring(i + 2, end).trim();
          if (body.isNotEmpty) chunks.add(TranscriptChunk.math(body));
          i = end + 2;
          continue;
        }
      }
      buffer.write(cleaned[i]);
      i++;
    }
    flushText();
    if (chunks.isEmpty && cleaned.trim().isNotEmpty) {
      chunks.add(TranscriptChunk.text(cleaned.trim()));
    }
    return chunks;
  }
}

enum TranscriptChunkKind { text, math }

class TranscriptChunk {
  const TranscriptChunk(this.kind, this.content);

  const TranscriptChunk.text(this.content) : kind = TranscriptChunkKind.text;
  const TranscriptChunk.math(this.content) : kind = TranscriptChunkKind.math;

  final TranscriptChunkKind kind;
  final String content;

  bool get isEmpty => content.trim().isEmpty;
}

/// Structural LaTeX checks. Advisory only: the editor and AI flow warn, they
/// never block the user from saving source they typed.
class LatexSanity {
  /// Returns human-readable problems; empty means balanced.
  static List<String> problems(String tex) {
    final issues = <String>[];
    final stripped = _stripComments(tex);
    var depth = 0;
    for (var i = 0; i < stripped.length; i++) {
      final c = stripped[i];
      if (c == r'\') {
        i++; // skip the escaped character
        continue;
      }
      if (c == '{') depth++;
      if (c == '}') {
        depth--;
        if (depth < 0) {
          issues.add('Unmatched closing brace `}`');
          depth = 0;
        }
      }
    }
    if (depth > 0) issues.add('$depth unclosed `{`');

    final lefts = RegExp(r'\\left(?![a-zA-Z])').allMatches(stripped).length;
    final rights = RegExp(r'\\right(?![a-zA-Z])').allMatches(stripped).length;
    if (lefts != rights) {
      issues.add('`\\left` and `\\right` do not pair up ($lefts vs $rights)');
    }

    final begins = RegExp(r'\\begin\{([^}]+)\}')
        .allMatches(stripped)
        .map((m) => m.group(1)!)
        .toList();
    final ends = RegExp(r'\\end\{([^}]+)\}')
        .allMatches(stripped)
        .map((m) => m.group(1)!)
        .toList();
    if (begins.length != ends.length) {
      issues.add('$begins environment(s) opened but ${ends.length} closed');
    } else {
      for (var i = 0; i < begins.length; i++) {
        if (begins[i] != ends[i]) {
          issues.add(
            'Environment `\\begin{${begins[i]}}` closed by `\\end{${ends[i]}}`',
          );
          break;
        }
      }
    }
    final dollars = _countUnescaped(stripped, '\$');
    if (dollars.isOdd) {
      issues.add('Odd number of dollar signs (inline math not closed)');
    }
    return issues;
  }

  static String _stripComments(String tex) => tex
      .split('\n')
      .map((line) => line.replaceAll(RegExp(r'(?<!\\)%.*$'), ''))
      .join('\n');

  static int _countUnescaped(String s, String char) {
    var count = 0;
    for (var i = 0; i < s.length; i++) {
      if (s[i] == char) {
        var backslashes = 0;
        for (var j = i - 1; j >= 0 && s[j] == r'\'; j--) {
          backslashes++;
        }
        if (backslashes.isEven) count++;
      }
    }
    return count;
  }
}
