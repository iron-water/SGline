import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../library/library_controller.dart';
import '../settings/settings_controller.dart';

/// Finds the note the canvas should open with when none is selected yet.
///
/// The canvas is the app's home page, so there is always a note to write on:
/// the last one you had open, else the most recently edited one, else a fresh
/// one. This provider deliberately *reads* settings rather than watching them:
/// it writes `lastNote` as its own result, and watching would invalidate the
/// build that is still creating the note.
final canvasNoteProvider = FutureProvider<String>((ref) async {
  var vault = await ref.read(vaultProvider.future);
  if (vault == null) {
    // First launch: the canvas is built before the bootstrap has finished
    // creating the vault. Create it here rather than showing an error.
    await ref.read(settingsProvider.notifier).ensureVault();
    vault = await ref.read(vaultProvider.future);
  }
  if (vault == null) throw StateError('No vault is open.');
  final settings = await ref.read(settingsProvider.future);

  final last = settings.lastNotePath;
  if (last != null && last.isNotEmpty) {
    final file = await vault.noteFileFor(last);
    if (await file.exists()) return last;
  }

  final library = await ref.read(libraryProvider.future);
  final notes = [...library.summaries]
    ..sort((a, b) => b.updated.compareTo(a.updated));
  final path = notes.isNotEmpty
      ? notes.first.relativePath
      : await ref.read(libraryProvider.notifier).createNote(title: 'Untitled');

  await ref.read(settingsProvider.notifier).setLastNote(path);
  return path;
});
