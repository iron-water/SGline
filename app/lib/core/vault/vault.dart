import 'dart:convert';
import 'dart:io';

import 'package:path/path.dart' as p;

import '../format/note_codec.dart';
import '../format/ink_codec.dart';
import '../model/note.dart';
import '../model/page.dart';
import 'atomic_file.dart';
import 'vault_paths.dart';

class VaultException implements Exception {
  VaultException(this.message);

  final String message;

  @override
  String toString() => 'VaultException: $message';
}

/// A note folder on disk: `note.md` + `ink/*.ink.json` + `assets/`.
class Vault {
  Vault(this.root);

  final Directory root;

  File get metaFile => File(p.join(root.path, VaultPaths.vaultFile));
  Directory get metaDir => Directory(p.join(root.path, VaultPaths.metaDir));

  static Future<Vault> create(
    Directory root, {
    String name = 'My notes',
  }) async {
    await root.create(recursive: true);
    final vault = Vault(root);
    if (!await vault.metaFile.exists()) {
      await AtomicFile.writeJson(vault.metaFile, {
        'v': 1,
        'id': DateTime.now().microsecondsSinceEpoch.toRadixString(36),
        'name': name,
      });
    }
    await vault.metaDir.create(recursive: true);
    return vault;
  }

  Future<bool> get isValid async => metaFile.exists();

  Future<String> get name async {
    try {
      final raw = jsonDecode(await metaFile.readAsString());
      if (raw is Map && raw['name'] is String) return raw['name'] as String;
    } on FileSystemException {
      // fall through
    } on FormatException {
      // fall through
    }
    return p.basename(root.path);
  }

