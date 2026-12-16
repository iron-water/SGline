import 'dart:convert';

import '../model/block.dart';
import '../model/note.dart';
import '../model/page.dart';
import 'frontmatter.dart';

class NoteFormatException implements Exception {
  NoteFormatException(this.message, [this.path]);

  final String message;
  final String? path;

  @override
  String toString() =>
      'NoteFormatException${path == null ? '' : ' ($path)'}: $message';
}

/// Ink sidecars are resolved by the repository; the codec only records paths.
typedef InkSidecarLoader = String? Function(String vaultRelativePath);

/// Encodes a note to `note.md` text and back.
///
/// The body is a sequence of block anchors:
///
/// ```
/// <!-- wt:<id> <kind> {json} -->
/// <body text>
/// ```
///
/// Markdown outside anchors is preserved in [NoteDoc.looseMarkdown].
class NoteCodec {
  static const int formatVersion = 1;

  /// Marks the start of Markdown that lives outside block anchors, so it is
  /// never swallowed by the preceding block's body.
  static const String looseMarker = '<!-- wt:loose -->';

  static final RegExp _anchor = RegExp(
    r'^<!--\s*wt:([A-Za-z0-9_-]+)\s+(text|math|concept)\s+(\{.*\})\s*-->\s*$',
  );

  /// Frontmatter key that carries the format version.
  static const versionKey = 'sgline_note';

  static const _knownKeys = {
    versionKey,
    'id',
    'title',
    'created',
    'updated',
    'tags',
    'author',
    'cover',
    'pages',
  };

  static String encode(NoteDoc note) {
    final meta = <String, Object?>{
      versionKey: formatVersion,
      'id': note.id,
      'title': note.title,
      'created': note.created.toIso8601String(),
      'updated': note.updated.toIso8601String(),
      'tags': note.tags,
      if (note.author != null && note.author!.trim().isNotEmpty)
        'author': note.author!.trim(),
      if (note.coverAsset != null && note.coverAsset!.trim().isNotEmpty)
        'cover': note.coverAsset!.trim(),
      'pages': [
        for (final p in note.pages)
          {
            'id': p.id,
            'paper': p.paper.name,
            'w': p.width,
            'h': p.height,
            if (p.inkPath != null) 'ink': p.inkPath,
          },
      ],
      // Unknown keys last (including external `sgline` links) for stable diffs.
      for (final e in note.extra.entries)
        if (!_knownKeys.contains(e.key)) e.key: e.value,
    };

    final out = StringBuffer()
      ..writeln('---')
      ..write(YamlWriter.write(meta))
      ..writeln('---')
      ..writeln();

    final ordered = [...note.blocks]
      ..sort((a, b) {
        final byPage = a.page.compareTo(b.page);
        if (byPage != 0) return byPage;
        final byTop = a.rect.y.compareTo(b.rect.y);
        if (byTop != 0) return byTop;
        return a.rect.x.compareTo(b.rect.x);
      });

    for (final block in ordered) {
      out
        ..writeln('<!-- wt:${block.id} ${block.kind.name} ${_meta(block)} -->')
        ..writeln(_body(block).trim())
        ..writeln();
    }
    final loose = note.looseMarkdown.trim();
    if (loose.isNotEmpty) {
      out
        ..writeln(looseMarker)
        ..writeln(loose)
        ..writeln();
    }
    return out.toString();
  }

  static String _meta(NoteBlock block) {
    // Hand-rolled JSON keeps key order readable and numbers short.
    final buf = StringBuffer('{');
    var first = true;
    void put(String key, String value) {
      if (!first) buf.write(',');
      first = false;
      buf.write('"$key":$value');
    }

    put('page', '${block.page}');
    put(
      'rect',
      '[${block.rect.x},${block.rect.y},${block.rect.width},${block.rect.height}]',
    );
    switch (block) {
      case TextBlock(:final fontSize):
        if (fontSize != 17) put('size', '$fontSize');
      case MathBlock(
        :final display,
        :final fontSize,
        :final confidence,
        :final model,
      ):
        if (!display) put('display', 'false');
        if (fontSize != 20) put('size', '$fontSize');
        if (confidence != null) put('confidence', '$confidence');
        if (model != null) put('model', '"${_escape(model)}"');
      case ConceptBlock(:final conceptId, :final label):
        put('concept', '"${_escape(conceptId)}"');
        if (label.isNotEmpty) put('label', '"${_escape(label)}"');
    }
    for (final entry in block.extra.entries) {
      final v = entry.value;
      if (v is num || v is bool) {
        put(entry.key, '$v');
      } else if (v is String) {
        put(entry.key, '"${_escape(v)}"');
      } else if (v is List || v is Map) {
        // Structured keys (`concepts: ["gd06"]`, `study: {…}`) are written as
        // native JSON inside the anchor, so a reader that ignores them still
        // parses the anchor, and one that knows them gets the real structure.
        put(entry.key, jsonEncode(v));
      }
    }
    buf.write('}');
    return buf.toString();
  }

