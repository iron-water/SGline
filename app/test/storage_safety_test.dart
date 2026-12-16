import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:path/path.dart' as p;
import 'package:sgline/core/format/ink_codec.dart';
import 'package:sgline/core/model/note.dart';
import 'package:sgline/core/model/page.dart';
import 'package:sgline/core/model/stroke.dart';
import 'package:sgline/core/vault/vault.dart';
import 'package:sgline/features/editor/editor_controller.dart';
import 'package:sgline/features/library/library_controller.dart';
import 'package:sgline/features/settings/app_settings.dart';
import 'package:sgline/features/settings/settings_controller.dart';

NoteDoc note({String ink = 'ink/page-001.ink.json'}) {
  final now = DateTime.utc(2026);
  return NoteDoc(
    id: 'n',
    title: 'test',
    pages: [NotePage(id: 'p', strokes: [], inkPath: ink)],
    blocks: [],
    created: now,
    updated: now,
    relativePath: 'note',
  );
}

InkStroke stroke(String id) => InkStroke(
  id: id,
  brush: BrushKind.pen,
  color: '#000000',
  style: const StrokeStyle(),
  points: const [InkPoint(10, 10), InkPoint(30, 30)],
);

class DelayedVault extends Vault {
  DelayedVault(this.doc) : super(Directory.systemTemp);
  NoteDoc doc;
  final started = Completer<void>();
  final release = Completer<void>();
  int writes = 0;
  @override
  Future<NoteDoc> read(String path) async => doc;
  @override
  Future<NoteDoc> write(NoteDoc value, {NoteDoc? previous}) async {
    writes++;
    if (writes == 1) {
      started.complete();
      await release.future;
    }
    doc = value;
    return value;
  }
}

class TestSettings extends SettingsController {
  @override
  Future<AppSettings> build() async => const AppSettings();
}

class FailingVault extends DelayedVault {
  FailingVault(super.doc);
  @override
  Future<NoteDoc> write(NoteDoc value, {NoteDoc? previous}) async {
    writes++;
    if (writes == 1) {
      started.complete();
      await release.future;
      throw FileSystemException('simulated save failure');
    }
    doc = value;
    return value;
  }
}

