import 'block.dart';
import 'page.dart';

/// A note in memory. Immutable; edits produce copies so undo and autosave can
/// compare cheaply.
class NoteDoc {
  NoteDoc({
    required this.id,
    required this.title,
    required List<NotePage> pages,
    required List<NoteBlock> blocks,
    required this.created,
    required this.updated,
    List<String>? tags,
    this.author,
    this.coverAsset,
    Map<String, Object?>? extra,
    this.relativePath,
    this.looseMarkdown = '',
  }) : pages = List.unmodifiable(pages),
       blocks = List.unmodifiable(blocks),
       tags = List.unmodifiable(tags ?? const []),
       extra = Map.unmodifiable(extra ?? const {});

  // Copy-on-write: a pen edit must not copy or invalidate the notebook's
  // block list (and a text edit must not invalidate its page geometry).
  NoteDoc._({
    required this.id,
    required this.title,
    required this.pages,
    required this.blocks,
    required this.tags,
    required this.created,
    required this.updated,
    required this.extra,
    required this.looseMarkdown,
    this.author,
    this.coverAsset,
    this.relativePath,
  });

  final String id;
  final String title;
  final List<NotePage> pages;
  final List<NoteBlock> blocks;
  final List<String> tags;

  /// Optional frontmatter `author`.
  final String? author;

  /// Vault-relative path of the cover image inside `assets/` (e.g.
  /// `assets/cover.jpg`). Optional; the shelf falls back to the preview.
  final String? coverAsset;
  final DateTime created;
  final DateTime updated;

  /// Unknown frontmatter keys, preserved verbatim on save (including external
  /// Starry concept metadata such as `sgline`).
  final Map<String, Object?> extra;

  /// Vault-relative folder path, e.g. `Algebra/Groups`. Null when unsaved.
  final String? relativePath;

  /// Markdown found outside block anchors; rendered as a trailing text flow.
  final String looseMarkdown;

  NoteDoc copyWith({
    String? id,
    String? title,
    List<NotePage>? pages,
    List<NoteBlock>? blocks,
    List<String>? tags,
    String? author,
    String? coverAsset,
    DateTime? updated,
    Map<String, Object?>? extra,
    String? relativePath,
    String? looseMarkdown,
    bool clearAuthor = false,
    bool clearCover = false,
  }) => NoteDoc._(
    id: id ?? this.id,
    title: title ?? this.title,
    pages: pages == null ? this.pages : List.unmodifiable(pages),
    blocks: blocks == null ? this.blocks : List.unmodifiable(blocks),
    created: created,
    updated: updated ?? this.updated,
    tags: tags == null ? this.tags : List.unmodifiable(tags),
    author: clearAuthor ? null : (author ?? this.author),
    coverAsset: clearCover ? null : (coverAsset ?? this.coverAsset),
    extra: extra == null ? this.extra : Map.unmodifiable(extra),
    relativePath: relativePath ?? this.relativePath,
    looseMarkdown: looseMarkdown ?? this.looseMarkdown,
  );

  NotePage? pageById(String id) {
    for (final p in pages) {
      if (p.id == id) return p;
    }
    return null;
  }

  /// 1-based page index for a page id.
  int pageNumber(String pageId) => pages.indexWhere((p) => p.id == pageId) + 1;

  List<NoteBlock> blocksOn(int page) => [
    for (final b in blocks)
      if (b.page == page) b,
  ];

  NoteDoc replacePage(NotePage page) {
    final next = [for (final p in pages) p.id == page.id ? page : p];
    return copyWith(pages: next);
  }

  NoteDoc replaceBlock(NoteBlock block) {
    final next = [for (final b in blocks) b.id == block.id ? block : b];
    return copyWith(blocks: next);
  }

  NoteDoc removeBlock(String blockId) => copyWith(
    blocks: [
      for (final b in blocks)
        if (b.id != blockId) b,
    ],
  );

  NoteDoc addBlock(NoteBlock block) => copyWith(blocks: [...blocks, block]);

  NoteDoc addPage(NotePage page, {int? at}) {
    final next = [...pages];
    next.insert((at ?? pages.length).clamp(0, pages.length), page);
    return copyWith(pages: next);
  }

  /// Removes a page, dropping its blocks and renumbering the pages after it.
  NoteDoc removePage(String pageId) {
    final removed = pages.indexWhere((p) => p.id == pageId);
    if (removed < 0 || pages.length == 1) return this;
    final next = [...pages]..removeAt(removed);
    final removedNumber = removed + 1;
    return copyWith(
      pages: next,
      blocks: [
        for (final b in blocks)
          if (b.page != removedNumber)
            b.page > removedNumber ? b.copyWith(page: b.page - 1) : b,
      ],
    );
  }

  /// Total number of strokes across pages (used for progress and diagnostics).
  int get strokeCount => pages.fold(0, (sum, p) => sum + p.strokes.length);
}