  /// Block bodies as they appear in `note.md`.
  ///
  /// Math is written with its Markdown delimiters (`$$…$$` for display, `$…$`
  /// for inline) so the file renders in any Markdown editor — Obsidian, Typora,
  /// GitHub — without the app. The anchor above the body still carries the page
  /// position, which is the only thing Markdown cannot express.
  static String _body(NoteBlock block) => switch (block) {
    TextBlock(:final markdown) => markdown,
    MathBlock(:final latex, :final display) =>
      display ? '\$\$\n${latex.trim()}\n\$\$' : '\$${latex.trim()}\$',
    ConceptBlock(:final conceptId) => conceptId,
  };

  /// Removes `$$…$$` / `$…$` wrappers a math block may carry, and tolerates
  /// files written before delimiters were added (bare LaTeX).
  static String _stripMathDelimiters(String body) {
    final text = body.trim();
    if (text.length >= 4 && text.startsWith(r'$$') && text.endsWith(r'$$')) {
      return text.substring(2, text.length - 2).trim();
    }
    if (text.length >= 2 && text.startsWith(r'$') && text.endsWith(r'$')) {
      return text.substring(1, text.length - 1).trim();
    }
    return text;
  }

  /// True only for `$…$` on a single line; `$$…$$` and bare LaTeX are display.
  static bool _isInlineMath(String body) {
    final text = body.trim();
    return text.startsWith(r'$') &&
        !text.startsWith(r'$$') &&
        text.endsWith(r'$') &&
        !text.contains('\n');
  }

  static String _escape(String s) => s
      .replaceAll('\\', r'\\')
      .replaceAll('"', r'\"')
      .replaceAll('\n', r'\n')
      .replaceAll('\r', '');

  /// Decodes note text. Ink sidecars are not read here: [NotePage.inkPath]
  /// records where they live and the repository attaches decoded strokes.
  static NoteDoc decode(String source, {String? path}) {
    final doc = FrontmatterDoc.parse(source);
    if (!doc.hadFrontmatter) {
      throw NoteFormatException('missing YAML frontmatter', path);
    }
    final meta = doc.map;
    final version = meta[versionKey];
    if (version is! int) {
      throw NoteFormatException(
        'not an SGline note (no "$versionKey" version field)',
        path,
      );
    }
    if (version > formatVersion) {
      throw NoteFormatException(
        'note was written by a newer app version (v$version > v$formatVersion)',
        path,
      );
    }
    final id = meta['id'];
    if (id is! String || id.isEmpty) {
      throw NoteFormatException('missing id', path);
    }

    final pages = <NotePage>[];
    final rawPages = meta['pages'];
    if (rawPages is List && rawPages.isNotEmpty) {
      for (var i = 0; i < rawPages.length; i++) {
        final p = rawPages[i];
        if (p is! Map) {
          throw NoteFormatException('pages[$i] is not a map', path);
        }
        final pageId = p['id'];
        if (pageId is! String) {
          throw NoteFormatException('pages[$i].id missing', path);
        }
        final width = (p['w'] as num?)?.toDouble() ?? a4Width;
        final height = (p['h'] as num?)?.toDouble() ?? a4Height;
        final inkPath = p['ink'] as String?;
        final paper = PaperKind.fromName(p['paper'] as String?);
        pages.add(
          NotePage(
            id: pageId,
            strokes: const [],
            paper: paper,
            width: width,
            height: height,
            inkPath: inkPath,
          ),
        );
      }
    }
    if (pages.isEmpty) {
      pages.add(NotePage(id: 'p1', strokes: const []));
    }

    final blocks = <NoteBlock>[];
    final loose = StringBuffer();
    final lines = doc.body.split('\n');
    var i = 0;
    List<String>? currentBody;
    _AnchorHeader? header;
    void flush() {
      if (header == null) return;
      final bodyText = (currentBody ?? const <String>[]).join('\n').trim();
      final block = _block(header!, bodyText, path);
      if (block != null) blocks.add(block);
      header = null;
      currentBody = null;
    }

    final fenceOpen = RegExp(r'^ {0,3}(`{3,}|~{3,})');
    String? openFenceChar;
    var openFenceLen = 0;
    while (i < lines.length) {
      final line = lines[i];
      if (header != null) {
        if (openFenceChar != null) {
          final trimmed = line.trimLeft();
          final indent = line.length - trimmed.length;
          if (indent <= 3 &&
              trimmed.startsWith(openFenceChar * openFenceLen) &&
              trimmed.replaceAll(openFenceChar, '').trim().isEmpty) {
            openFenceChar = null;
            openFenceLen = 0;
          }
          currentBody!.add(line);
          i++;
          continue;
        }
        final open = fenceOpen.firstMatch(line);
        if (open != null) {
          final marker = open.group(1)!;
          openFenceChar = marker[0];
          openFenceLen = marker.length;
          currentBody!.add(line);
          i++;
          continue;
        }
      }
      if (header != null && line.trim() == looseMarker) {
        flush();
        i++;
        continue;
      }
      final match = _anchor.firstMatch(line);
      if (match != null) {
        flush();
        header = _AnchorHeader(
          id: match.group(1)!,
          kind: match.group(2)!,
          meta: match.group(3)!,
        );
        currentBody = [];
        i++;
        continue;
      }
      if (header != null) {
        currentBody!.add(line);
      } else {
        loose.writeln(line);
      }
      i++;
    }
    flush();

    final rawTags = meta['tags'];
    final tags = <String>[
      if (rawTags is List)
        for (final t in rawTags)
          if (t is String) t,
    ];

    return NoteDoc(
      id: id,
      title: (meta['title'] as String?)?.trim().isNotEmpty == true
          ? meta['title'] as String
          : 'Untitled',
      pages: pages,
      blocks: blocks,
      tags: tags,
      author: meta['author'] is String ? meta['author'] as String : null,
      coverAsset: meta['cover'] is String ? meta['cover'] as String : null,
      created: _date(meta['created']),
      updated: _date(meta['updated']),
      extra: {
        for (final e in meta.entries)
          if (!_knownKeys.contains(e.key)) e.key: e.value,
      },
      looseMarkdown: loose.toString().trim(),
      relativePath: null,
    );
  }

