import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

import 'package:archive/archive.dart';
import 'package:path/path.dart' as p;

import '../vault/atomic_file.dart';
import '../vault/vault_paths.dart';

/// Version history for one note folder.
///
/// Two interchangeable backends behind one interface:
///
/// - [GitBackend] — real git (`Process.run` on the system binary). Available
///   on desktop; each commit is a genuine git commit in the note's folder
///   repo, so the user can also inspect it with any git tool.
/// - [SnapshotBackend] — zip snapshots under `.sgline/history/`. Used on
///   Android where no system git exists. Same restore semantics; not a real
///   git object store.
///
/// The UI only sees [NoteVersionHistory]; the backend choice is transparent.
abstract class NoteVersionHistory {
  /// True when a backend is usable right now.
  Future<bool> isAvailable();

  /// Human-readable backend name for the UI.
  String get label;

  Future<void> commit(String message);

  Future<List<NoteVersion>> list();

  /// Restores `note.md`, `ink/` and `assets/` from a version. The current
  /// state is committed first as "auto-backup before restore" so nothing is
  /// ever lost.
  Future<void> restore(String versionId);

  /// Diff of note.md between a version and now (empty when not available).
  Future<String> diffNote(String versionId);
}

class NoteVersion {
  const NoteVersion({
    required this.id,
    required this.message,
    required this.time,
  });

  final String id;
  final String message;
  final DateTime time;
}

class NoteHistoryException implements Exception {
  NoteHistoryException(this.message);

  final String message;

  @override
  String toString() => 'NoteHistoryException: $message';
}

/// Chooses the best backend for this platform.
Future<NoteVersionHistory> createNoteHistory(String noteFolderPath) async {
  final git = GitBackend(noteFolderPath);
  if (await git.isAvailable()) return git;
  return SnapshotBackend(noteFolderPath);
}

// ── git ─────────────────────────────────────────────────────────────────

class GitBackend implements NoteVersionHistory {
  GitBackend(this.folder);

  final String folder;
  bool? _available;
  bool _initialised = false;

  @override
  String get label => 'git';

  Future<ProcessResult> _git(List<String> args) async {
    final result = await Process.run(
      'git',
      args,
      workingDirectory: folder,
      stdoutEncoding: utf8,
      stderrEncoding: utf8,
      environment: {
        // Keep git quiet about missing identity; commits are local-only.
        'GIT_AUTHOR_NAME': 'SGline',
        'GIT_AUTHOR_EMAIL': 'sgline@local',
        'GIT_COMMITTER_NAME': 'SGline',
        'GIT_COMMITTER_EMAIL': 'sgline@local',
        'GIT_AUTHOR_DATE': '',
        'GIT_COMMITTER_DATE': '',
      },
    );
    return result;
  }

  @override
  Future<bool> isAvailable() async {
    if (_available != null) return _available!;
    try {
      final probe = await Process.run('git', ['--version']);
      _available = probe.exitCode == 0;
    } on ProcessException {
      _available = false;
    }
    return _available!;
  }

  Future<void> _ensureRepo() async {
    if (_initialised) return;
    final gitDir = Directory(p.join(folder, '.git'));
    if (!await gitDir.exists()) {
      final init = await _git(['init', '-q']);
      if (init.exitCode != 0) {
        throw NoteHistoryException('git init failed: ${init.stderr}');
      }
      // Ignore everything except the note's own content: the .sgline cache
      // and OS noise never belong in history.
      await AtomicFile.writeString(
        File(p.join(folder, '.gitignore')),
        '.sgline/\nThumbs.db\n.DS_Store\n',
      );
    }
    _initialised = true;
  }

  @override
  Future<void> commit(String message) async {
    if (!await isAvailable()) {
      throw NoteHistoryException('git is not available on this device');
    }
    await _ensureRepo();
    await _git(['add', '-A']);
    // Nothing staged → git commit would fail; treat "no changes" as success.
    final status = await _git(['status', '--porcelain']);
    if ((status.stdout as String).trim().isEmpty) return;
    final result = await _git(['commit', '-q', '-m', message]);
    if (result.exitCode != 0) {
      throw NoteHistoryException('git commit failed: ${result.stderr}');
    }
  }

  @override
  Future<List<NoteVersion>> list() async {
    final result = await _git([
      'log',
      '--date=iso-strict',
      r'--pretty=%H%x1f%ad%x1f%s',
    ]);
    if (result.exitCode != 0) return const [];
    final versions = <NoteVersion>[];
    for (final line in (result.stdout as String).split('\n')) {
      final parts = line.split('\x1f');
      if (parts.length < 3) continue;
      versions.add(
        NoteVersion(
          id: parts[0],
          message: parts[2],
          time: DateTime.tryParse(parts[1]) ?? DateTime.now(),
        ),
      );
    }
    return versions;
  }

  @override
  Future<void> restore(String versionId) async {
    // Safety net: the pre-restore state is always committed first.
    await commit('auto-backup before restore');
    final result = await _git(['checkout', versionId, '--', '.']);
    if (result.exitCode != 0) {
      throw NoteHistoryException('git checkout failed: ${result.stderr}');
    }
  }

  @override
  Future<String> diffNote(String versionId) async {
    final result = await _git(['diff', versionId, '--', 'note.md']);
    return result.exitCode == 0 ? result.stdout as String : '';
  }
}

