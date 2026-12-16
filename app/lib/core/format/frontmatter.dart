import 'package:yaml/yaml.dart';

/// Splits a Markdown document into YAML frontmatter and body without losing
/// any bytes of either part.
class FrontmatterDoc {
  const FrontmatterDoc(this.rawYaml, this.body, {this.hadFrontmatter = true});

  /// The YAML text between the `---` fences (empty when absent).
  final String rawYaml;

  /// Everything after the closing fence, byte-identical.
  final String body;

  final bool hadFrontmatter;

  Map<String, Object?> get map {
    if (rawYaml.trim().isEmpty) return {};
    final loaded = loadYaml(rawYaml);
    if (loaded is YamlMap) return _deepMap(loaded);
    if (loaded is Map) return _deepMap(loaded);
    return {};
  }

  static Map<String, Object?> _deepMap(Map<dynamic, dynamic> input) {
    final out = <String, Object?>{};
    input.forEach((key, value) {
      out['$key'] = _deepValue(value);
    });
    return out;
  }

  static Object? _deepValue(Object? value) {
    if (value is Map) return _deepMap(value);
    if (value is List) return [for (final v in value) _deepValue(v)];
    if (value is YamlMap) return _deepMap(value);
    if (value is YamlList) return [for (final v in value) _deepValue(v)];
    return value;
  }

  /// Parses `---\n...\n---\n<body>`. A document that merely starts with a
  /// horizontal rule is not treated as frontmatter.
  static FrontmatterDoc parse(String source) {
    final normalized = source.startsWith('﻿') ? source.substring(1) : source;
    if (!normalized.startsWith('---')) {
      return FrontmatterDoc('', normalized, hadFrontmatter: false);
    }
    // The opening fence must own its line.
    final firstLineEnd = normalized.indexOf('\n');
    if (firstLineEnd < 0) {
      return FrontmatterDoc('', normalized, hadFrontmatter: false);
    }
    if (normalized.substring(0, firstLineEnd).trim() != '---') {
      return FrontmatterDoc('', normalized, hadFrontmatter: false);
    }
    var cursor = firstLineEnd + 1;
    while (cursor <= normalized.length) {
      final lineEnd = normalized.indexOf('\n', cursor);
      final end = lineEnd < 0 ? normalized.length : lineEnd;
      final line = normalized.substring(cursor, end);
      if (line.trimRight() == '---' || line.trimRight() == '...') {
        final yaml = normalized.substring(firstLineEnd + 1, cursor);
        final next = lineEnd < 0 ? normalized.length : lineEnd + 1;
        return FrontmatterDoc(yaml, normalized.substring(next));
      }
      if (lineEnd < 0) break;
      cursor = lineEnd + 1;
    }
    return FrontmatterDoc('', normalized, hadFrontmatter: false);
  }
}

/// Minimal, deterministic YAML emitter for our frontmatter.
///
/// We do not round-trip arbitrary YAML text: keys we do not understand are kept
/// as parsed values and re-emitted, which is stable for strings, numbers, bools,
/// lists and maps (the shapes frontmatter uses in practice).
class YamlWriter {
  static String write(Map<String, Object?> map) {
    final out = StringBuffer();
    _writeMap(out, map, 0);
    return out.toString();
  }

  static void _writeMap(
    StringBuffer out,
    Map<String, Object?> map,
    int indent,
  ) {
    final pad = '  ' * indent;
    for (final entry in map.entries) {
      final value = entry.value;
      if (value == null) continue;
      if (value is Map) {
        out.writeln('$pad${_key(entry.key)}:');
        _writeMap(out, value.cast<String, Object?>(), indent + 1);
      } else if (value is List) {
        if (value.isEmpty) {
          out.writeln('$pad${_key(entry.key)}: []');
          continue;
        }
        out.writeln('$pad${_key(entry.key)}:');
        for (final item in value) {
          if (item is Map) {
            out.writeln('$pad  -');
            _writeMap(out, item.cast<String, Object?>(), indent + 2);
          } else {
            out.writeln('$pad  - ${_scalar(item)}');
          }
        }
      } else {
        out.writeln('$pad${_key(entry.key)}: ${_scalar(value)}');
      }
    }
  }

  static String _key(String key) {
    final safe = RegExp(r'^[A-Za-z_][A-Za-z0-9_-]*$').hasMatch(key);
    return safe ? key : _quote(key);
  }

  static String _scalar(Object? value) {
    if (value == null) return 'null';
    if (value is num || value is bool) return '$value';
    if (value is DateTime) return value.toIso8601String();
    return _quote('$value');
  }

  static String _quote(String s) {
    final needsQuote =
        s.isEmpty ||
        s != s.trim() ||
        RegExp(r'''[:#\[\]{},&*!|>'"%@`\\]''').hasMatch(s) ||
        s.toLowerCase() == 'null' ||
        s.toLowerCase() == 'true' ||
        s.toLowerCase() == 'false' ||
        num.tryParse(s) != null ||
        s.contains('\n');
    if (!needsQuote) return s;
    final escaped = s
        .replaceAll('\\', r'\\')
        .replaceAll('"', r'\"')
        .replaceAll('\n', r'\n')
        .replaceAll('\r', r'\r')
        .replaceAll('\t', r'\t');
    return '"$escaped"';
  }
}