  static DateTime _date(Object? value) {
    if (value is DateTime) return value;
    if (value is String) return DateTime.tryParse(value) ?? DateTime.now();
    return DateTime.now();
  }

  static NoteBlock? _block(_AnchorHeader h, String body, String? path) {
    final kind = BlockKind.fromName(h.kind);
    if (kind == null) return null;
    final meta = _parseMeta(h.meta, path);
    final page = (meta['page'] as num?)?.toInt() ?? 1;
    final rect =
        BlockRect.fromJson(meta['rect']) ??
        const BlockRect(48, 48, a4Width - 96, 120);
    final extra = {
      for (final e in meta.entries)
        if (!_knownMetaKeys.contains(e.key)) e.key: e.value,
    };
    return switch (kind) {
      BlockKind.text => TextBlock(
        id: h.id,
        page: page,
        rect: rect,
        markdown: body,
        fontSize: (meta['size'] as num?)?.toDouble() ?? 17,
        extra: extra,
      ),
      BlockKind.math => MathBlock(
        id: h.id,
        page: page,
        rect: rect,
        latex: _stripMathDelimiters(body),
        // The delimiter in the file is authoritative; the anchor only
        // overrides it for legacy notes written without delimiters.
        display: _isInlineMath(body)
            ? false
            : (meta['display'] as bool? ?? true),
        fontSize: (meta['size'] as num?)?.toDouble() ?? 20,
        confidence: (meta['confidence'] as num?)?.toDouble(),
        model: meta['model'] as String?,
        extra: extra,
      ),
      BlockKind.concept => ConceptBlock(
        id: h.id,
        page: page,
        rect: rect,
        conceptId: (meta['concept'] as String?) ?? body,
        label: (meta['label'] as String?) ?? '',
        extra: extra,
      ),
    };
  }

  static const _knownMetaKeys = {
    'page',
    'rect',
    'size',
    'display',
    'confidence',
    'model',
    'concept',
    'label',
  };

  static Map<String, Object?> _parseMeta(String json, String? path) {
    try {
      final decoded = jsonDecode(json);
      if (decoded is Map) return decoded.cast<String, Object?>();
    } on FormatException catch (e) {
      throw NoteFormatException('bad block anchor JSON: ${e.message}', path);
    }
    throw NoteFormatException('block anchor JSON is not an object', path);
  }
}

class _AnchorHeader {
  _AnchorHeader({required this.id, required this.kind, required this.meta});

  final String id;
  final String kind;
  final String meta;
}