  /// All note folders (`note.md` present), relative to the vault root.
  Future<List<String>> listNoteFolders() async {
    final out = <String>[];
    if (!await root.exists()) return out;
    await for (final entity in root.list(recursive: true, followLinks: false)) {
      if (entity is! File || p.basename(entity.path) != VaultPaths.noteFile) {
        continue;
      }
      final folder = p.dirname(entity.path);
      final relative = p
          .relative(folder, from: root.path)
          .replaceAll(r'\', '/');
      if (relative.startsWith('.')) continue;
      if (relative.split('/').contains(VaultPaths.metaDir)) continue;
      out.add(relative);
    }
    out.sort();
    return out;
  }

  Future<File> noteFileFor(String relativeFolder) {
    if (!VaultPaths.isSafeRelativePath(relativeFolder)) {
      throw VaultException('unsafe note folder: $relativeFolder');
    }
    return Future.value(
      File(
        p.joinAll([
          root.path,
          ...relativeFolder.split('/'),
          VaultPaths.noteFile,
        ]),
      ),
    );
  }

  /// Picks a free folder name for [title] inside [parent].
  Future<String> allocateFolder(String title, {String parent = ''}) async {
    final base = VaultPaths.folderNameFor(title);
    var candidate = parent.isEmpty ? base : '$parent/$base';
    var n = 2;
    while (await File(
      p.joinAll([root.path, ...candidate.split('/'), VaultPaths.noteFile]),
    ).exists()) {
      final name = '$base $n';
      candidate = parent.isEmpty ? name : '$parent/$name';
      n++;
    }
    return candidate;
  }

  Future<NoteDoc> read(String relativeFolder) async {
    final file = await noteFileFor(relativeFolder);
    await _rejectLinks(relativeFolder, VaultPaths.noteFile);
    if (!await file.exists()) {
      throw VaultException('note not found: $relativeFolder');
    }
    final text = await file.readAsString();
    final doc = NoteCodec.decode(
      text,
      path: relativeFolder,
    ).copyWith(relativePath: relativeFolder);
    final pages = <NotePage>[];
    for (var i = 0; i < doc.pages.length; i++) {
      final page = doc.pages[i];
      final path = page.inkPath ?? VaultPaths.inkPathFor(i);
      _checkInkPath(path);
      await _rejectLinks(relativeFolder, path);
      final inkFile = File(
        p.joinAll([
          root.path,
          ...relativeFolder.split('/'),
          ...path.split('/'),
        ]),
      );
      if (await inkFile.exists()) {
        try {
          pages.add(
            await InkCodec.decodeForDisk(
              await inkFile.readAsString(),
              page,
              path,
            ),
          );
        } on InkFormatException catch (e) {
          // Never turn an unreadable sidecar into an empty editable page: a
          // later save would otherwise delete or overwrite the original data.
          throw VaultException('Cannot read ink sidecar $path: $e');
        }
      } else {
        pages.add(page.copyWith(strokes: const []));
      }
    }
    // Preserve physical pages and legacy oversized pages exactly as stored.
    // Flattening here destroys page identity on the next save and would merge
    // newly added sheets back into a single continuous canvas.
    return doc.copyWith(pages: pages);
  }

  /// Writes the note and its changed ink sidecars. When [previous] is supplied
  /// (and refers to the same note folder), pages whose strokes and `inkPath`
  /// are unchanged are skipped to avoid rewriting the entire notebook on every
  /// autosave, and orphaned sidecars from removed pages are deleted.
  Future<NoteDoc> write(NoteDoc note, {NoteDoc? previous}) async {
    final relative = note.relativePath;
    if (relative == null) throw VaultException('note has no folder');
    if (!VaultPaths.isSafeRelativePath(relative)) {
      throw VaultException('unsafe note folder: $relative');
    }
    await _rejectLinks(relative, VaultPaths.noteFile);
    // Validate every sidecar before creating, changing or deleting anything.
    final nextPaths = <String>{};
    for (var i = 0; i < note.pages.length; i++) {
      final path = note.pages[i].inkPath ?? VaultPaths.inkPathFor(i);
      _checkInkPath(path);
      await _rejectLinks(relative, path);
      nextPaths.add(path);
    }
    final sameFolder = previous != null && previous.relativePath == relative;
    final prevById = sameFolder
        ? {
            for (var i = 0; i < previous.pages.length; i++)
              previous.pages[i].id: (
                page: previous.pages[i],
                inkPath:
                    previous.pages[i].inkPath ?? VaultPaths.inkPathFor(i),
              ),
          }
        : const <String, ({NotePage page, String inkPath})>{};
    final folder = p.joinAll([root.path, ...relative.split('/')]);
    await Directory(folder).create(recursive: true);

    final pages = <NotePage>[];
    for (var i = 0; i < note.pages.length; i++) {
      final page = note.pages[i];
      final inkPath = page.inkPath ?? VaultPaths.inkPathFor(i);
      final inkFile = File(p.joinAll([folder, ...inkPath.split('/')]));
      final prev = prevById[page.id];
      final unchanged =
          prev != null &&
          prev.inkPath == inkPath &&
          identical(prev.page.strokes, page.strokes) &&
          (page.strokes.isEmpty || await inkFile.exists());
      if (!unchanged) {
        if (page.strokes.isEmpty) {
          if (await inkFile.exists()) await inkFile.delete();
        } else {
          await AtomicFile.writeBytes(
            inkFile,
            await InkCodec.encodeForDisk(page),
          );
        }
      }
      // We keep the path even for empty pages so page order survives.
      pages.add(
        page.inkPath == inkPath ? page : page.copyWith(inkPath: inkPath),
      );
    }

    final updated = note.copyWith(pages: pages, updated: DateTime.now());
    final file = File(p.joinAll([folder, VaultPaths.noteFile]));
    await AtomicFile.writeString(file, NoteCodec.encode(updated));

    // Delete sidecars belonging exclusively to pages removed since [previous]
    // only after `note.md` has safely moved forward.
    if (sameFolder) {
      for (final entry in prevById.values) {
        if (nextPaths.contains(entry.inkPath)) continue;
        _checkInkPath(entry.inkPath);
        await _rejectLinks(relative, entry.inkPath);
        final stale = File(p.joinAll([folder, ...entry.inkPath.split('/')]));
        if (await stale.exists()) await stale.delete();
      }
    }
    return updated;
  }

  static void _checkInkPath(String path) {
    if (!VaultPaths.isSafeRelativePath(path) ||
        path.contains(r'\') ||
        !path.startsWith('${VaultPaths.inkDir}/') ||
        !path.endsWith('.ink.json')) {
      throw VaultException('unsafe ink path: $path');
    }
  }

  /// Reject existing links along the note/sidecar path. Lexical checks alone
  /// do not prevent a note folder or its ink directory from redirecting I/O.
  Future<void> _rejectLinks(String relative, String inkPath) async {
    var current = root.path;
    for (final component in [...relative.split('/'), ...inkPath.split('/')]) {
      current = p.join(current, component);
      if (await FileSystemEntity.type(current, followLinks: false) ==
          FileSystemEntityType.link) {
        throw VaultException('linked ink path is not allowed: $current');
      }
    }
  }

  /// Moving a note folder (rename title/parent). Returns the new relative path.
  Future<String> move(String from, String to) async {
    if (!VaultPaths.isSafeRelativePath(from) ||
        !VaultPaths.isSafeRelativePath(to)) {
      throw VaultException('unsafe move: $from -> $to');
    }
    final src = Directory(p.joinAll([root.path, ...from.split('/')]));
    final dst = Directory(p.joinAll([root.path, ...to.split('/')]));
    if (!await src.exists()) throw VaultException('note not found: $from');
    if (await dst.exists()) throw VaultException('target exists: $to');
    await dst.parent.create(recursive: true);
    await src.rename(dst.path);
    return to;
  }

  /// Deletes a note folder into `.sgline/trash/<timestamp>-<name>`.
  Future<void> trash(String relative) async {
    if (!VaultPaths.isSafeRelativePath(relative)) {
      throw VaultException('unsafe path: $relative');
    }
    final src = Directory(p.joinAll([root.path, ...relative.split('/')]));
    if (!await src.exists()) return;
    final stamp = DateTime.now().toIso8601String().replaceAll(
      RegExp(r'[^0-9]'),
      '',
    );
    final basename = p.basename(relative);
    final dst = Directory(
      p.join(root.path, VaultPaths.trashDir, '${stamp}_$basename'),
    );
    await dst.parent.create(recursive: true);
    await src.rename(dst.path);
  }

  /// Saves a PNG/JPEG thumbnail of the first page next to the note.
  Future<void> writePreview(String relative, List<int> bytes) async {
    final file = File(
      p.joinAll([root.path, ...relative.split('/'), VaultPaths.previewFile]),
    );
    await AtomicFile.writeBytes(file, bytes);
  }

  Future<File?> previewFileFor(String relative) async {
    final file = File(
      p.joinAll([root.path, ...relative.split('/'), VaultPaths.previewFile]),
    );
    return await file.exists() ? file : null;
  }

  /// A file inside the note's `assets/` folder. [assetPath] is the
  /// frontmatter-relative value (e.g. `assets/cover.jpg`); returns null for
  /// missing files or paths that escape the note folder.
  Future<File?> assetFileFor(String relative, String? assetPath) async {
    if (assetPath == null || assetPath.trim().isEmpty) return null;
    final cleaned = assetPath.trim().replaceAll(r'\', '/');
    if (!VaultPaths.isSafeRelativePath(cleaned)) return null;
    final file = File(
      p.joinAll([root.path, ...relative.split('/'), ...cleaned.split('/')]),
    );
    return await file.exists() ? file : null;
  }

  /// Serialises the whole vault as a zip-friendly tree (used by export).
  Future<Map<String, List<int>>> snapshotFiles({
    bool includeTrash = false,
  }) async {
    final out = <String, List<int>>{};
    await for (final entity in root.list(recursive: true, followLinks: false)) {
      if (entity is! File) continue;
      final relative = p
          .relative(entity.path, from: root.path)
          .replaceAll(r'\', '/');
      if (!includeTrash && relative.startsWith(VaultPaths.trashDir)) continue;
      if (relative.endsWith('.tmp')) continue;
      out[relative] = await entity.readAsBytes();
    }
    return out;
  }

  Future<void> writeRaw(String relativePath, List<int> bytes) async {
    if (!VaultPaths.isSafeRelativePath(relativePath)) {
      throw VaultException('unsafe path: $relativePath');
    }
    await AtomicFile.writeBytes(
      File(p.joinAll([root.path, ...relativePath.split('/')])),
      bytes,
    );
  }
}
