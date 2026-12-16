import 'dart:convert';
import 'dart:io';

import 'package:crypto/crypto.dart';
import 'package:path/path.dart' as p;

import '../format/note_codec.dart';
import '../format/ink_codec.dart';
import '../model/note.dart';
import 'atomic_file.dart';
import 'vault.dart';
import 'vault_paths.dart';

/// One row in the library cache.
class NoteSummary {
  const NoteSummary({
    required this.id,
    required this.relativePath,
    required this.title,
    required this.tags,
    required this.pageCount,
    required this.strokeCount,
    required this.updated,
    required this.excerpt,
    this.author,
    this.hasCover = false,
    this.hasPreview = false,
    this.hash,
  });

  final String id;
  final String relativePath;
  final String title;
  final List<String> tags;
  final int pageCount;
  final int strokeCount;
  final DateTime updated;
  final String excerpt;
  final String? author;
  final bool hasCover;
  final bool hasPreview;
  final String? hash;

  /// Stable secondary key: the folder name (years may equal, folders differ).
  String get folderName => p.basename(relativePath);

  Map<String, Object?> toJson() => {
    'id': id,
    'path': relativePath,
    'title': title,
    'tags': tags,
    'pages': pageCount,
    'strokes': strokeCount,
    'updated': updated.toIso8601String(),
    'excerpt': excerpt,
    if (author != null) 'author': author,
    'cover': hasCover,
    'preview': hasPreview,
    if (hash != null) 'hash': hash,
  };

  static NoteSummary? fromJson(Object? json) {
    if (json is! Map) return null;
    final path = json['path'];
    final id = json['id'];
    if (path is! String || id is! String) return null;
    return NoteSummary(
      id: id,
      relativePath: path,
      title: json['title'] is String ? json['title'] as String : 'Untitled',
      tags: [
        if (json['tags'] is List)
          for (final t in json['tags'] as List)
            if (t is String) t,
      ],
      pageCount: (json['pages'] as num?)?.toInt() ?? 1,
      strokeCount: (json['strokes'] as num?)?.toInt() ?? 0,
      updated:
          DateTime.tryParse('${json['updated']}') ??
          DateTime.fromMillisecondsSinceEpoch(0),
      excerpt: json['excerpt'] is String ? json['excerpt'] as String : '',
      author: json['author'] is String ? json['author'] as String : null,
      hasCover: json['cover'] == true,
      hasPreview: json['preview'] == true,
      hash: json['hash'] is String ? json['hash'] as String : null,
    );
  }

  NoteSummary copyWith({bool? hasPreview, String? hash}) => NoteSummary(
    id: id,
    relativePath: relativePath,
    title: title,
    tags: tags,
    pageCount: pageCount,
    strokeCount: strokeCount,
    updated: updated,
    excerpt: excerpt,
    author: author,
    hasCover: hasCover,
    hasPreview: hasPreview ?? this.hasPreview,
    hash: hash ?? this.hash,
  );
}

class SearchHit {
  const SearchHit(this.summary, this.score);

  final NoteSummary summary;
  final int score;
}

/// On-disk library index + search.
///
/// The index is a derived cache: deleting `.sgline/index.json` only costs a
/// rescan. Note files remain the source of truth.
class VaultIndex {
  VaultIndex(this.vault);

  final Vault vault;
  final Map<String, NoteSummary> _byPath = {};

  List<NoteSummary> get notes {
    final list = _byPath.values.toList()
      ..sort((a, b) => b.updated.compareTo(a.updated));
    return list;
  }

  File get _indexFile =>
      File(p.joinAll([vault.root.path, ...VaultPaths.indexFile.split('/')]));