void main() {
  test('save in flight preserves and persists subsequent ink', () async {
    final vault = DelayedVault(note());
    final container = ProviderContainer(
      overrides: [
        vaultProvider.overrideWith((ref) async => vault),
        settingsProvider.overrideWith(TestSettings.new),
      ],
    );
    final subscription = container.listen(editorProvider('note'), (_, _) {});
    addTearDown(() {
      subscription.close();
      container.dispose();
    });
    await container.read(editorProvider('note').future);
    final controller = container.read(editorProvider('note').notifier);
    controller.addStroke(stroke('a'));
    final first = controller.saveNow();
    await vault.started.future;
    controller.addStroke(stroke('b'));
    vault.release.complete();
    await first;
    expect(controller.current!.page.strokes.map((s) => s.id), ['a', 'b']);
    await controller.saveNow();
    expect(vault.writes, 2, reason: 'an already-clean note is not rewritten');
    expect(vault.doc.pages.single.strokes.map((s) => s.id), ['a', 'b']);
  });

  test(
    'large background ink codecs preserve exact sidecar bytes and errors',
    () async {
      final page = NotePage(
        id: 'dense',
        strokes: [
          stroke('long').withPoints([
            for (var i = 0; i < 2300; i++)
              InkPoint(i * .25, (i % 100).toDouble(), .5, .3),
          ]),
        ],
      );
      final source = InkCodec.encode(page);
      expect(source.length, greaterThan(65536));
      expect(utf8.decode(await InkCodec.encodeForDisk(page)), source);
      final metadata = page.copyWith(strokes: []);
      final loaded = await InkCodec.decodeForDisk(
        source,
        metadata,
        'ink/dense.ink.json',
      );
      expect(InkCodec.encode(loaded), source);
      expect(await InkCodec.storedStrokeCount(source), 1);
      await expectLater(
        InkCodec.decodeForDisk('$source!', metadata, 'ink/bad.ink.json'),
        throwsA(isA<InkFormatException>()),
      );
    },
  );

  test('concurrent saveNow calls share one write', () async {
    final vault = DelayedVault(note());
    final container = ProviderContainer(
      overrides: [
        vaultProvider.overrideWith((ref) async => vault),
        settingsProvider.overrideWith(TestSettings.new),
      ],
    );
    final subscription = container.listen(editorProvider('note'), (_, _) {});
    addTDown() {
      subscription.close();
      container.dispose();
    }

    addTearDown(addTDown);
    await container.read(editorProvider('note').future);
    final controller = container.read(editorProvider('note').notifier);
    controller.addStroke(stroke('a'));
    final first = controller.saveNow();
    await vault.started.future;
    final second = controller.saveNow();
    expect(vault.writes, 1);
    vault.release.complete();
    await Future.wait([first, second]);
    expect(vault.writes, 1);
    expect(controller.current!.saveState, SaveState.clean);
  });

  test('save failure keeps edits and permits retry', () async {
    final vault = FailingVault(note());
    final container = ProviderContainer(
      overrides: [
        vaultProvider.overrideWith((ref) async => vault),
        settingsProvider.overrideWith(TestSettings.new),
      ],
    );
    final subscription = container.listen(editorProvider('note'), (_, _) {});
    addTearDown(() {
      subscription.close();
      container.dispose();
    });
    await container.read(editorProvider('note').future);
    final controller = container.read(editorProvider('note').notifier);
    controller.addStroke(stroke('a'));
    final first = controller.saveNow();
    await vault.started.future;
    vault.release.complete();
    await first;
    expect(controller.current!.saveState, SaveState.failed);
    expect(controller.current!.page.strokes.single.id, 'a');
    await controller.saveNow();
    expect(controller.current!.saveState, SaveState.clean);
    expect(vault.doc.pages.single.strokes.single.id, 'a');
  });

  test('disposed editor tolerates delayed save failure', () async {
    final vault = FailingVault(note());
    final container = ProviderContainer(
      overrides: [
        vaultProvider.overrideWith((ref) async => vault),
        settingsProvider.overrideWith(TestSettings.new),
      ],
    );
    final subscription = container.listen(editorProvider('note'), (_, _) {});
    await container.read(editorProvider('note').future);
    final controller = container.read(editorProvider('note').notifier);
    controller.addStroke(stroke('a'));
    final saving = controller.saveNow();
    await vault.started.future;
    subscription.close();
    container.dispose();
    vault.release.complete();
    await saving;
  });

  test('unknown ink sidecar is rejected and preserved', () async {
    final dir = await Directory.systemTemp.createTemp('sgline_safety_');
    addTearDown(() => dir.delete(recursive: true));
    final vault = Vault(dir);
    await vault.write(note());
    final file = File(p.join(dir.path, 'note', 'ink', 'page-001.ink.json'));
    await file.parent.create(recursive: true);
    const raw = '{"v":99,"strokes":[]}';
    await file.writeAsString(raw);
    await expectLater(vault.read('note'), throwsA(isA<VaultException>()));
    expect(await file.readAsString(), raw);
    await file.writeAsString('{bad json');
    await expectLater(vault.read('note'), throwsA(isA<VaultException>()));
    expect(await file.readAsString(), '{bad json');
  });

  test('unsafe ink path in note metadata is rejected when reading', () async {
    final dir = await Directory.systemTemp.createTemp('sgline_safety_');
    addTearDown(() => dir.delete(recursive: true));
    final vault = Vault(dir);
    await vault.write(note());
    final file = File(p.join(dir.path, 'note', 'note.md'));
    final text = await file.readAsString();
    await file.writeAsString(
      text.replaceFirst('ink/page-001.ink.json', '../sentinel'),
    );
    await expectLater(vault.read('note'), throwsA(isA<VaultException>()));
  });

  test('unsafe ink path cannot delete outside the note', () async {
    final dir = await Directory.systemTemp.createTemp('sgline_safety_');
    addTearDown(() => dir.delete(recursive: true));
    final sentinel = File(p.join(dir.path, 'sentinel'));
    await sentinel.writeAsString('keep');
    await expectLater(
      Vault(dir).write(note(ink: '../sentinel')),
      throwsA(isA<VaultException>()),
    );
    expect(await sentinel.readAsString(), 'keep');
  });

  test('ink path cannot target note markdown or an asset', () async {
    final dir = await Directory.systemTemp.createTemp('sgline_safety_');
    addTearDown(() => dir.delete(recursive: true));
    final vault = Vault(dir);
    await vault.write(note());
    final file = File(p.join(dir.path, 'note', 'note.md'));
    final original = await file.readAsString();
    final asset = File(p.join(dir.path, 'note', 'assets', 'cover.jpg'));
    await asset.parent.create(recursive: true);
    await asset.writeAsString('keep');
    for (final path in ['note.md', 'assets/cover.jpg', 'ink/file.txt']) {
      await expectLater(
        vault.write(note(ink: path)),
        throwsA(isA<VaultException>()),
      );
    }
    expect(await file.readAsString(), original);
    expect(await asset.readAsString(), 'keep');
    final modified = original.replaceFirst('ink/page-001.ink.json', 'note.md');
    await file.writeAsString(modified);
    await expectLater(vault.read('note'), throwsA(isA<VaultException>()));
    expect(await file.readAsString(), modified);
  });

  test('linked note.md is rejected without changing target', () async {
    final dir = await Directory.systemTemp.createTemp('sgline_safety_');
    addTearDown(() => dir.delete(recursive: true));
    final vault = Vault(dir);
    await vault.write(note());
    final file = File(p.join(dir.path, 'note', 'note.md'));
    final target = File(p.join(dir.path, 'outside.md'));
    await target.writeAsString(await file.readAsString());
    await file.delete();
    try {
      await Link(file.path).create(target.path);
    } on FileSystemException {
      // Windows can forbid symlink creation for non-admin users.
      return;
    }
    final original = await target.readAsString();
    await expectLater(vault.read('note'), throwsA(isA<VaultException>()));
    await expectLater(vault.write(note()), throwsA(isA<VaultException>()));
    expect(await target.readAsString(), original);
  });

  test('root notes and nested shelves are listed correctly', () async {
    final dir = await Directory.systemTemp.createTemp('sgline_library_');
    addTearDown(() => dir.delete(recursive: true));
    final vault = await Vault.create(dir);
    await vault.write(note().copyWith(relativePath: 'Root'));
    await vault.write(note().copyWith(relativePath: 'Shelf/Nested'));
    final container = ProviderContainer(
      overrides: [
        vaultProvider.overrideWith((ref) async => vault),
        settingsProvider.overrideWith(TestSettings.new),
      ],
    );
    addTearDown(container.dispose);
    await container.read(libraryProvider.future);
    final library = container.read(libraryProvider.notifier);
    expect(library.visible().map((n) => n.relativePath), ['Root']);
    expect(library.subShelves(), ['Shelf']);
    library.openShelf('Shelf');
    expect(library.visible().map((n) => n.relativePath), ['Shelf/Nested']);
  });

  test('malformed settings use safe defaults', () {
    expect(AppSettings.decode('{"penOnly":"invalid"}').penOnly, isTrue);
  });
}
