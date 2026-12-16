import 'dart:io';

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/core/model/ids.dart';
import 'package:sgline/core/model/note.dart';
import 'package:sgline/core/model/page.dart';
import 'package:sgline/core/vault/vault.dart';
import 'package:sgline/features/editor/canvas_note.dart';
import 'package:sgline/features/settings/app_settings.dart';
import 'package:sgline/features/settings/settings_controller.dart';

/// The app's home page is the canvas itself: it must always resolve to a note,
/// creating one when the vault is empty and resuming the last one otherwise.
void main() {
  late Directory temp;
  late Vault vault;

  setUp(() async {
    temp = Directory.systemTemp.createTempSync('sgline_boot_');
    vault = await Vault.create(temp, name: 'SGline');
  });

  tearDown(() {
    try {
      temp.deleteSync(recursive: true);
    } on FileSystemException {
      // Windows may still hold a handle briefly; the temp folder is disposable.
    }
  });

  ProviderContainer open({String? lastNote}) {
    final container = ProviderContainer(
      overrides: [
        vaultProvider.overrideWith((ref) async => vault),
        settingsProvider.overrideWith(
          () => _BootingSettings(
            AppSettings(vaultPath: vault.root.path, lastNotePath: lastNote),
          ),
        ),
      ],
    );
    addTearDown(container.dispose);
    return container;
  }

  test('an empty vault gets a note before the canvas is shown', () async {
    expect(await vault.listNoteFolders(), isEmpty);

    final path = await open().read(canvasNoteProvider.future);

    final file = await vault.noteFileFor(path);
    expect(await file.exists(), isTrue, reason: 'the canvas points at a note');
    expect(await vault.listNoteFolders(), hasLength(1));
  });

  test('the last note is resumed, not replaced', () async {
    final first = await _newNote(vault, 'Group notes');

    final path = await open(lastNote: first).read(canvasNoteProvider.future);

    expect(path, first);
    expect(await vault.listNoteFolders(), hasLength(1));
  });

  test('a stale last-note path falls back to a real note', () async {
    final real = await _newNote(vault, 'Real');

    final path = await open(lastNote: 'Deleted note')
        .read(canvasNoteProvider.future);

    expect(path, real);
  });
}

Future<String> _newNote(Vault vault, String title) async {
  final folder = await vault.allocateFolder(title);
  final now = DateTime.utc(2026);
  await vault.write(
    NoteDoc(
      id: Ids.next(),
      title: title,
      pages: [NotePage(id: Ids.next(), strokes: const [])],
      blocks: const [],
      created: now,
      updated: now,
      relativePath: folder,
    ),
  );
  return folder;
}

class _BootingSettings extends SettingsController {
  _BootingSettings(this.initial);

  final AppSettings initial;

  @override
  Future<AppSettings> build() async => initial;
}