  /// Rebuilds only entries whose `note.md` mtime/hash changed.
  Future<List<NoteSummary>> refresh({bool force = false}) async {
    final folders = await vault.listNoteFolders();
    final seen = <String>{};
    for (final folder in folders) {
      seen.add(folder);
      final file = await vault.noteFileFor(folder);
      final stat = await file.stat();
      final previous = _byPath[folder];
      final stamp = '${stat.modified.millisecondsSinceEpoch}:${stat.size}';
      if (!force && previous != null && previous.hash == _hashOf(stamp)) {
        continue;
      }
      try {
        final text = await file.readAsString();
        final doc = NoteCodec.decode(text, path: folder);
        final inkInfo = await _inkStats(folder, doc);
        _byPath[folder] = NoteSummary(
          id: doc.id,
          relativePath: folder,
          title: doc.title,
          tags: doc.tags,
          pageCount: doc.pages.length,
          strokeCount: inkInfo.strokes,
          updated: doc.updated,
          excerpt: _excerpt(doc),
          author: doc.author,
          hasCover: (await vault.assetFileFor(folder, doc.coverAsset)) != null,
          hasPreview: (await vault.previewFileFor(folder)) != null,
          hash: _hashOf(stamp),
        );
      } on NoteFormatException {
        // Leave unreadable notes out of the library instead of crashing it.
        _byPath.remove(folder);
      } on FileSystemException {
        _byPath.remove(folder);
      }
    }
    _byPath.removeWhere((path, _) => !seen.contains(path));
    await _persist();
    return notes;
  }

  String _hashOf(String stamp) =>
      sha1.convert(utf8.encode(stamp)).toString().substring(0, 12);

  Future<({int strokes})> _inkStats(String folder, NoteDoc doc) async {
    var total = 0;
    for (final page in doc.pages) {
      final path = page.inkPath;
      if (path == null) continue;
      final file = File(
        p.joinAll([vault.root.path, ...folder.split('/'), ...path.split('/')]),
      );
      try {
        final text = await file.readAsString();
        total += await InkCodec.storedStrokeCount(text);
      } on FileSystemException {
        continue;
      } on FormatException {
        continue;
      }
    }
    return (strokes: total);
  }

  String _excerpt(NoteDoc doc) {
    for (final block in doc.blocks) {
      final text = block.source.replaceAll(RegExp(r'\s+'), ' ').trim();
      if (text.isNotEmpty) {
        return text.length > 180 ? '${text.substring(0, 180)}…' : text;
      }
    }
    final loose = doc.looseMarkdown.replaceAll(RegExp(r'\s+'), ' ').trim();
    return loose.length > 180 ? '${loose.substring(0, 180)}…' : loose;
  }

  Future<void> _persist() async {
    await AtomicFile.writeJson(_indexFile, {
      'v': 1,
      'notes': [for (final n in notes) n.toJson()],
    });
  }

  Future<void> loadCache() async {
    if (!await _indexFile.exists()) return;
    try {
      final raw = jsonDecode(await _indexFile.readAsString());
      if (raw is! Map || raw['notes'] is! List) return;
      for (final item in raw['notes'] as List) {
        final summary = NoteSummary.fromJson(item);
        if (summary != null) _byPath[summary.relativePath] = summary;
      }
    } on FormatException {
      _byPath.clear();
    } on FileSystemException {
      _byPath.clear();
    }
  }

  void upsert(NoteSummary summary) {
    _byPath[summary.relativePath] = summary;
  }

  void remove(String relativePath) {
    _byPath.remove(relativePath);
  }

  NoteSummary? byPath(String relativePath) => _byPath[relativePath];

  /// Scored search: title match > tag match > body/excerpt match.
  List<SearchHit> search(String query, {int limit = 30}) {
    final q = query.trim().toLowerCase();
    if (q.isEmpty) {
      return [for (final n in notes.take(limit)) SearchHit(n, 0)];
    }
    final terms = q.split(RegExp(r'\s+')).where((t) => t.isNotEmpty).toList();
    final hits = <SearchHit>[];
    for (final note in _byPath.values) {
      var score = 0;
      final title = note.title.toLowerCase();
      final tags = note.tags.map((t) => t.toLowerCase()).toList();
      final body = note.excerpt.toLowerCase();
      final path = note.relativePath.toLowerCase();
      for (final term in terms) {
        if (title == term) {
          score += 100;
        } else if (title.startsWith(term)) {
          score += 70;
        } else if (title.contains(term)) {
          score += 45;
        }
        if (tags.any((t) => t == term)) score += 40;
        if (tags.any((t) => t.contains(term))) score += 15;
        if (path.contains(term)) score += 10;
        if (body.contains(term)) score += 20;
      }
      if (score > 0) hits.add(SearchHit(note, score));
    }
    hits.sort((a, b) {
      final byScore = b.score.compareTo(a.score);
      return byScore != 0
          ? byScore
          : b.summary.updated.compareTo(a.summary.updated);
    });
    return hits.take(limit).toList();
  }
}
