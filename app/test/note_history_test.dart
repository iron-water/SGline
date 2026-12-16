import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:path/path.dart' as p;
import 'package:sgline/core/history/note_history.dart';

void main() {
  late Directory temp;

  setUp(() async {
    temp = await Directory.systemTemp.createTemp('sgline_history_test');
  });

  tearDown(() async {
    if (await temp.exists()) await temp.delete(recursive: true);
  });

  Future<String> makeNote() async {
    final folder = p.join(temp.path, 'note-folder');
    await Directory(folder).create(recursive: true);
    await File(p.join(folder, 'note.md')).writeAsString('# hello\n');
    return folder;
  }

  group('SnapshotBackend', () {
    test('commit, list, restore round-trip', () async {
      final folder = await makeNote();
      final history = SnapshotBackend(folder);

      await history.commit('first');
      await File(p.join(folder, 'note.md'))
          .writeAsString('# hello\n\nmore text\n');
      await history.commit('second');

      final versions = await history.list();
      expect(versions.length, 2);
      expect(versions.first.message, 'second'); // newest first
      expect(versions.first.time.isAfter(versions.last.time), isTrue);

      await history.restore(versions.last.id);
      expect(await File(p.join(folder, 'note.md')).readAsString(), '# hello\n');
      // The restore itself committed a backup first.
      expect((await history.list()).length, 3);
    });

    test('tracks ink folder files', () async {
      final folder = await makeNote();
      final inkDir = Directory(p.join(folder, 'ink'));
      await inkDir.create();
      await File(p.join(inkDir.path, 'page-001.ink.json')).writeAsString('{}');
      final history = SnapshotBackend(folder);
      await history.commit('with ink');

      // Delete the ink file, then restore.
      await File(p.join(inkDir.path, 'page-001.ink.json')).delete();
      final versions = await history.list();
      await history.restore(versions.first.id);
      expect(
        await File(p.join(inkDir.path, 'page-001.ink.json')).exists(),
        isTrue,
      );
    });

    test('restore of a missing version throws', () async {
      final folder = await makeNote();
      final history = SnapshotBackend(folder);
      await expectLater(
        history.restore('v-none'),
        throwsA(isA<NoteHistoryException>()),
      );
    });

    test('empty note produces no version', () async {
      final folder = p.join(temp.path, 'empty');
      await Directory(folder).create(recursive: true);
      final history = SnapshotBackend(folder);
      await history.commit('nothing');
      expect(await history.list(), isEmpty);
    });
  });

  group('GitBackend', () {
    test('available on this machine and round-trips', () async {
      // Real git on the dev machine; skipped automatically on devices that
      // have no git binary (e.g. Android emulators without git in PATH).
      final folder = await makeNote();
      final history = GitBackend(folder);
      if (!await history.isAvailable()) {
        // Backend selection would then choose SnapshotBackend instead.
        return;
      }
      await history.commit('first');
      final noteFile = File(p.join(folder, 'note.md'));
      await noteFile.writeAsString('# hello\n\nchanged\n');
      await history.commit('second');

      final versions = await history.list();
      expect(versions.length, 2);
      expect(versions.first.message, 'second');

      await history.restore(versions.last.id);
      expect(
        (await noteFile.readAsString()).replaceAll('\r\n', '\n'),
        '# hello\n',
      );

      final diff = await history.diffNote(versions.first.id);
      expect(diff, isNotEmpty);
      expect(diff, contains('changed'));
    });

    test('commit with no changes is a no-op', () async {
      final folder = await makeNote();
      final history = GitBackend(folder);
      if (!await history.isAvailable()) return;
      await history.commit('first');
      await history.commit('first again, nothing changed');
      expect((await history.list()).length, 1);
    });
  });

  group('createNoteHistory', () {
    test('picks git when present, snapshot otherwise', () async {
      final folder = await makeNote();
      final history = await createNoteHistory(folder);
      // On this machine git exists; the choice must be consistent with the
      // probe so the UI label matches the actual backend.
      final gitProbe = await Process.run('git', ['--version']);
      if (gitProbe.exitCode == 0) {
        expect(history.label, 'git');
      } else {
        expect(history.label, 'snapshots');
      }
    });
  });
}