// ── snapshots ───────────────────────────────────────────────────────────

class SnapshotBackend implements NoteVersionHistory {
  SnapshotBackend(this.folder);

  final String folder;

  Directory get _historyDir => Directory(p.join(folder, '.sgline', 'history'));

  @override
  String get label => 'snapshots';

  @override
  Future<bool> isAvailable() async => true;

  /// Files that participate in history.
  static const _trackedDirs = ['ink', 'assets'];

  Future<List<File>> _trackedFiles() async {
    final files = <File>[];
    final noteFile = File(p.join(folder, 'note.md'));
    if (await noteFile.exists()) files.add(noteFile);
    for (final dirName in _trackedDirs) {
      final dir = Directory(p.join(folder, dirName));
      if (!await dir.exists()) continue;
      await for (final entity in dir.list(recursive: true)) {
        if (entity is File) files.add(entity);
      }
    }
    return files;
  }

  @override
  Future<void> commit(String message) async {
    final files = await _trackedFiles();
    if (files.isEmpty) return;
    final stamp = DateTime.now();
    final archive = Archive();
    for (final file in files) {
      final relative = p
          .relative(file.path, from: folder)
          .replaceAll(r'\', '/');
      final bytes = await file.readAsBytes();
      archive.addFile(
        ArchiveFile(relative, bytes.length, Uint8List.fromList(bytes))
          ..lastModTime = stamp.millisecondsSinceEpoch ~/ 1000,
      );
    }
    final zip = ZipEncoder().encode(archive);
    if (zip.isEmpty) throw NoteHistoryException('snapshot encoding failed');
    await _historyDir.create(recursive: true);
    final baseId = _snapshotId(stamp);
    var id = baseId;
    var suffix = 2;
    while (await File(p.join(_historyDir.path, '$id.zip')).exists()) {
      id = '${baseId}_$suffix';
      suffix++;
    }
    final meta = {
      'id': id,
      'message': message,
      'time': stamp.toIso8601String(),
      'files': [
        for (final f in files)
          p.relative(f.path, from: folder).replaceAll(r'\', '/'),
      ],
    };
    await AtomicFile.writeBytes(File(p.join(_historyDir.path, '$id.zip')), zip);
    await AtomicFile.writeJson(
      File(p.join(_historyDir.path, '$id.json')),
      meta,
    );
  }

  static String _snapshotId(DateTime time) =>
      'v${time.millisecondsSinceEpoch.toRadixString(36)}';

  @override
  Future<List<NoteVersion>> list() async {
    final dir = _historyDir;
    if (!await dir.exists()) return const [];
    final versions = <NoteVersion>[];
    await for (final entity in dir.list()) {
      if (entity is! File || !entity.path.endsWith('.json')) continue;
      try {
        final json = jsonDecode(await entity.readAsString());
        if (json is Map) {
          versions.add(
            NoteVersion(
              id:
                  json['id'] as String? ??
                  p.basenameWithoutExtension(entity.path),
              message: json['message'] as String? ?? '',
              time: DateTime.tryParse('${json['time']}') ?? DateTime.now(),
            ),
          );
        }
      } on FormatException {
        continue;
      }
    }
    versions.sort((a, b) => b.time.compareTo(a.time));
    return versions;
  }

  @override
  Future<void> restore(String versionId) async {
    if (!VaultPaths.isSafeRelativePath(versionId) || versionId.contains('/')) {
      throw NoteHistoryException('unsafe snapshot id: $versionId');
    }
    final zipFile = File(p.join(_historyDir.path, '$versionId.zip'));
    if (!await zipFile.exists()) {
      throw NoteHistoryException('snapshot not found: $versionId');
    }
    final archive = ZipDecoder().decodeBytes(await zipFile.readAsBytes());
    // Validate every archive entry BEFORE mutating anything on disk (prevents
    // Zip Slip traversal and accidental overwrites outside tracked paths).
    final planned = <({String relative, List<int> bytes})>[];
    final restoredPaths = <String>{};
    for (final entry in archive) {
      if (!entry.isFile) continue;
      final normalized = entry.name.replaceAll(r'\', '/');
      final allowed =
          normalized == VaultPaths.noteFile ||
          _trackedDirs.any((dir) => normalized.startsWith('$dir/'));
      if (!VaultPaths.isSafeRelativePath(normalized) || !allowed) {
        throw NoteHistoryException('unsafe snapshot entry: ${entry.name}');
      }
      restoredPaths.add(normalized);
      planned.add((
        relative: normalized,
        bytes: entry.content as List<int>,
      ));
    }
    // Safety net first.
    await commit('auto-backup before restore');
    final existing = await _trackedFiles();
    for (final item in planned) {
      final target = File(p.joinAll([folder, ...item.relative.split('/')]));
      await AtomicFile.writeBytes(target, item.bytes);
    }
    // Remove tracked files created after the snapshot so restore matches it.
    for (final file in existing) {
      final relative = p
          .relative(file.path, from: folder)
          .replaceAll(r'\', '/');
      if (!restoredPaths.contains(relative) && await file.exists()) {
        await file.delete();
      }
    }
  }

  @override
  Future<String> diffNote(String versionId) async => ''; // Snapshot backend has no object-level diff; the UI hides it.
}
